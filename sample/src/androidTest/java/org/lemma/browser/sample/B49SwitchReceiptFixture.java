// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static junit.framework.Assert.*;

import android.app.Instrumentation;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.UUID;
import kotlin.Unit;
import org.lemma.browser.shell.ManualTabs;
import org.lemma.browser.shell.TabSnapshot;
import org.lemma.browser.shell.profiles.SwitchReportKt;
import org.lemma.browser.shell.profiles.SwitchSource;

/** Real in-process Binder votes and final receipts. Only the DeathRecipient notification is simulated. */
final class B49SwitchReceiptFixture extends Binder {
    private static final String DESCRIPTOR = "org.lemma.browser.sample.B49SwitchReceipt";
    private final ManualTabs target = new ManualTabs(null, false, (before, after) -> Unit.INSTANCE,
            () -> UUID.randomUUID().toString(), () -> 0L, null);
    private enum Signal { QUEUED, PREPARING, NONE }
    private final Signal signal;
    private IBinder.DeathRecipient watcher;
    private SwitchSource source;
    private TabSnapshot before, reserved;
    private int votes, deliveries, preparations, publications, confirmations, unlinks;
    private boolean reported, pendingAfterVote, linkedAfterVote, confirmed;
    private boolean currentBeforePrepare, currentAfterPrepare;

    private B49SwitchReceiptFixture(Signal signal) {
        this.signal = signal;
    }

    // receiveReport posts the source vote here. Its real Binder transaction has queued
    // the destination receipt when super returns, before the next main-loop turn.
    private final Handler sender = new Handler(Looper.getMainLooper()) {
        @Override public void dispatchMessage(Message message) {
            super.dispatchMessage(message);
            if (votes == 1 && confirmations == 0) {
                pendingAfterVote = target.getSwitchPending() && deliveries == 0;
                linkedAfterVote = watcher != null;
                if (signal == Signal.QUEUED && watcher != null) watcher.binderDied();
            }
        }
    };

    // Android's local Binder has no remote process to monitor. Keep isBinderAlive()
    // unchanged so this checks the death callback independently of the liveness probe.
    @Override public void linkToDeath(IBinder.DeathRecipient recipient, int flags) {
        watcher = recipient;
    }

    @Override public boolean unlinkToDeath(IBinder.DeathRecipient recipient, int flags) {
        if (watcher != recipient) return false;
        watcher = null;
        unlinks++;
        return true;
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code != SwitchReportKt.REPORT_SWITCH) return super.onTransact(code, data, reply, flags);
        data.enforceInterface(DESCRIPTOR);
        return SwitchReportKt.receiveReport(source, data, reply, sender);
    }

    private void start() {
        target.initialize();
        before = target.getSnapshot();
        long deadline = SystemClock.elapsedRealtime() + 10_000L;
        source = new SwitchSource(deadline, admission -> {
            if (admission == null || admission.getExpiresAtElapsed() != deadline) return null;
            votes++;
            return published -> {
                confirmations++;
                confirmed = published;
                return Unit.INSTANCE;
            };
        });
        var destination = SwitchReportKt.switchDestination(this, DESCRIPTOR, deadline);
        reported = destination.admit(limit -> {
            if (limit != deadline) return null;
            reserved = target.reserveSwitchHome(null);
            if (reserved == null) return null;
            return accepted -> {
                deliveries++;
                boolean published = target.settleSwitchHome(reserved, accepted, () -> {
                    preparations++;
                    currentBeforePrepare = destination.isCurrent();
                    if (signal == Signal.PREPARING && watcher != null) watcher.binderDied();
                    currentAfterPrepare = destination.isCurrent();
                    return currentAfterPrepare;
                });
                if (published) publications++;
                return published;
            };
        });
    }

    static void verify(Instrumentation test) {
        for (Signal signal : Signal.values()) {
            B49SwitchReceiptFixture run = new B49SwitchReceiptFixture(signal);
            test.runOnMainSync(run::start);
            test.waitForIdleSync();
            assertTrue(run.reported);
            assertEquals(1, run.votes);
            assertTrue(run.pendingAfterVote);
            assertEquals(1, run.deliveries);
            assertFalse(run.target.getSwitchPending());
            assertTrue("Local Binder must stay alive during the simulated signal", run.isBinderAlive());
            assertEquals(signal == Signal.QUEUED ? 0 : 1, run.preparations);
            assertEquals(signal != Signal.QUEUED, run.currentBeforePrepare);
            assertEquals(signal == Signal.NONE, run.currentAfterPrepare);
            assertEquals(signal == Signal.NONE ? 1 : 0, run.publications);
            // A local source can still receive the negative final reply for a failed prepare.
            assertEquals(signal == Signal.QUEUED ? 0 : 1, run.confirmations);
            assertEquals(signal == Signal.NONE, run.confirmed);
            assertSame(signal == Signal.NONE ? run.reserved : run.before, run.target.getSnapshot());
            assertTrue("Death notification must remain connected through the queued vote", run.linkedAfterVote);
            assertEquals(1, run.unlinks);
            assertNull(run.watcher);
        }
    }
}

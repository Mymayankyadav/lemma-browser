// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.os.Looper;
import android.test.ActivityInstrumentationTestCase2;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

/** JUnit3 entry point for the four browser fixture classes in the default sample device suite. */
@SuppressWarnings("deprecation")
public abstract class GuardedBrowserFixtureTest extends ActivityInstrumentationTestCase2<MainActivity> {
    protected GuardedBrowserFixtureTest() {
        super(MainActivity.class);
    }

    @Override public final void runBare() throws Throwable {
        Instrumentation instrumentation = getInstrumentation();
        FixtureDeadline.run(getClass().getSimpleName() + "#" + getName(),
                TimeUnit.MINUTES.toMillis(4), 15_000, 2_000,
                () -> {
                    // InstrumentationTestRunner prepares a looper for tests, without looping it.
                    Looper.prepare();
                    setUp();
                    runTest();
                },
                () -> {
                    Looper.prepare();
                    tearDown();
                },
                partial -> FixtureTest.fixtureWindowState(instrumentation.getTargetContext(), instrumentation, partial),
                Looper.getMainLooper().getThread());
    }

    @Override public Instrumentation getInstrumentation() {
        if (FixtureDeadline.currentWorkerExpired()) throw new CancellationException("Fixture deadline expired");
        return super.getInstrumentation();
    }

    @Override public MainActivity getActivity() {
        if (FixtureDeadline.currentWorkerExpired()) throw new CancellationException("Fixture deadline expired");
        MainActivity activity = super.getActivity();
        // startActivitySync matches by Intent.filterEquals. A late result can belong to the next
        // fixture, so the expired waiter must not act on it, even to call finish().
        if (FixtureDeadline.currentWorkerExpired()) {
            throw new CancellationException("Fixture activity arrived after its deadline");
        }
        return activity;
    }
}

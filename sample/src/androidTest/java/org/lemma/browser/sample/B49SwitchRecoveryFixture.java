// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static junit.framework.Assert.*;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.Collections;
import java.util.UUID;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.shell.ManualTabs;
import org.lemma.browser.shell.ManualTabView;
import org.lemma.browser.shell.PersonalRoomTabStoreKt;
import org.lemma.browser.shell.PersonalTabStore;
import org.lemma.browser.shell.TabGroupColour;
import org.lemma.browser.shell.TabSnapshot;
import org.lemma.browser.shell.profiles.PersonalProfileRecords;
import org.lemma.browser.shell.profiles.PendingAdmission;
import org.lemma.browser.shell.profiles.SwitchAdmission;
import org.lemma.browser.shell.profiles.SwitchReply;
import org.lemma.browser.shell.profiles.SwitchSource;
import org.lemma.browser.shell.profiles.TabProfile;
import org.lemma.browser.shell.profiles.TabProfileKind;

/** Opens the real Room implementation in an isolated store; no live browser store is replaced. */
final class B49SwitchRecoveryFixture {
    private static final String START = "https://example.invalid/";
    private static final String PREFIX = "b49-switch:";

    static void verify(Context target, boolean receiptQueued, boolean cleanupFinished) throws Exception {
        File directory = Files.createTempDirectory(target.getCacheDir().toPath(), "b49-recovery-").toFile();
        String preferenceName = "b49-recovery-" + UUID.randomUUID();
        Context isolated = new ContextWrapper(target) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return directory; }
            @Override public SharedPreferences getSharedPreferences(String ignored, int mode) {
                return target.getSharedPreferences(preferenceName, mode);
            }
        };
        try {
            TabProfile identity = new TabProfile("tab-731", TabProfileKind.PERSONAL, 7, "tab-503", 3, "personal");
            PersonalProfileRecords identities = new PersonalProfileRecords(isolated);
            TabSnapshot before;
            String originalId;
            long heldRevision;
            try (PersonalTabStore store = open(isolated)) {
                ManualTabs model = new ManualTabs(null, true, (previous, next) -> {
                    try { store.save(previous, next); }
                    catch (java.io.IOException failure) { throw new RuntimeException(failure); }
                    return Unit.INSTANCE;
                }, () -> UUID.randomUUID().toString(), () -> 10L, START);
                model.initialize();
                originalId = model.getSnapshot().getSelected();
                model.remember(originalId, START + "original");
                model.rememberTitle(originalId, "Original Personal row");
                model.pin(originalId, true);
                model.createGroup("Original group", TabGroupColour.BLUE, Collections.singletonList(originalId), null);
                model.open(false);
                model.select(originalId);
                before = model.getSnapshot();
                identities.write(originalId, identity);
                SwitchAdmission admission = new SwitchAdmission(UUID.randomUUID().toString(), 120_000L);
                assertTrue(model.holdForSwitch(originalId, admission, identity));
                heldRevision = model.getSnapshot().getRevision();
                assertEquals(before.getRevision() + 1, heldRevision);
                assertTrue(model.getSnapshot().getRecentlyClosed().isEmpty());
                assertEquals(120_000L, model.getSnapshot().getSwitchRecovery().getExpiresAtElapsed());
                try (PersonalTabStore observer = open(isolated)) {
                    TabSnapshot observed = observer.readSnapshot();
                    assertEquals(heldRevision, observed.getRevision());
                    assertNotNull(observed.getSwitchRecovery());
                    assertFalse(observed.getTabs().stream().anyMatch(tab -> tab.getId().equals(originalId)));
                }
                // One SQL statement sees the original removed and recovery present in the same revision.
                try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                        new File(directory, "manual-personal-tabs.db").getPath(), null, SQLiteDatabase.OPEN_READONLY);
                     var row = db.rawQuery("SELECT revision, (SELECT count(*) FROM open_tabs WHERE id = ?), "
                             + "(SELECT count(*) FROM recently_closed_tabs WHERE id LIKE ?) FROM tab_snapshot",
                             new String[] {originalId, PREFIX + "%"})) {
                    assertTrue(row.moveToFirst());
                    assertEquals(heldRevision, row.getLong(0));
                    assertEquals(0, row.getInt(1));
                    assertEquals(1, row.getInt(2));
                }
                if (receiptQueued) {
                    SwitchReply<Function1<Boolean, Unit>> reply = new SwitchReply<>(published -> {
                        model.settleHeldSwitch(published);
                        return Unit.INSTANCE;
                    });
                    Function1<Boolean, Unit> queued = reply.take();
                    assertNotNull(queued);
                    assertNull(reply.take());
                    if (cleanupFinished) queued.invoke(true);
                    // Otherwise discard the consumed UI callback as process death would.
                }
            }
            assertTrue(isolated.getSharedPreferences("b49-personal-tab-profiles", Context.MODE_PRIVATE)
                    .edit().remove("tab:" + originalId).commit());
            try (PersonalTabStore restarted = open(isolated)) {
                TabSnapshot restored = restarted.load();
                assertNotNull(restored);
                assertNull(restored.getSwitchRecovery());
                assertTrue(restored.getRecentlyClosed().isEmpty());
                if (cleanupFinished) {
                    assertFalse(restored.getTabs().stream().anyMatch(tab -> tab.getId().equals(originalId)));
                } else {
                    assertEquals(before.getTabs(), restored.getTabs());
                    assertEquals(before.getGroups(), restored.getGroups());
                    assertEquals(originalId, restored.getSelected());
                    assertEquals(identity, identities.read(originalId));
                    assertEquals(heldRevision + 1, restored.getRevision());
                }
                assertEquals(restored, restarted.load());
            }
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    new File(directory, "manual-personal-tabs.db").getPath(), null, SQLiteDatabase.OPEN_READONLY);
                 var rows = db.rawQuery("SELECT count(*) FROM recently_closed_tabs WHERE id LIKE ?",
                         new String[] {PREFIX + "%"})) {
                assertTrue(rows.moveToFirst());
                assertEquals(0, rows.getInt(0));
                assertEquals(2, db.getVersion()); // Recovery adds no schema or migration.
            }
            assertFalse(new String(Files.readAllBytes(new File(directory, "manual-personal-tabs.v1").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8)
                    .contains("b49-switch-v1\t"));
        } finally {
            target.deleteSharedPreferences(preferenceName);
            try (var paths = Files.walk(directory.toPath())) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toArray(java.nio.file.Path[]::new)) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private static PersonalTabStore open(Context context) {
        return PersonalRoomTabStoreKt.personal(PersonalTabStore.Companion, context, START);
    }

    /** Pause at a positive vote. Use the real Personal Activity, Room and process owner
     * with a controlled in-memory destination so recreation precedes the final request. */
    static final class Recreation {
        private final ManualTabs target = new ManualTabs(null, false, (before, after) -> Unit.INSTANCE,
                () -> UUID.randomUUID().toString(), () -> 0L, null);
        private final TabSnapshot reserved = target.reserveSwitchHome(null);
        private final PendingAdmission owner;
        private final String original;
        private final TabProfile identity;
        private boolean staleDelivery;

        private static ManualTabs model(ManualTabView tray) throws Exception {
            var field = tray.getClass().getDeclaredField("tabs");
            field.setAccessible(true);
            return (ManualTabs) field.get(tray);
        }

        private static java.util.Map<?, ?> profiles(ManualTabView tray) throws Exception {
            var field = tray.getClass().getDeclaredField("tabProfiles");
            field.setAccessible(true);
            return (java.util.Map<?, ?>) field.get(tray);
        }

        Recreation(ManualTabView old) throws Exception {
            ManualTabs source = model(old);
            original = source.getSnapshot().getSelected();
            identity = (TabProfile) profiles(old).get(original);
            assertNotNull(identity);
            assertNotNull(reserved);
            var sender = new SwitchSource(SystemClock.elapsedRealtime() + 120_000L, admission -> {
                if (admission == null || !source.holdForSwitch(original, admission, identity)) return null;
                return published -> {
                    staleDelivery = true;
                    return Unit.INSTANCE;
                };
            });
            var vote = sender.decide(true, SystemClock.elapsedRealtime());
            assertNotNull(vote);
            Handler ui = new Handler(Looper.getMainLooper());
            owner = new PendingAdmission(sender.getAdmission(), vote, SystemClock::elapsedRealtime,
                    task -> { ui.post(task); return Unit.INSTANCE; },
                    task -> { ui.removeCallbacks(task); return Unit.INSTANCE; });
            assertTrue(owner.start(ui::postDelayed));
        }

        void decide(ManualTabView current, boolean publish) throws Exception {
            var held = model(current).getSnapshot();
            assertEquals(owner.getAdmission().getId(), held.getSwitchRecovery().getAdmissionId());
            assertFalse(held.getTabs().stream().anyMatch(tab -> original.equals(tab.getId())));
            assertFalse(profiles(current).containsValue(identity));
            assertTrue(target.getSwitchPending());
            assertEquals(publish, target.commitSwitchHome(reserved, () -> owner.take(publish), () -> true));
        }

        void checkResult(ManualTabView current, boolean published) throws Exception {
            assertFalse(staleDelivery);
            assertNull(PendingAdmission.Companion.find(owner.getAdmission().getId()));
            assertFalse(target.getSwitchPending());
            assertEquals(published, target.getSnapshot() == reserved);
            var model = model(current);
            assertFalse(model.getSwitchPending());
            assertNull(model.getSnapshot().getSwitchRecovery());
            long sourceCopies = profiles(current).values().stream()
                    .filter(value -> ((TabProfile) value).getRef().equals(identity.getRef())).count();
            assertEquals(1L, sourceCopies + (target.getSnapshot() == reserved ? 1 : 0));
            if (!published) {
                assertEquals(original, model.getSnapshot().getSelected());
                assertEquals(identity, profiles(current).get(original));
            }
            try (PersonalTabStore observer = open(current.getContext())) {
                var disk = observer.readSnapshot();
                assertNull(disk.getSwitchRecovery());
                assertEquals(!published, disk.getTabs().stream().anyMatch(tab -> original.equals(tab.getId())));
            }
        }

        void cancel() { owner.take(false); }
    }

    /** Exercise the actual fallback tray's pruning boundary after a failed store load. */
    static void verifyFailedRestoreKeepsIdentities(ManualTabView tray) throws Exception {
        var recordsField = tray.getClass().getDeclaredField("personalProfileRecords");
        recordsField.setAccessible(true);
        PersonalProfileRecords records = (PersonalProfileRecords) recordsField.get(tray);
        var profilesField = tray.getClass().getDeclaredField("tabProfiles");
        profilesField.setAccessible(true);
        TabProfile identity = (TabProfile) ((java.util.Map<?, ?>) profilesField.get(tray)).values().iterator().next();
        String hiddenRow = UUID.randomUUID().toString();
        var failed = tray.getClass().getDeclaredField("restoreFailed");
        failed.setAccessible(true);
        boolean previous = failed.getBoolean(tray);
        var prune = tray.getClass().getDeclaredMethod("prunePages");
        prune.setAccessible(true);
        records.write(hiddenRow, identity);
        try {
            failed.setBoolean(tray, true);
            prune.invoke(tray);
            assertEquals("Fallback rows cannot delete an unread original identity", identity, records.read(hiddenRow));
            failed.setBoolean(tray, false);
            prune.invoke(tray);
            assertNull("An authoritative restored tray can still prune obsolete identities", records.read(hiddenRow));
        } finally {
            failed.setBoolean(tray, previous);
            records.discardUnpublished(hiddenRow, identity);
        }
    }

    static void verifyDeferredMetadataEventOrder(ManualTabView tray) throws Exception {
        var tabsField = tray.getClass().getDeclaredField("tabs");
        tabsField.setAccessible(true);
        ManualTabs tabs = (ManualTabs) tabsField.get(tray);
        String id = tabs.getSnapshot().getSelected();
        var profilesField = tray.getClass().getDeclaredField("tabProfiles");
        profilesField.setAccessible(true);
        TabProfile profile = (TabProfile) ((java.util.Map<?, ?>) profilesField.get(tray)).get(id);
        var enqueue = tray.getClass().getDeclaredMethod("rememberMetadata", String.class,
                boolean.class, kotlin.jvm.functions.Function0.class);
        enqueue.setAccessible(true);
        var flush = tray.getClass().getDeclaredMethod("flushSwitchMetadata");
        flush.setAccessible(true);
        try (AutoCloseable cleanup = () -> {
            if (tabs.getSwitchPending()) tabs.settleHeldSwitch(false);
            flush.invoke(tray);
        }) {
            // A popup hold blocks the same tray mutations without removing the peer row.
            assertTrue(tabs.holdForSwitch(null, new SwitchAdmission(UUID.randomUUID().toString(), 120_000L), profile));
            enqueue.invoke(tray, id, true, (kotlin.jvm.functions.Function0<Unit>) () -> {
                tabs.rememberTitle(id, "Old title"); return Unit.INSTANCE;
            });
            enqueue.invoke(tray, id, false, (kotlin.jvm.functions.Function0<Unit>) () -> {
                tabs.remember(id, START + "new-document"); return Unit.INSTANCE;
            });
            enqueue.invoke(tray, id, true, (kotlin.jvm.functions.Function0<Unit>) () -> {
                tabs.rememberTitle(id, "Latest peer title"); return Unit.INSTANCE;
            });
            tabs.settleHeldSwitch(false);
            flush.invoke(tray);
            var row = tabs.getSnapshot().getTabs().stream().filter(tab -> tab.getId().equals(id)).findFirst().get();
            assertEquals(START + "new-document", row.getAddress());
            assertEquals("Latest peer title", row.getTitle());
        }
    }
}

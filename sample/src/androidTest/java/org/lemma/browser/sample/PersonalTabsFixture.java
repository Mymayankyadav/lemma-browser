// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Isolates the Personal stores used by the instrumented tab and chrome fixtures. */
final class PersonalTabsFixture {
    @FunctionalInterface
    interface Check {
        void run(MainActivity activity, Context context, File snapshot) throws Exception;
    }

    private PersonalTabsFixture() {}

    static void withFreshTabs(Instrumentation instrumentation, Supplier<MainActivity> getActivity, Check check)
            throws Exception {
        Context context = instrumentation.getTargetContext();
        reset(context);
        MainActivity activity = getActivity.get();
        try {
            awaitCatalogueTitle(instrumentation, activity);
            check.run(activity, context, snapshot(context));
        } finally {
            instrumentation.runOnMainSync(getActivity.get()::finish);
            instrumentation.waitForIdleSync();
            reset(context);
        }
    }

    static File snapshot(Context context) {
        return new File(context.getNoBackupFilesDir(), "manual-personal-tabs.v1");
    }

    static void withReaderTabs(Instrumentation instrumentation, Activity taskRoot, Check check) throws Exception {
        Context context = instrumentation.getTargetContext();
        var browser = new AtomicReference<MainActivity>();
        try (AutoCloseable cleanup = () -> {
            taskRoot.runOnUiThread(taskRoot::finishAndRemoveTask);
            // Both destruction callbacks must finish before we reset the Personal store.
            awaitReaderWindow(taskRoot, () -> taskRoot.isDestroyed() &&
                    (browser.get() == null || browser.get().isDestroyed()), "destroy the Reader fixture task");
            reset(context);
        }) {
            reset(context);
            // The standard-launch root owns this task even if another singleTop browser survived
            // a font-scale change. Only this launch can satisfy our monitor.
            awaitReaderWindow(taskRoot, taskRoot::hasWindowFocus, "focus the Reader fixture task");
            String action = "org.lemma.browser.sample.READER_FIXTURE." + UUID.randomUUID();
            Intent intent = new Intent(action).setClass(taskRoot, MainActivity.class);
            var monitor = instrumentation.addMonitor(new IntentFilter(action), null, false);
            try {
                var launch = new FutureTask<Void>(() -> taskRoot.startActivity(intent), null);
                taskRoot.runOnUiThread(launch);
                launch.get(15, TimeUnit.SECONDS);
                browser.set((MainActivity) monitor.waitForActivityWithTimeout(15_000));
            } finally {
                instrumentation.removeMonitor(monitor);
            }
            MainActivity activity = browser.get();
            assertNotNull("Android did not create the Reader fixture browser", activity);
            assertEquals("The Reader browser must belong to the fixture task", taskRoot.getTaskId(), activity.getTaskId());
            awaitCatalogueTitle(instrumentation, activity);
            check.run(activity, context, snapshot(context));
        }
    }

    private static void awaitReaderWindow(Activity taskRoot, BooleanSupplier condition, String stage) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            var state = new FutureTask<>(condition::getAsBoolean);
            taskRoot.runOnUiThread(state);
            try {
                if (state.get(Math.max(1, deadline - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS)) return;
            } catch (TimeoutException blocked) {
                throw new AssertionError("Android's main thread did not " + stage, blocked);
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Android did not " + stage);
    }

    static void reset(Context context) throws IOException {
        // Both files belong to the disposable sample app. Room can restore the legacy snapshot.
        Files.deleteIfExists(snapshot(context).toPath());
        for (String suffix : new String[] {"", "-wal", "-shm", "-journal"}) {
            Files.deleteIfExists(new File(context.getNoBackupFilesDir(), "manual-personal-tabs.db" + suffix).toPath());
        }
    }

    static void awaitCatalogueTitle(Instrumentation instrumentation, MainActivity activity) {
        var title = new AtomicReference<String>();
        long deadline = SystemClock.elapsedRealtime() + 180_000;
        do {
            instrumentation.runOnMainSync(() -> title.set(activity.getTitle().toString()));
            if ("Lemma browser fixture".equals(title.get())) return;
            SystemClock.sleep(250);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals("Gecko did not load the catalogue", "Lemma browser fixture", title.get());
    }

    static boolean findControl(Instrumentation instrumentation, String label, boolean click, long timeoutMs,
            Class<?> controlType) {
        String samplePackage = instrumentation.getTargetContext().getPackageName();
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
            if (root != null && samplePackage.equals(String.valueOf(root.getPackageName()))) {
                ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
                queue.add(root);
                // Gecko supplies virtual children through its node provider, including the owned page link.
                for (int visited = 0; visited < 192 && !queue.isEmpty(); visited++) {
                    AccessibilityNodeInfo node = queue.removeFirst();
                    if (node.isVisibleToUser()
                            && (controlType == null || controlType.getName().equals(String.valueOf(node.getClassName())))
                            && (label.equals(String.valueOf(node.getText()))
                            || label.equals(String.valueOf(node.getContentDescription())))) {
                        if (!click || activateFixtureControl(node, samplePackage)) return true;
                    }
                    int children = Math.min(node.getChildCount(), 192 - queue.size());
                    for (int i = 0; i < children; i++) {
                        AccessibilityNodeInfo child = node.getChild(i);
                        if (child != null) queue.addLast(child);
                    }
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    private static boolean activateFixtureControl(AccessibilityNodeInfo node, String samplePackage) {
        for (int level = 0; level < 4 && node != null; level++, node = node.getParent()) {
            if (!node.isVisibleToUser() || !samplePackage.equals(String.valueOf(node.getPackageName()))) return false;
            if (node.isClickable() || node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        return false;
    }
}

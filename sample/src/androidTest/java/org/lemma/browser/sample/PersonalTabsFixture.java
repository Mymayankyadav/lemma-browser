// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;
import static junit.framework.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import org.lemma.browser.shell.omnibox.BrowserChromePreferences;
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
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Isolates the Personal stores used by the instrumented tab and chrome fixtures. */
final class PersonalTabsFixture {
    @FunctionalInterface
    interface Check {
        void run(MainActivity activity, Context context, File snapshot) throws Exception;
    }

    private PersonalTabsFixture() {}

    static MainActivity openFreshTabs(Instrumentation instrumentation, Supplier<MainActivity> getActivity)
            throws IOException {
        reset(instrumentation.getTargetContext());
        return getActivity.get();
    }

    static void withFreshTabs(Instrumentation instrumentation, Supplier<MainActivity> getActivity, Check check)
            throws Exception {
        Context context = instrumentation.getTargetContext();
        MainActivity activity = openFreshTabs(instrumentation, getActivity);
        try {
            awaitCatalogueTitle(instrumentation, activity);
            check.run(activity, context, snapshot(context));
        } finally {
            finishAndReset(instrumentation, getActivity.get());
        }
    }

    static void withFreshV12Tabs(Instrumentation instrumentation, Supplier<MainActivity> getActivity, Check check)
            throws Exception {
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        try {
            instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
            withFreshTabs(instrumentation, getActivity, check);
        } finally {
            instrumentation.runOnMainSync(() -> preferences.setV12Look(oldLook));
        }
    }

    /** A dedicated B49 fixture opts in explicitly; B42/B47 and other hosts retain the legacy default. */
    static void withFreshB49Tabs(Instrumentation instrumentation, Supplier<MainActivity> getActivity, Check check)
            throws Exception {
        withFreshProfileRouting(instrumentation, getActivity, true, check);
    }

    static void withFreshProfileRouting(Instrumentation instrumentation, Supplier<MainActivity> getActivity,
            boolean enabled, Check check) throws Exception {
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldEnabled = preferences.getPrivateByDefault();
        try {
            instrumentation.runOnMainSync(() -> preferences.setPrivateByDefault(enabled));
            withFreshV12Tabs(instrumentation, getActivity, check);
        } finally {
            instrumentation.runOnMainSync(() -> preferences.setPrivateByDefault(oldEnabled));
        }
    }

    /** Called on the UI thread; section labels may be transformed to all caps. */
    static void assertVisibleText(View root, String label) {
        assertTrue("Missing visible section: " + label, hasVisibleText(root, label));
    }

    private static boolean hasVisibleText(View view, String label) {
        if (!view.isShown()) return false;
        if (view instanceof TextView && label.equalsIgnoreCase(((TextView) view).getText().toString())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasVisibleText(group.getChildAt(i), label)) return true;
            }
        }
        return false;
    }

    static void finishAndReset(Instrumentation instrumentation, Activity activity) throws Exception {
        finishAndAwaitDestruction(activity);
        reset(instrumentation.getTargetContext());
    }

    static void finishAndAwaitDestruction(Activity activity) throws Exception {
        activity.runOnUiThread(activity::finish);
        // The main queue can go idle before Android delivers onDestroy. Until then Gecko
        // can still commit a location and the tab store can recreate its compatibility file.
        awaitWindow(activity, activity::isDestroyed, "destroy the previous tab host");
    }

    static File snapshot(Context context) {
        return new File(context.getNoBackupFilesDir(), "manual-personal-tabs.v1");
    }

    static void withPageToolsCatalogue(Instrumentation instrumentation, Activity taskRoot, Check check) throws Exception {
        Context context = instrumentation.getTargetContext();
        var browser = new AtomicReference<MainActivity>();
        try (AutoCloseable cleanup = () -> {
            // Both destruction callbacks must finish before we reset the Personal store.
            finishTask(taskRoot, browser.get(), "destroy the page-tools catalogue task");
            reset(context);
        }) {
            reset(context);
            // ActivityMonitor can return at onCreate while the previous browser task still owns focus.
            int taskId = taskRoot.getTaskId();
            assertTrue("The page-tools fixture host must own a live task", taskId >= 0);
            try (var focus = instrumentation.getUiAutomation().executeShellCommand("am task focus " + taskId)) {
                awaitWindow(taskRoot, taskRoot::hasWindowFocus, "focus the page-tools fixture task " + taskId);
            }
            String action = "org.lemma.browser.sample.PAGE_TOOLS_FIXTURE." + UUID.randomUUID();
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
            assertNotNull("Android did not create the page-tools catalogue browser", activity);
            assertEquals("The catalogue must belong to the fixture task", taskRoot.getTaskId(), activity.getTaskId());
            awaitCatalogueTitle(instrumentation, activity);
            check.run(activity, context, snapshot(context));
        }
    }

    static void finishTask(Activity root, Activity child, String stage) throws Exception {
        root.runOnUiThread(root::finishAndRemoveTask);
        awaitWindow(root, () -> root.isDestroyed() && (child == null || child.isDestroyed()), stage);
    }

    static void awaitWindow(Activity taskRoot, BooleanSupplier condition, String stage) throws Exception {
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
        // A timed-out fixture can unwind after the runner has opened the next fixture's store.
        if (FixtureDeadline.currentWorkerExpired()) return;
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
        return findControl(instrumentation, label, timeoutMs, controlType,
                node -> !click || activateFixtureControl(node, samplePackage));
    }

    static boolean findControl(Instrumentation instrumentation, String label, long timeoutMs,
            Class<?> controlType, Predicate<AccessibilityNodeInfo> accept) {
        return findMatchingControl(instrumentation, timeoutMs, controlType, node ->
                (label.equals(String.valueOf(node.getText()))
                        || label.equals(String.valueOf(node.getContentDescription()))) && accept.test(node));
    }

    static boolean findMatchingControl(Instrumentation instrumentation, long timeoutMs,
            Class<?> controlType, Predicate<AccessibilityNodeInfo> accept) {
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
                            && accept.test(node)) {
                        return true;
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

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.PrivateWindowActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabPreferences
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** The host opted into one browser window. The older fixtures keep checking a host that did not. */
@Suppress("DEPRECATION")
abstract class B60Fixture : GuardedBrowserFixtureTest() {
    internal fun oneWindow(newTabsPrivate: Boolean = true, run: (Instrumentation, MainActivity, Context, B49ProfilesFixture.RootPage) -> Unit) {
        val test = instrumentation
        val preferences = BrowserChromePreferences(test.targetContext)
        val before = preferences.oneWindow
        removeEmptyTasks(test.targetContext)
        try {
            test.runOnMainSync { preferences.oneWindow = true }
            PersonalTabsFixture.withFreshProfileRouting(test, this::getActivity, newTabsPrivate) { activity, context, _ ->
                B49ProfilesFixture.RootPage().use { page ->
                    // use() reports the case's own failure first, and one of the clean-up beside it.
                    AutoCloseable { finishPrivate(test, activity, context) }.use { run(test, activity, context, page) }
                }
            }
        } finally {
            test.runOnMainSync { preferences.oneWindow = before }
        }
    }

    /** Personal has to be usable again: a dialog that a case leaves open keeps the focus from it. */
    private fun finishPrivate(test: Instrumentation, activity: MainActivity, context: Context) {
        test.runOnMainSync { PrivateTabsActivity.stop(context) }
        if (!onMain(test, activity::isDestroyed)) {
            PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "finish the Private fixture")
        }
    }

    /**
     * Android can keep the entry of a task that an earlier case finished. Such an entry has no window and is not this
     * case's. A task with a window stays, and no case removes anything after its browser has opened, so [onlyTask] still
     * fails on every second task of the case itself.
     */
    protected fun removeEmptyTasks(context: Context) {
        val manager = context.getSystemService(ActivityManager::class.java)
        fun empty() = manager.appTasks.filter { task -> runCatching { task.taskInfo.numActivities == 0 }.getOrDefault(false) }
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var left = empty()
        while (left.isNotEmpty() && SystemClock.elapsedRealtime() < deadline) {
            for (task in left) {
                Log.w("B60Fixture", "removes an entry without windows: ${describe(task)}")
                // Android can drop the entry by itself between the two calls.
                try { task.finishAndRemoveTask() } catch (_: IllegalArgumentException) { }
            }
            SystemClock.sleep(50)
            left = empty()
        }
        assertTrue("Android kept entries without windows: ${left.map(::describe)}", left.isEmpty())
    }

    /** The browser's one task. appTasks also lists tasks that Recents hides, so a second one cannot escape this check. */
    protected fun onlyTask(context: Context): ActivityManager.AppTask {
        val tasks = context.getSystemService(ActivityManager::class.java).appTasks
        if (tasks.size != 1) throw AssertionError("expected one task, found ${tasks.size}: ${tasks.map(::describe)}")
        return tasks.single()
    }

    private fun describe(task: ActivityManager.AppTask): String = try {
        task.taskInfo.let {
            "#${it.taskId} opened as ${it.baseIntent.component?.className}, windows ${it.numActivities}, " +
                "first ${it.baseActivity?.className}, top ${it.topActivity?.className}"
        }
    } catch (gone: IllegalArgumentException) {
        "gone (${gone.message})"
    }

    protected fun withPin(test: Instrumentation, context: Context, run: () -> Unit) {
        val preferences = TabPreferences(context)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        // This is the dedicated clean CI emulator, never a user's handset.
        assertFalse("Fixture requires the clean emulator without a credential", keyguard.isDeviceSecure)
        try {
            shell(test, "locksettings set-pin $PIN")
            await("test credential installed") { keyguard.isDeviceSecure }
            assertTrue(preferences.setLockPrivateTabs(true))
            run()
        } finally {
            preferences.setLockPrivateTabs(false)
            shell(test, "locksettings clear --old $PIN")
        }
    }

    internal fun seed(test: Instrumentation, activity: MainActivity, page: B49ProfilesFixture.RootPage) {
        open(test, activity, page.address + "/seed")
        visible(test, "B49 seeded")
        click(test, "Read this root")
        visible(test, "B49 cookie=yes storage=yes")
    }

    protected fun open(test: Instrumentation, activity: MainActivity, url: String) {
        test.runOnMainSync { PrivateTabsActivity.open(activity, url) }
        visible(test, "Private, switch to Personal")
    }

    /** The owner's own way across: the profile control at the top of the tab list. */
    protected fun toPersonal(test: Instrumentation, activity: MainActivity) {
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_personal)
        PersonalTabsFixture.awaitWindow(activity, activity::hasWindowFocus, "bring Personal forward")
        B49DeviceControls.click(test, "Back to the page")
    }

    protected fun toPrivate(test: Instrumentation, activity: MainActivity) {
        B49DeviceControls.clickId(test, activity, R.id.browser_tabs)
        B49DeviceControls.clickId(test, activity, R.id.tab_switcher_private)
        PersonalTabsFixture.awaitWindow(activity, { !activity.hasWindowFocus() }, "bring Private forward")
        B49DeviceControls.click(test, "Back to the page")
        visible(test, "Private, switch to Personal")
    }

    /** Counts this window's own tiles; a tile of the other window has another id. */
    protected fun awaitOwnCards(test: Instrumentation, activity: MainActivity, count: Int) {
        val automation = test.uiAutomation
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            }
            await("expected $count tabs of this window") {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
                automation.rootInActiveWindow?.findAccessibilityNodeInfosByViewId(
                    activity.resources.getResourceName(R.id.tab_switcher_tab))?.count { it.isVisibleToUser } == count
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
    }

    protected fun notices(test: Instrumentation, context: Context): NotificationManager {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            test.uiAutomation.grantRuntimePermission(context.packageName, POST_NOTIFICATIONS)
        }
        return context.getSystemService(NotificationManager::class.java)
    }

    protected fun privatePid(context: Context): Int? = context.getSystemService(ActivityManager::class.java)
        .runningAppProcesses?.singleOrNull {
            it.uid == Process.myUid() && it.processName == context.packageName + ":lemma_private"
        }?.pid

    /** Reads the window's own flags from the window manager, so the other process cannot answer for itself. */
    protected fun secure(test: Instrumentation, activityName: String): Boolean {
        var found = false
        for (line in shell(test, "dumpsys -t 4 window windows").lineSequence().map(String::trim)) {
            if (line.startsWith("Window #")) {
                if (found) break
                found = line.contains("/$activityName}")
            } else if (found && line.startsWith("fl=")) return "SECURE" in line.removePrefix("fl=").split(' ')
        }
        throw AssertionError("No window of $activityName")
    }

    /** The list that named a Private tab is protected until one frame without the name has been drawn. */
    protected fun awaitUnprotectedPersonal(test: Instrumentation, message: String) =
        await(message) { !secure(test, MainActivity::class.java.name) }

    protected fun packageInFront(test: Instrumentation, context: Context) =
        test.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName

    protected fun locked(test: Instrumentation, context: Context, timeoutMs: Long) =
        PersonalTabsFixture.findControl(test, context.getString(R.string.private_tab_lock_title), false, timeoutMs, null)

    protected fun visible(test: Instrumentation, label: String) = B49DeviceControls.visible(test, label)
    protected fun click(test: Instrumentation, label: String) = B49DeviceControls.click(test, label)

    protected fun <T> onMain(test: Instrumentation, read: () -> T): T {
        val value = AtomicReference<T>()
        test.runOnMainSync { value.set(read()) }
        return value.get()
    }

    protected fun shell(test: Instrumentation, command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(test.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().toString(Charsets.UTF_8)
        }

    protected fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
        assertTrue(message, condition())
    }

    protected companion object {
        const val PRIVATE = "org.lemma.browser.shell.PrivateWindowActivity"
        const val NOTICE = "lemma-private-tabs"
        const val PIN = "853194"
    }
}

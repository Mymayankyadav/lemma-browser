// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.PrivateWindowActivity
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** What the installed manifest says about one window. */
internal data class WindowRules(
    val launchMode: Int,
    val documentLaunchMode: Int,
    val taskAffinity: String?,
    val process: String,
    val exported: Boolean,
    val hiddenFromRecents: Boolean,
)

/**
 * Android can reorder two windows of one task only if starting one never clears the other. A `singleTask` or
 * `singleInstance` browser window would close the Private window above it, so such a host keeps separate windows.
 */
internal fun canShareOneTask(browser: WindowRules, privateWindow: WindowRules, application: String): Boolean =
    listOf(browser, privateWindow).all { window ->
        (window.launchMode == ActivityInfo.LAUNCH_MULTIPLE || window.launchMode == ActivityInfo.LAUNCH_SINGLE_TOP) &&
            (window.documentLaunchMode == ActivityInfo.DOCUMENT_LAUNCH_NONE ||
                window.documentLaunchMode == ActivityInfo.DOCUMENT_LAUNCH_NEVER) &&
            !window.hiddenFromRecents
    } && !browser.taskAffinity.isNullOrEmpty() && browser.taskAffinity == privateWindow.taskAffinity &&
        browser.process == application && privateWindow.process == "$application:lemma_private" && !privateWindow.exported

/** One task of this app, as Android describes it: the classes of its first and its last window, and how many it has. */
internal data class TaskWindows(val base: String?, val top: String?, val count: Int)

/** Whether a task still holds both windows. Android names no window between the first and the last. */
internal fun holdsBoth(task: TaskWindows, browser: String, privateWindow: String): Boolean =
    task.count > 1 && (task.base == privateWindow || task.top == privateWindow ||
        task.base == browser && task.count - (if (task.top == browser) 0 else 1) > 1)

/** B60: the Personal and the Private window of one Lemma browser: one Android task, still two processes. */
internal object OneWindow {
    /** Bring the existing window forward. Never NEW_TASK or CLEAR_TOP: both would break the pair. */
    const val FLAGS = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP or
        Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_USER_ACTION

    fun on(activity: Activity): Boolean = when (activity) {
        is PrivateTabsActivity -> activity.oneWindow
        else -> on(activity, activity.componentName)
    }

    /** A Private window that is open stays part of the browser, also after the owner turned the setting for new tabs off. */
    fun on(context: Context, browser: ComponentName): Boolean = possible(context, browser) &&
        (BrowserChromePreferences(context).oneWindowEnabled() || bothOpen(context, browser))

    /** The host and its manifest allow one window. The owner's setting may still keep Private apart. */
    fun possible(context: Context, browser: ComponentName): Boolean {
        if (!BrowserChromePreferences(context).oneWindowPossible() || browser.packageName != context.packageName) return false
        val first = rules(context, browser) ?: return false
        val second = rules(context, ComponentName(context, PrivateWindowActivity::class.java)) ?: return false
        return canShareOneTask(first, second, context.applicationInfo.processName)
    }

    private fun bothOpen(context: Context, browser: ComponentName): Boolean {
        if (!processRuns(context, "${context.applicationInfo.processName}:lemma_private")) return false
        return context.getSystemService(ActivityManager::class.java)?.appTasks.orEmpty().any { task ->
            val info = runCatching { task.taskInfo }.getOrNull()
            info != null && holdsBoth(TaskWindows(info.baseActivity?.className, info.topActivity?.className, info.numActivities),
                browser.className, PrivateWindowActivity::class.java.name)
        }
    }

    private fun rules(context: Context, component: ComponentName): WindowRules? = try {
        context.packageManager.getActivityInfo(component, 0).let {
            WindowRules(it.launchMode, it.documentLaunchMode, it.taskAffinity, it.processName, it.exported,
                it.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Call right after startActivity: the window that follows is the same browser, not a new app. */
    @Suppress("DEPRECATION")
    fun withoutMotion(activity: Activity) = activity.overridePendingTransition(0, 0)

    /** The Private window's own opening and closing, also when Android runs them without a call by Lemma. */
    fun removeOwnMotion(activity: PrivateWindowActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    /** Asks Android about this app's own processes, so that looking for a window never starts its process. */
    fun processRuns(context: Context, process: String): Boolean =
        context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty().any {
            it.uid == Process.myUid() && it.processName == process
        }
}

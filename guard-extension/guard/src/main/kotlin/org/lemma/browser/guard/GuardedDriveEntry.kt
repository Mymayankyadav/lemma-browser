// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import org.lemma.browser.core.BrowserRuntime
import org.lemma.browser.rules.Decision

enum class DriveExit { TAKEOVER, STOPPED, UNAVAILABLE }

/** Opens a temporary Drive window over the owner's ordinary browsing activity. */
object GuardedDriveEntry {
    /**
     * Call from a focused personal activity after a trusted owner gesture. The activity underneath
     * keeps its ordinary session. The returned handle stops Drive. Rule callbacks run off the UI thread.
     */
    @JvmStatic
    fun open(
        activity: Activity, uri: String, policy: DrivePolicy, audit: AuditDestination,
        onExit: (DriveExit) -> Unit = {},
    ): AutoCloseable = launch(activity, uri, policy, audit, policy::evaluate, onExit)

    internal fun launch(
        activity: Activity, uri: String, policy: DrivePolicy, audit: AuditDestination,
        evaluate: (String?, String?, String?) -> Decision, onExit: (DriveExit) -> Unit,
    ): AutoCloseable {
        mainThread()
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && BrowserRuntime.isPersonalProcess(activity))
        check(activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed)
        val component = ComponentName(activity, GuardedDriveActivity::class.java)
        @Suppress("DEPRECATION")
        val host = activity.packageManager.getActivityInfo(component, 0)
        check(host.enabled && !host.exported && host.processName == activity.packageName + DriveLaunch.PROCESS)
        check(activity.applicationInfo.processName != host.processName)
        val origin = networkOrigin(uri, setOf("https", "http"))
        require(origin == policy.site || (activity.debuggable && origin?.startsWith("http://127.0.0.1:") == true))
        return DriveLease(activity, policy.configuration().toString(), evaluate, onExit).also { lease ->
            try {
                activity.startActivity(Intent().setComponent(component).putExtra(DriveLaunch.EXTRA, Bundle().apply {
                    putString("uri", uri)
                    putBinder("owner", lease.authority)
                    putBinder("exit", lease.exit.binder)
                    putBundle("audit", audit.endpoint(activity))
                }))
            } catch (error: RuntimeException) {
                lease.finish(DriveExit.UNAVAILABLE)
                throw error
            }
        }
    }
}

private class DriveLease(
    private val activity: Activity,
    private val configuration: String,
    private val evaluate: (String?, String?, String?) -> Decision,
    private val onExit: (DriveExit) -> Unit,
) : AutoCloseable, Application.ActivityLifecycleCallbacks {
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { finish(DriveExit.UNAVAILABLE) }
    private val hostDied = IBinder.DeathRecipient { main.post { finish(DriveExit.UNAVAILABLE) } }
    private var stopped = false
    private var host: Messenger? = null
    val exit = Messenger(Handler(main.looper) { message ->
        if (message.what == DriveLaunch.EXIT && message.sendingUid == Process.myUid()) {
            finish(DriveExit.entries.getOrElse(message.arg1) { DriveExit.UNAVAILABLE })
        }
        true
    })
    val authority = GuardChannel { code, data ->
        when (code) {
            GuardChannel.CLAIM -> claim(data)
            GuardChannel.CONFIGURATION -> configurationPage(data)
            GuardChannel.EVALUATE -> Bundle().apply {
                val result = if (active()) evaluate(
                    data.getString("initiator"), data.getString("destination"), data.getString("action"),
                ) else Decision.BLOCKED
                putString("decision", if (active()) result.wireName else Decision.BLOCKED.wireName)
            }
            else -> null
        }
    }

    init {
        activity.application.registerActivityLifecycleCallbacks(this)
        main.postDelayed(timeout, 30_000L)
    }

    @Synchronized
    private fun claim(data: Bundle): Bundle? {
        val receiver = data.getBinder("stop") ?: return null
        if (stopped || host != null) return null
        receiver.linkToDeath(hostDied, 0)
        host = Messenger(receiver)
        main.removeCallbacks(timeout)
        return Bundle().apply { putInt("length", configuration.length) }
    }

    @Synchronized
    private fun configurationPage(data: Bundle): Bundle? {
        val offset = data.getInt("offset", -1)
        if (stopped || host == null || offset !in configuration.indices) return null
        val end = minOf(offset + DriveLaunch.CHUNK_CHARS, configuration.length)
        return Bundle().apply { putString("chunk", configuration.substring(offset, end)) }
    }

    @Synchronized
    private fun active() = !stopped && host != null

    fun finish(reason: DriveExit) {
        val remote = synchronized(this) {
            if (stopped) return
            stopped = true
            host.also { host = null }
        }
        main.removeCallbacks(timeout)
        activity.application.unregisterActivityLifecycleCallbacks(this)
        if (remote != null) {
            try {
                remote.binder.unlinkToDeath(hostDied, 0)
            } catch (_: NoSuchElementException) {
                // Android can retire the death recipient before the UI callback runs.
            }
            remote.sendDriveMessage(DriveLaunch.STOP)
        }
        onExit(reason)
    }

    override fun close() {
        if (Looper.myLooper() == main.looper) finish(DriveExit.STOPPED) else main.post { finish(DriveExit.STOPPED) }
    }

    override fun onActivityDestroyed(owner: Activity) {
        if (owner === activity) close()
    }

    override fun onActivityCreated(owner: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(owner: Activity) = Unit
    override fun onActivityResumed(owner: Activity) = Unit
    override fun onActivityPaused(owner: Activity) = Unit
    override fun onActivityStopped(owner: Activity) = Unit
    override fun onActivitySaveInstanceState(owner: Activity, state: Bundle) = Unit
}

internal object DriveLaunch {
    const val PROCESS = ":lemma_drive"
    const val EXTRA = "org.lemma.browser.guard.DRIVE"
    const val STOP = 1
    const val EXIT = 2
    const val CHUNK_CHARS = 32_768
}

internal val Context.debuggable get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

internal fun Context.ownsDriveProcess(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    val process = packageName + DriveLaunch.PROCESS
    val declared = applicationInfo.processName
    return Application.getProcessName() == process && !declared.isNullOrBlank() &&
        declared != process && declared != DriveLaunch.PROCESS
}

internal fun Messenger.sendDriveMessage(what: Int, value: Int = 0) {
    try {
        send(Message.obtain(null, what, value, 0))
    } catch (_: RemoteException) {
        // The other process has already exited.
    }
}

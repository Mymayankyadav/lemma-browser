// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import org.lemma.browser.shell.profiles.readTabOrigin
import org.lemma.browser.shell.profiles.writeTabOrigin
import org.lemma.browser.shell.webAddress
import java.util.WeakHashMap

/** An explicit native owner hand-off; never an implicit external VIEW or an agent action. */
object PersonalHandoff {
    const val ACTION = "org.lemma.browser.action.OPEN_PERSONAL"
    private const val EXTRA = "org.lemma.browser.personalHandoff"
    private const val DESCRIPTOR = "org.lemma.browser.shell.PersonalHandoff"
    private const val READ = IBinder.FIRST_CALL_TRANSACTION
    private const val REPORT = READ + 1
    private const val TIMEOUT_MS = 10_000L
    private val hosts = WeakHashMap<Activity, ComponentName>()

    /** The host must be a non-exported activity in this app's Personal process. */
    fun registerHost(activity: Activity, component: ComponentName) {
        require(isHost(activity, component))
        hosts[activity] = component
    }

    internal fun hostFor(activity: Activity): ComponentName? = hosts[activity]?.takeIf { isHost(activity, it) }

    @Suppress("DEPRECATION")
    internal fun isHost(activity: Activity, component: ComponentName): Boolean {
        if (component.packageName != activity.packageName) return false
        return try {
            val info = activity.packageManager.getActivityInfo(component, 0)
            !info.exported && info.enabled && info.applicationInfo.uid == Process.myUid() &&
                info.processName == activity.applicationInfo.processName
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    internal fun open(activity: Activity, component: ComponentName?, url: String,
        onOpened: ((Boolean) -> Unit)? = null, origin: TabTransferOrigin? = null): Boolean {
        if (component == null || !isHost(activity, component) || activity.isFinishing || activity.isDestroyed) return false
        val target = canonical(url) ?: return false
        val capability = UrlCapability(target, onOpened).apply { this.origin = origin }
        val intent = Intent(ACTION).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtras(Bundle().apply { putBinder(EXTRA, capability) })
        return try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            capability.clear()
            false
        } catch (_: SecurityException) {
            capability.clear()
            false
        }
    }

    /** Call only from the registered, non-exported host activity. The returned URL is one-use. */
    fun receive(intent: Intent): String? = receiveRequest(intent)?.url

    /** Receiving hosts acknowledge only after their fresh tab has actually been selected. */
    fun receiveRequest(intent: Intent): ReceivedPersonalOpen? {
        if (intent.action != ACTION || intent.data != null || intent.clipData != null) return null
        val extras = intent.extras ?: return null
        if (extras.keySet() != setOf(EXTRA)) return null
        val endpoint = extras.getBinder(EXTRA) ?: return null
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            request.writeInterfaceToken(DESCRIPTOR)
            if (!endpoint.transact(READ, request, reply, 0)) return null
            reply.readException()
            val url = reply.readString()?.let(::canonical) ?: return null
            val origin = reply.readTabOrigin()
            ReceivedPersonalOpen(url, origin) { opened -> report(endpoint, opened) }
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            request.recycle()
            reply.recycle()
        }
    }

    private fun report(endpoint: IBinder, opened: Boolean) {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(DESCRIPTOR)
            request.writeInt(if (opened) 1 else 0)
            if (endpoint.transact(REPORT, request, reply, 0)) reply.readException()
        } catch (_: RemoteException) {
            // The sender has exited; no source tab remains to retire.
        } catch (_: RuntimeException) {
            // The sender will time out without retiring its tab.
        } finally {
            request.recycle()
            reply.recycle()
        }
    }

    class ReceivedPersonalOpen internal constructor(
        val url: String, val origin: TabTransferOrigin?, private val report: (Boolean) -> Unit,
    ) {
        private var completed = false
        fun complete(opened: Boolean) {
            if (completed) return
            completed = true
            report(opened)
        }
    }

    private fun canonical(url: String): String? = when {
        url == "about:blank" -> url
        url.length > 8192 -> null
        else -> webAddress(url)?.toASCIIString()?.takeIf { it.length <= 8192 }
    }

    private class UrlCapability(url: String, onOpened: ((Boolean) -> Unit)?) : Binder() {
        private val main = Handler(Looper.getMainLooper())
        private val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        private val value = OneUsePersonalUrl(url, deadline)
        private val timeout = Runnable { clear() }
        private var callback = onOpened
        private var claimed = false
        internal var origin: TabTransferOrigin? = null

        init { main.postDelayed(timeout, TIMEOUT_MS) }

        @Synchronized fun clear() = finish(false)

        private fun finish(opened: Boolean) {
            value.clear()
            main.removeCallbacks(timeout)
            val listener = callback
            callback = null
            if (listener != null) main.post { listener(opened) }
        }

        @Synchronized override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != READ && code != REPORT) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
            data.enforceInterface(DESCRIPTOR)
            if (SystemClock.elapsedRealtime() >= deadline) finish(false)
            if (code == READ) {
                if (data.dataAvail() != 0) return false
                val url = value.take(SystemClock.elapsedRealtime())
                if (url != null) claimed = true
                if (callback == null) finish(false)
                reply.writeNoException()
                reply.writeString(url)
                reply.writeTabOrigin(origin)
            } else {
                val opened = data.readInt()
                if (data.dataAvail() != 0 || opened !in 0..1 || !claimed) return false
                finish(opened == 1)
                reply.writeNoException()
            }
            return true
        }
    }
}

/** One URL, one read, with a monotonic deadline; expiry and replay both return null. */
internal class OneUsePersonalUrl(url: String, private val deadline: Long) {
    private var pending: String? = url

    @Synchronized fun take(now: Long): String? {
        val result = pending.takeIf { now < deadline }
        pending = null
        return result
    }

    @Synchronized fun clear() { pending = null }
}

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
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.webAddress
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** An explicit native owner hand-off; never an implicit external VIEW or an agent action. */
object PersonalHandoff {
    const val ACTION = "org.lemma.browser.action.OPEN_PERSONAL"
    private const val EXTRA = "org.lemma.browser.personalHandoff"
    private const val DESCRIPTOR = "org.lemma.browser.shell.PersonalHandoff"
    private const val READ = IBinder.FIRST_CALL_TRANSACTION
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
        onOpened: HoldSource? = null, origin: TabTransferOrigin? = null): Boolean {
        if (component == null || !isHost(activity, component) || activity.isFinishing || activity.isDestroyed) return false
        val target = canonical(url) ?: return false
        val capability = UrlCapability(target, onOpened).also { it.origin = origin }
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
    fun receive(intent: Intent): String? = receiveRequest(intent)?.let { request ->
        if (request.origin?.switching == true) {
            request.complete(false)
            null
        } else request.url
    }

    /** Hosts call openIn on the receiving UI thread, including after a mailbox delay. */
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
            val deadline = reply.readLong()
            if (reply.dataAvail() != 0 || SystemClock.elapsedRealtime() >= deadline) return null
            ReceivedPersonalOpen(url, origin, deadline, endpoint)
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            request.recycle()
            reply.recycle()
        }
    }

    class ReceivedPersonalOpen internal constructor(
        val url: String, val origin: TabTransferOrigin?, val expiresAtElapsed: Long, private val endpoint: IBinder,
    ) {
        private val completed = AtomicBoolean()

        /** True means a link opened or a blank was reserved. Only a positive source receipt publishes its ref. */
        fun openIn(tray: ManualTabView): Boolean {
            if (Looper.myLooper() != Looper.getMainLooper() || !completed.compareAndSet(false, true)) return false
            if (origin?.switching != true) {
                return SystemClock.elapsedRealtime() < expiresAtElapsed && tray.openPersonalAddress(url, origin)
            }
            val destination = switchDestination(endpoint, DESCRIPTOR, expiresAtElapsed)
            return destination.admit { deadline ->
                if (url == "about:blank" && tray.canReceivePersonalTab()) {
                    tray.stageProfileSwitch(origin, deadline, destination::isCurrent)
                } else null
            }
        }

        /** A trailing host callback after openIn is a no-op. Neither value of [opened] can commit a switch. */
        fun complete(opened: Boolean) {
            if (!completed.compareAndSet(false, true)) return
            if (origin?.switching == true) switchDestination(endpoint, DESCRIPTOR, expiresAtElapsed).admit { null }
        }
    }

    private fun canonical(url: String): String? = when {
        url == "about:blank" -> url
        url.length > 8192 -> null
        else -> webAddress(url)?.toASCIIString()?.takeIf { it.length <= 8192 }
    }

    private class UrlCapability(url: String, onOpened: HoldSource?) : Binder() {
        private val main = Handler(Looper.getMainLooper())
        private val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        private val value = OneUsePersonalUrl(url, deadline)
        private val timeout = Runnable { clear() }
        private val source = onOpened?.let { SwitchSource(deadline, it) }
        private var claimed = false
        internal var origin: TabTransferOrigin? = null

        init { main.postDelayed(timeout, TIMEOUT_MS) }

        @Synchronized fun clear() {
            value.clear()
            claimed = false
            main.removeCallbacks(timeout)
            source?.let { main.post { it.decide(false, SystemClock.elapsedRealtime()) } }
        }

        @Synchronized override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != READ && code != REPORT_SWITCH) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
            data.enforceInterface(DESCRIPTOR)
            if (SystemClock.elapsedRealtime() >= deadline) clear()
            if (code == READ) {
                if (data.dataAvail() != 0) return false
                val url = value.take(SystemClock.elapsedRealtime())
                if (url != null) claimed = true
                if (source == null) clear()
                reply.writeNoException()
                reply.writeString(url)
                reply.writeTabOrigin(if (url != null) origin else null)
                reply.writeLong(deadline)
            } else {
                if (!claimed || origin?.switching != true || source == null || !source.receiveReport(data, reply, main)) return false
                claimed = false
                main.removeCallbacks(timeout)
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

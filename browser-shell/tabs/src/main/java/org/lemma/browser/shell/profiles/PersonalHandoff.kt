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
import org.lemma.browser.shell.webAddress
import java.util.WeakHashMap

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

    internal fun open(activity: Activity, component: ComponentName?, url: String): Boolean {
        if (component == null || !isHost(activity, component) || activity.isFinishing || activity.isDestroyed) return false
        val target = canonical(url) ?: return false
        val capability = UrlCapability(target)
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
    fun receive(intent: Intent): String? {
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
            reply.readString()?.let(::canonical)
        } catch (_: RemoteException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            request.recycle()
            reply.recycle()
        }
    }

    private fun canonical(url: String): String? = when {
        url == "about:blank" -> url
        url.length > 8192 -> null
        else -> webAddress(url)?.toASCIIString()?.takeIf { it.length <= 8192 }
    }

    private class UrlCapability(url: String) : Binder() {
        private val main = Handler(Looper.getMainLooper())
        private val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        private val value = OneUsePersonalUrl(url, deadline)
        private val timeout = Runnable { clear() }

        init { main.postDelayed(timeout, TIMEOUT_MS) }

        fun clear() {
            value.clear()
            main.removeCallbacks(timeout)
        }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != READ) return super.onTransact(code, data, reply, flags)
            if (reply == null || Binder.getCallingUid() != Process.myUid()) return false
            data.enforceInterface(DESCRIPTOR)
            if (data.dataAvail() != 0) return false
            val url = value.take(SystemClock.elapsedRealtime())
            clear()
            reply.writeNoException()
            reply.writeString(url)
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

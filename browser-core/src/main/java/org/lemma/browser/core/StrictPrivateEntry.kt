// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

enum class StrictPrivateResult {
    OPENED_STRICT,
    UNSUPPORTED_API,
    UNSUPPORTED_HOST,
    WRONG_THREAD,
    NOT_FOREGROUND,
    POLICY_UNAVAILABLE,
    UNAVAILABLE,
    CANCELLED,
    TIMED_OUT,
}

/** Explicit foreground entry. The destination owns the page and exposes no page handle. */
object StrictPrivateEntry {
    private val generations = AtomicLong()

    /**
     * Call in response to a trusted, visible user action. The callback runs once on the main thread.
     * Closing the returned request cancels a pending launch. The destination has its own close action.
     */
    @JvmStatic
    fun openPrivate(activity: Activity, onResult: (StrictPrivateResult) -> Unit): StrictPrivateRequest {
        val request = StrictPrivateRequest(generations.incrementAndGet(), onResult)
        val component = ComponentName(activity, StrictPrivateHostActivity::class.java)
        val refusal = when {
            Looper.myLooper() != Looper.getMainLooper() -> StrictPrivateResult.WRONG_THREAD
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> StrictPrivateResult.UNSUPPORTED_API
            !BrowserRuntime.isPersonalProcess(activity) && !BrowserRuntime.isPrivateProcess(activity) ->
                StrictPrivateResult.UNSUPPORTED_HOST
            !isDedicatedHostEnabled(activity, component) -> StrictPrivateResult.UNSUPPORTED_HOST
            !activity.hasWindowFocus() || activity.isFinishing || activity.isDestroyed ->
                StrictPrivateResult.NOT_FOREGROUND
            else -> null
        }
        if (refusal != null) {
            request.finish(refusal)
        } else {
            request.watchOrigin(activity)
            try {
                val launch = Intent().setComponent(component).putExtra(StrictPrivateProtocol.REQUEST, request.payload())
                activity.startActivity(launch)
            } catch (_: ActivityNotFoundException) {
                request.finish(StrictPrivateResult.UNSUPPORTED_HOST)
            } catch (_: SecurityException) {
                request.finish(StrictPrivateResult.UNAVAILABLE)
            }
        }
        return request
    }

    @Suppress("DEPRECATION")
    private fun isDedicatedHostEnabled(activity: Activity, component: ComponentName): Boolean = try {
        val info = activity.packageManager.getActivityInfo(component, 0)
        info.enabled && !info.exported && info.processName == activity.packageName + BrowserRuntime.PRIVATE_PROCESS
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}

/** Cancellation for one foreground launch. No browsing state crosses this boundary. */
class StrictPrivateRequest internal constructor(
    private val generation: Long,
    onResult: (StrictPrivateResult) -> Unit,
) : AutoCloseable {
    private val id = UUID.randomUUID().toString()
    private val ui = Handler(Looper.getMainLooper())
    private val deadline = SystemClock.elapsedRealtime() + StrictPrivateProtocol.TIMEOUT_MS
    private val timeout = Runnable { finish(StrictPrivateResult.TIMED_OUT) }
    private var callback: ((StrictPrivateResult) -> Unit)? = onResult
    private var hostGeneration = 0L
    private var stopWatching: (() -> Unit)? = null
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in StrictPrivateProtocol.CLAIM..StrictPrivateProtocol.FAILED) {
                return super.onTransact(code, data, reply, flags)
            }
            if (reply == null) return false
            data.enforceInterface(StrictPrivateProtocol.DESCRIPTOR)
            val receivedId = data.readString()
            val receivedGeneration = data.readLong()
            val receivedHost = data.readLong()
            val accepted = Binder.getCallingUid() == Process.myUid() && receivedId == id &&
                receivedGeneration == generation && data.dataAvail() == 0 && accept(code, receivedHost)
            reply.writeNoException()
            reply.writeInt(if (accepted) 1 else 0)
            return true
        }
    }

    internal fun payload(): Bundle = Bundle().apply {
        putString(StrictPrivateProtocol.ID, id)
        putLong(StrictPrivateProtocol.GENERATION, generation)
        putBinder(StrictPrivateProtocol.ENDPOINT, endpoint)
    }

    @Synchronized
    internal fun watchOrigin(activity: Activity) {
        if (callback == null || stopWatching != null) return
        val application = activity.application
        val watcher = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPreDestroyed(owner: Activity) {
                if (owner === activity) close()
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
        stopWatching = { application.unregisterActivityLifecycleCallbacks(watcher) }
        application.registerActivityLifecycleCallbacks(watcher)
        ui.postDelayed(timeout, StrictPrivateProtocol.TIMEOUT_MS)
    }

    @Synchronized
    private fun accept(code: Int, receivedHost: Long): Boolean {
        if (callback == null || generation <= 0 || receivedHost <= 0) return false
        if (SystemClock.elapsedRealtime() >= deadline) {
            finish(StrictPrivateResult.TIMED_OUT)
            return false
        }
        if (code == StrictPrivateProtocol.CLAIM) {
            if (hostGeneration != 0L) return false
            hostGeneration = receivedHost
            return true
        }
        if (hostGeneration != receivedHost) return false
        return when (code) {
            StrictPrivateProtocol.OPENED -> finish(StrictPrivateResult.OPENED_STRICT)
            StrictPrivateProtocol.POLICY_FAILED -> finish(StrictPrivateResult.POLICY_UNAVAILABLE)
            StrictPrivateProtocol.FAILED -> finish(StrictPrivateResult.UNAVAILABLE)
            else -> false
        }
    }

    @Synchronized
    internal fun finish(result: StrictPrivateResult): Boolean {
        val listener = callback ?: return false
        callback = null
        val release = stopWatching
        stopWatching = null
        ui.removeCallbacks(timeout)
        ui.post {
            release?.invoke()
            listener(result)
        }
        return true
    }

    override fun close() {
        finish(StrictPrivateResult.CANCELLED)
    }
}

/** Private rendezvous between the initiating foreground activity and its dedicated host. */
internal object StrictPrivateProtocol {
    const val REQUEST = "org.lemma.browser.strictPrivate.request"
    const val ID = "id"
    const val GENERATION = "generation"
    const val ENDPOINT = "endpoint"
    const val DESCRIPTOR = "org.lemma.browser.strictPrivate"
    const val TIMEOUT_MS = 30_000L
    const val CLAIM = IBinder.FIRST_CALL_TRANSACTION
    const val OPENED = CLAIM + 1
    const val POLICY_FAILED = CLAIM + 2
    const val FAILED = CLAIM + 3

    fun send(payload: Bundle, hostGeneration: Long, code: Int): Boolean {
        val id = payload.getString(ID)?.takeIf { it.isNotEmpty() } ?: return false
        val generation = payload.getLong(GENERATION).takeIf { it > 0 } ?: return false
        val endpoint = payload.getBinder(ENDPOINT) ?: return false
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            request.writeInterfaceToken(DESCRIPTOR)
            request.writeString(id)
            request.writeLong(generation)
            request.writeLong(hostGeneration)
            if (!endpoint.transact(code, request, reply, 0)) return false
            reply.readException()
            reply.readInt() == 1
        } catch (_: RemoteException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            reply.recycle()
            request.recycle()
        }
    }
}

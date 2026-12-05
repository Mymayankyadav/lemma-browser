// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/** Reuses a single guard across successive Drive attachments in a dedicated Gecko runtime. */
class GuardedDriveHost internal constructor(
    private val context: Context,
    private val runtime: GeckoRuntime,
    private val guard: NetworkGuard,
) {
    private val main = Handler(Looper.getMainLooper())
    private var attached = false

    /** The host supplies the owner's approved policy and restores their ordinary tab on takeover. */
    fun open(uri: String, policy: DrivePolicy, onOwnerControl: () -> Unit): GeckoResult<GuardedDrivePage> =
        open(uri, policy.scope(), onOwnerControl, {})

    internal fun open(
        uri: String, scope: DriveScope, onOwnerControl: () -> Unit, onRetired: () -> Unit,
        canOpen: () -> Boolean = { true },
        onOpened: (GuardedDrivePage) -> Unit = {},
    ): GeckoResult<GuardedDrivePage> {
        mainThread()
        check(!attached) { "Drive already has an active attachment" }
        attached = true
        val result = GeckoResult<GuardedDrivePage>()
        guard.drive(scope).accept({
            main.post {
                if (!canOpen()) {
                    attached = false
                    result.completeExceptionally(IllegalStateException("Drive attachment ended"))
                    return@post
                }
                val page = GuardedDrivePage(context, guard, scope, onOwnerControl) {
                    attached = false
                    onRetired()
                }
                try {
                    page.open(runtime, uri)
                    onOpened(page)
                    result.complete(page)
                } catch (error: RuntimeException) {
                    page.close()
                    result.completeExceptionally(error)
                }
            }
        }, { error ->
            main.post {
                attached = false
                if (canOpen()) guard.stop().accept({}, {})
                result.completeExceptionally(error ?: IllegalStateException("Drive page unavailable"))
            }
        })
        return result
    }

    companion object {
        fun install(context: Context, runtime: GeckoRuntime, audit: NetworkAudit): GeckoResult<GuardedDriveHost> {
            mainThread()
            check(context.ownsDriveProcess()) { "Drive requires the dedicated guard process" }
            val sink = GuardAudit { decision ->
                audit.record(decision)
                GeckoResult.fromValue(Unit)
            }
            return NetworkGuard.install(context, runtime, sink, "lemma-drive-audit.sqlite").map { network ->
                GuardedDriveHost(context, runtime, checkNotNull(network))
            }
        }
    }
}

class GuardedDrivePage internal constructor(
    context: Context,
    private val guard: NetworkGuard,
    private var scope: DriveScope,
    private val onOwnerControl: () -> Unit,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val session = GeckoSession(GeckoSessionSettings.Builder()
        .usePrivateMode(true).useTrackingProtection(true).build())
    private var closed = false
    private val geckoView = object : GeckoView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (!closed && event.actionMasked == MotionEvent.ACTION_DOWN) {
                close()
                onOwnerControl()
            }
            // The takeover gesture retires the AI context before the owner resumes their tab.
            return true
        }
    }

    val view: View get() = geckoView

    /** The Drive caller passes its approved site policy before requesting a navigation. */
    fun navigateApproved(uri: String, policy: DrivePolicy? = null): GeckoResult<Unit> {
        mainThread()
        check(!closed) { "The Drive page is closed" }
        if (policy != null) scope = policy.scope()
        return guard.drive(scope).map {
            check(!closed) { "The Drive page is closed" }
            session.loadUri(uri)
        }
    }

    internal fun open(runtime: GeckoRuntime, uri: String) {
        guard.watchSession(::close)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny>? {
                if (closed) return GeckoResult.deny()
                val decision = guard.navigationDecision(request.uri)
                if (decision != null || request.isDirectNavigation) return decision
                // Revoke holds owned by the previous document before Gecko proceeds.
                return guard.drive(scope).then({
                    if (closed) GeckoResult.deny() else GeckoResult.allow()
                }, { GeckoResult.deny() })
            }

            override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny>? = if (closed) GeckoResult.deny() else guard.navigationDecision(request.uri)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                guard.reportNavigationDenial("new-window")
                return null
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = close()
            override fun onKill(session: GeckoSession) = close()
        }
        session.open(runtime)
        session.setActive(true)
        geckoView.setSession(session)
        session.loadUri(uri)
    }

    override fun close() {
        mainThread()
        if (closed) return
        closed = true
        guard.stop().accept({}, {})
        try {
            geckoView.releaseSession()
        } finally {
            try {
                if (session.isOpen) session.close()
            } finally {
                onClose()
            }
        }
    }
}

internal fun mainThread() {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Drive pages require the Android main thread" }
}

private fun DrivePolicy.scope() = DriveScope(configuration()) { initiator, destination, action ->
    GeckoResult.fromValue(evaluate(initiator, destination, action))
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import org.lemma.browser.agent.GeckoPopupHandoff
import org.lemma.browser.agent.StepRunner
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.net.URI

/** Reuses a single guard across successive Drive attachments in a dedicated Gecko runtime. */
internal class GuardedDriveHost(
    private val context: Context,
    private val runtime: GeckoRuntime,
    private val guard: NetworkGuard,
) {
    private val main = Handler(Looper.getMainLooper())
    private var attached = false

    internal fun open(
        uri: String, scope: DriveScope, onOwnerControl: () -> Unit, onRetired: () -> Unit,
        canOpen: () -> Boolean = { true },
        onPaymentHandoff: (String) -> Unit = {},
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
                val page = GuardedDrivePage(context, guard, scope, onOwnerControl, onPaymentHandoff) {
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

}

internal class GuardedDrivePage(
    context: Context,
    private val guard: NetworkGuard,
    private var scope: DriveScope,
    private val onOwnerControl: () -> Unit,
    private val onPaymentHandoff: (String) -> Unit,
    private val onClose: () -> Unit,
) : AutoCloseable {
    private val tabs = linkedMapOf<GeckoSession, GeckoSession?>()
    private val popups = GeckoPopupHandoff()
    private var closed = false
    var paused = false
        private set
    private var paymentObservation: AutoCloseable? = null
    private val geckoView = object : GeckoView(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (!closed && !paused && event.actionMasked == MotionEvent.ACTION_DOWN) {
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
        val session = checkNotNull(geckoView.session)
        check(!closed && !paused) { "The Drive page cannot navigate" }
        if (policy != null) scope = DriveScope(policy.configuration(), scope.audit) { initiator, destination, action ->
            GeckoResult.fromValue(policy.evaluate(initiator, destination, action))
        }
        return guard.drive(scope).map {
            check(!closed && !paused && geckoView.session === session) { "The Drive page cannot navigate" }
            session.loadUri(uri)
        }
    }

    internal fun open(runtime: GeckoRuntime, uri: String) {
        guard.watchSession(::close)
        paymentObservation = guard.observePayments({ _, _, _ ->
            if (!closed && !paused) {
                paused = true
                // Publish only after the guard revokes the active scope and cancels pending releases.
                val site = URI(scope.configuration.getString("site")).host
                guard.pauseDrive().accept({ if (!closed) onPaymentHandoff(site) }, { close() })
            }
        }, { _, _, _ -> null }, ::close)
        val session = createSession()
        session.open(runtime)
        session.setActive(true)
        select(session)
        session.loadUri(uri)
    }

    private fun createSession(opener: GeckoSession? = null): GeckoSession {
        val session = GeckoSession(GeckoSessionSettings.Builder()
            .usePrivateMode(true).useTrackingProtection(true).build())
        tabs[session] = opener
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny>? {
                val audit = scope.audit
                if (closed || session !in tabs) return guard.denyNavigation(audit, "navigation-closed")
                if (paused) return guard.denyNavigation(audit, "navigation-paused")
                val decision = guard.navigationDecision(request.uri, audit)
                if (decision != null || request.isDirectNavigation) return decision
                // Revoke holds owned by the previous document before Gecko proceeds.
                val configured = guard.drive(scope)
                val revision = guard.auditRevision
                return afterNavigationConfiguration(
                    configured, { !closed && !paused && session in tabs && guard.auditRevision == revision },
                    audit, revision, guard::enqueueNativeAudit,
                )
            }

            override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny>? =
                if (closed || session !in tabs) guard.denyNavigation(scope.audit, "navigation-closed")
                else if (paused) guard.denyNavigation(scope.audit, "navigation-paused")
                else guard.navigationDecision(request.uri, scope.audit)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                return popups.handOff(session) {
                    if (closed || paused || geckoView.session !== session || tabs.size >= StepRunner.MAX_TABS) {
                        guard.reportNavigationDenial(scope.audit, "new-window")
                        null
                    } else if (guard.navigationDecision(uri, scope.audit) != null) null
                    else createSession(opener = session).also(::select)
                }
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = close()
            override fun onKill(session: GeckoSession) = close()
            override fun onCloseRequest(session: GeckoSession) {
                val parent = tabs[session] ?: return
                if (geckoView.session === session) select(parent.takeIf(tabs::containsKey) ?: tabs.keys.first())
                tabs.remove(session)
                popups.close(session)
            }
        }
        return session
    }

    private fun select(session: GeckoSession) {
        geckoView.releaseSession()
        geckoView.setSession(session)
    }

    override fun close() {
        mainThread()
        if (closed) return
        closed = true
        paymentObservation?.close()
        paymentObservation = null
        guard.stop().accept({}, {})
        try {
            geckoView.releaseSession()
        } finally {
            try {
                val owned = tabs.keys.toList()
                tabs.clear()
                owned.forEach(popups::close)
            } finally {
                onClose()
            }
        }
    }
}

internal fun mainThread() {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Drive pages require the Android main thread" }
}

internal fun afterNavigationConfiguration(
    configured: GeckoResult<Unit>, canContinue: () -> Boolean, audit: AuditChannel, revision: String,
    enqueue: (AuditChannel, NetworkDecision) -> Unit,
): GeckoResult<AllowOrDeny> {
    fun deny(): GeckoResult<AllowOrDeny> {
        enqueue(audit, navigationDenial(revision, "navigation-configuration"))
        return GeckoResult.deny()
    }
    return configured.then({ if (canContinue()) GeckoResult.allow() else deny() }, { deny() })
}

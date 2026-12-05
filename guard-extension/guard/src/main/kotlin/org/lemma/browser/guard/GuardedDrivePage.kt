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

/**
 * An isolated tab for an authorized Drive attachment. The host retains the owner's original
 * tab in the ordinary browsing runtime and restores that tab through [onOwnerControl].
 */
class GuardedDrivePage private constructor(
    context: Context,
    private val guard: NetworkGuard,
    private val onOwnerControl: () -> Unit,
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

    /** The Drive caller obtains its step authorization before requesting a navigation. */
    fun navigateApproved(uri: String) {
        mainThread()
        check(!closed) { "The Drive page is closed" }
        session.loadUri(uri)
    }

    private fun open(runtime: GeckoRuntime, uri: String) {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest):
                GeckoResult<AllowOrDeny>? = guard.navigationDecision(request.uri)
        }
        session.open(runtime)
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
            if (session.isOpen) session.close()
        }
    }

    companion object {
        /** The host supplies a dedicated Gecko runtime and the owner's approved policy. */
        fun open(
            context: Context,
            runtime: GeckoRuntime,
            uri: String,
            policy: DrivePolicy,
            audit: NetworkAudit,
            onOwnerControl: () -> Unit,
        ): GeckoResult<GuardedDrivePage> {
            mainThread()
            val result = GeckoResult<GuardedDrivePage>()
            val main = Handler(Looper.getMainLooper())
            val fail = GeckoResult.Consumer<Throwable> { error ->
                result.completeExceptionally(error ?: IllegalStateException("Drive page unavailable"))
            }
            NetworkGuard.install(runtime, audit).accept({ installed ->
                main.post {
                    if (installed == null) {
                        fail.accept(null)
                    } else {
                        installed.drive(policy).accept({
                            val page = GuardedDrivePage(context, installed, onOwnerControl)
                            try {
                                page.open(runtime, uri)
                                result.complete(page)
                            } catch (error: RuntimeException) {
                                page.close()
                                fail.accept(error)
                            }
                        }, fail)
                    }
                }
            }, fail)
            return result
        }

        private fun mainThread() {
            check(Looper.myLooper() == Looper.getMainLooper()) { "Drive page requires the Android main thread" }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.shell.R
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

class GeckoTabSessionView(val view: GeckoView) : TabSessionView<GeckoSession> {
    override val session: GeckoSession? get() = view.session

    // Each new mini window obtains a fresh port for the same full view. The listener belongs
    // to the actual rendering view so even a different port can cancel it on the next transfer.
    private val pending get() = view.getTag(R.id.transferred_document) as? TransferredDocument

    override fun releaseSession(): GeckoSession? = view.releaseSession()?.also {
        pending?.cancel()
        notifyDocumentChanged()
    }

    override fun setSession(session: GeckoSession) {
        val previous = view.session
        view.setSession(session)
        if (view.session === previous) return
        pending?.cancel()
        val manager = view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (manager?.isEnabled != true) {
            notifyDocumentChanged()
            return
        }
        val compositor = session.compositorController
        val document = TransferredDocument(
            announce = ::notifyDocumentChanged,
            subscribe = compositor::addDrawCallback,
            unsubscribe = {
                compositor.removeDrawCallback(it)
                if (pending === it) view.setTag(R.id.transferred_document, null)
            },
            post = { view.post(it) },
            ownsPage = { view.session === session && session.accessibility.view === view },
            visible = {
                view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE &&
                    view.getGlobalVisibleRect(Rect())
            },
        )
        view.setTag(R.id.transferred_document, document)
        document.attached()
    }

    private fun notifyDocumentChanged() {
        // Gecko 145 swaps the virtual accessibility provider without announcing its new subtree.
        view.parent?.notifySubtreeAccessibilityStateChanged(view, view, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
    }
}

/** Uses the session's own profile, including the contexts used by Drive and agent lookups. */
fun geckoTabSessionKind(session: GeckoSession): TabSessionKind {
    val settings = session.settings
    val context = settings.contextId
    return when {
        context?.startsWith("lemma-drive-") == true -> TabSessionKind.DRIVE
        context?.startsWith("ai:") == true -> TabSessionKind.AI
        settings.usePrivateMode -> TabSessionKind.PRIVATE
        context == "personal" -> TabSessionKind.PERSONAL
        else -> TabSessionKind.OTHER
    }
}

fun geckoPersonalTabs(miniView: GeckoView): MiniPersonalTabs<GeckoSession> =
    MiniPersonalTabs(GeckoTabSessionView(miniView), ::geckoTabSessionKind)
        .also { AndroidPasswordFilling.configure(miniView, personal = true) }

/** The host keeps this ordinary tab and its [fullView] for the lifetime of its session. */
fun geckoPersonalTab(id: String, fullView: GeckoView): MiniPersonalTab<GeckoSession> {
    val port = GeckoTabSessionView(fullView)
    return MiniPersonalTab(id, checkNotNull(port.session) { "A rendered tab must have a session" }, port)
}

fun geckoPersonalTab(id: String, page: BrowserPage): MiniPersonalTab<GeckoSession> =
    geckoPersonalTab(id, page.view as GeckoView)

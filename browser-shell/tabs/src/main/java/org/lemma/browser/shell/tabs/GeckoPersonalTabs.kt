// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import android.view.accessibility.AccessibilityEvent
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.shell.autofill.AndroidPasswordFilling
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

class GeckoTabSessionView(val view: GeckoView) : TabSessionView<GeckoSession> {
    override val session: GeckoSession? get() = view.session

    override fun releaseSession(): GeckoSession? = view.releaseSession()?.also { notifyDocumentChanged() }

    override fun setSession(session: GeckoSession) {
        val previous = view.session
        view.setSession(session)
        if (view.session !== previous) notifyDocumentChanged()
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

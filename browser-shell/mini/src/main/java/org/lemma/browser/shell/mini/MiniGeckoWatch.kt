// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.graphics.Rect
import org.lemma.browser.agent.watch.WatchAudit
import org.lemma.browser.agent.watch.WatchGeckoView
import org.lemma.browser.agent.watch.WatchPolicy
import org.lemma.browser.agent.watch.WatchSession
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** Bind the existing Watch guards to the selected Personal tab in the mini window on the UI thread. */
fun MiniBrowserController<GeckoSession>.attachGeckoWatch(
    view: WatchGeckoView,
    extension: WebExtension,
    audit: WatchAudit,
    policy: WatchPolicy,
    ownerWatching: () -> Boolean = { true },
): WatchSession {
    check(view.session != null && view.session === selectedTab?.session) { "Mount the selected mini tab first" }
    val visibleBounds = Rect()
    return attachWatch { mayWatch ->
        GeckoWatchBinding(WatchSession(view, extension, {
            mayWatch() && view.isLaidOut && view.measuredWidth > 0 && view.measuredHeight > 0 &&
                view.getGlobalVisibleRect(visibleBounds) && !visibleBounds.isEmpty && ownerWatching()
        }, audit, policy))
    }.session
}

private class GeckoWatchBinding(val session: WatchSession) : MiniWatchBinding {
    override fun resumeFromOwner(): Boolean = session.resumeFromOwner()

    override fun pause() = session.pause()

    override fun close() = session.close()
}

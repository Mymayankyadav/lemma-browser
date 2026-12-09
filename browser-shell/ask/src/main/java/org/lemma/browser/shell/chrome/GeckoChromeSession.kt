// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError

/** Observe one Gecko session without taking over its navigation, prompts, or popup policy. */
internal class GeckoChromeSession(
    private val session: GeckoSession,
    private val state: NavigationState,
    changed: () -> Unit,
    progressChanged: (Int) -> Unit,
    security: (GeckoSession.ProgressDelegate.SecurityInformation) -> Unit,
    scroll: (Int) -> Unit,
    overscroll: () -> Unit,
    loadError: (String?, WebRequestError) -> Unit,
) : AutoCloseable {
    private val priorNavigation = session.navigationDelegate
    private val priorProgress = session.progressDelegate
    private val priorHistory = session.historyDelegate
    private val priorScroll = session.scrollDelegate
    private val edge = session.overscrollEdgeEffect
    private val priorEdge = edge.invalidationCallback

    // Kotlin's interface delegation skips GeckoView's Java default methods.
    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            priorNavigation?.onLocationChange(session, url, permissions, hasUserGesture)
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? = priorNavigation?.onLoadRequest(session, request)

        override fun onSubframeLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? = priorNavigation?.onSubframeLoadRequest(session, request)

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? =
            priorNavigation?.onNewSession(session, uri)

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            priorNavigation?.onCanGoBack(session, canGoBack)
            state.canGoBack = canGoBack
            changed()
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            priorNavigation?.onCanGoForward(session, canGoForward)
            state.canGoForward = canGoForward
            changed()
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
            return priorNavigation?.onLoadError(session, uri, error) ?: run {
                loadError(uri, error)
                // Keep the failed entry in Gecko's history. The visible error UI is a native view.
                GeckoResult.fromValue(ERROR_DOCUMENT)
            }
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            priorProgress?.onPageStart(session, url)
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            priorProgress?.onPageStop(session, success)
        }

        override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
            priorProgress?.onSessionStateChange(session, sessionState)
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            priorProgress?.onProgressChange(session, progress)
            progressChanged(progress)
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
        ) {
            priorProgress?.onSecurityChange(session, securityInfo)
            security(securityInfo)
        }
    }

    private val historyDelegate = object : GeckoSession.HistoryDelegate {
        override fun onVisited(
            session: GeckoSession,
            url: String,
            lastVisitedURL: String?,
            flags: Int,
        ): GeckoResult<Boolean>? = priorHistory?.onVisited(session, url, lastVisitedURL, flags)

        override fun getVisited(session: GeckoSession, urls: Array<out String>): GeckoResult<BooleanArray>? =
            priorHistory?.getVisited(session, urls)

        override fun onHistoryStateChange(session: GeckoSession, historyList: GeckoSession.HistoryDelegate.HistoryList) {
            priorHistory?.onHistoryStateChange(session, historyList)
            state.currentIndex = historyList.currentIndex
            state.entries = historyList.mapIndexed { index, entry ->
                NavigationState.Entry(index, entry.uri, entry.title)
            }
            changed()
        }
    }

    private val scrollDelegate = object : GeckoSession.ScrollDelegate {
        override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
            priorScroll?.onScrollChanged(session, scrollX, scrollY)
            scroll(scrollY)
        }
    }

    private val edgeCallback = Runnable {
        priorEdge?.run()
        overscroll()
    }

    init {
        session.navigationDelegate = navigationDelegate
        session.progressDelegate = progressDelegate
        session.historyDelegate = historyDelegate
        session.scrollDelegate = scrollDelegate
        edge.invalidationCallback = edgeCallback
    }

    fun back() = session.goBack()
    fun forward() = session.goForward()
    fun jump(index: Int) = session.gotoHistoryIndex(index)
    fun stop() = session.stop()

    override fun close() {
        if (session.navigationDelegate === navigationDelegate) session.navigationDelegate = priorNavigation
        if (session.progressDelegate === progressDelegate) session.progressDelegate = priorProgress
        if (session.historyDelegate === historyDelegate) session.historyDelegate = priorHistory
        if (session.scrollDelegate === scrollDelegate) session.scrollDelegate = priorScroll
        if (edge.invalidationCallback === edgeCallback) edge.invalidationCallback = priorEdge
    }

    companion object {
        const val ERROR_DOCUMENT = "data:text/html,%3C!doctype%20html%3E"
    }
}

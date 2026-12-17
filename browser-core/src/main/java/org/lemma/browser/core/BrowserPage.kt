/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse

/** One rendered session. Create and close the page on the UI thread. */
class BrowserPage private constructor(
    private val context: Context,
    private val profile: BrowserProfile,
    private val events: Events,
    initialLocation: String?,
    transferred: GeckoSession? = null,
    private val adoptedState: PersonalState? = null,
) : AutoCloseable {
    /** Only ordinary chrome metadata. A parked window can still navigate while the host resumes. */
    internal class PersonalState : GeckoSession.NavigationDelegate, GeckoSession.ContentDelegate, GeckoSession.ProgressDelegate {
        private var address = "about:blank"
        private var title = ""
        private var back = false
        private var forward = false

        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) { address = url ?: "about:blank" }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { back = canGoBack }
        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { forward = canGoForward }
        override fun onTitleChange(session: GeckoSession, title: String?) { this.title = title.orEmpty() }
        override fun onPageStart(session: GeckoSession, url: String) { title = "" }
        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            // No download owner while the ordinary view is parked.
            runCatching { response.body?.close() }
        }

        fun replay(session: GeckoSession, events: Events, bound: () -> Boolean): Boolean {
            if (!bound()) return false
            events.onLocation(address)
            if (!bound()) return false
            events.onTitle(title)
            if (!bound()) return false
            val navigation = session.navigationDelegate ?: return false
            navigation.onCanGoBack(session, back)
            if (!bound() || session.navigationDelegate !== navigation) return false
            navigation.onCanGoForward(session, forward)
            return bound() && session.navigationDelegate === navigation
        }

        fun observeWhileReleased(session: GeckoSession) {
            session.navigationDelegate = this
            session.contentDelegate = this
            session.progressDelegate = this
        }
    }

    interface Events {
        val promptDelegate: GeckoSession.PromptDelegate? get() = null
        val permissionDelegate: GeckoSession.PermissionDelegate? get() = null
        val mediaSessionDelegate: MediaSession.Delegate? get() = null

        fun onTitle(title: String)
        fun onLocation(location: String) {}
        fun onPageStart(location: String) {}
        fun onPageStop(success: Boolean) {}
        fun onFullScreen(fullScreen: Boolean) {}
        fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? = null

        /** Return true to take responsibility for closing the response body. */
        fun onExternalResponse(response: WebResponse): Boolean = false

        /** Call create once to host and return a new window in the opener's profile. */
        fun onPopup(location: String, create: (Events) -> BrowserPage): BrowserPage? = null
        fun onCloseRequest() {}
    }

    data class FindMatch(val found: Boolean, val current: Int, val total: Int)

    /** The old View constructor remains available only inside the Strict foreground host. */
    @Deprecated("Use StrictPrivateEntry.openPrivate to launch; use ProfileManager.openPrivate in the Strict host.")
    constructor(context: Context, uri: String, onTitle: (String) -> Unit) :
        this(context, BrowserProfile.Private, uri, onTitle)

    internal constructor(context: Context, profile: BrowserProfile, uri: String, onTitle: (String) -> Unit) :
        this(context, profile, uri, object : Events {
            override fun onTitle(title: String) = onTitle(title)
        })

    internal constructor(context: Context, profile: BrowserProfile, uri: String, events: Events) :
        this(context, profile, events, uri)

    private val session = transferred ?: BrowserRuntime.newSession(context, profile)
    private val geckoView = GeckoView(context).apply {
        val personal = profile === BrowserProfile.Personal
        importantForAutofill = if (personal) View.IMPORTANT_FOR_AUTOFILL_YES
            else View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setAutofillEnabled(personal)
    }
    val view: View get() = geckoView
    private var closed = false
    private var popupHandoffs = 0
    val desktopSite: Boolean
        get() = session.settings.userAgentMode == GeckoSessionSettings.USER_AGENT_MODE_DESKTOP

    init {
        try {
            events.promptDelegate?.let(session::setPromptDelegate)
            events.permissionDelegate?.let(session::setPermissionDelegate)
            events.mediaSessionDelegate?.let(session::setMediaSessionDelegate)
            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    if (closed) return
                    adoptedState?.onTitleChange(session, title)
                    title?.let(events::onTitle)
                }

                override fun onCloseRequest(session: GeckoSession) {
                    if (!closed) events.onCloseRequest()
                }

                override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                    if (!closed) events.onFullScreen(fullScreen)
                }

                override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                    if (closed || !events.onExternalResponse(response)) runCatching { response.body?.close() }
                }
            }
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    if (!closed) events.onPageStart(url)
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    if (!closed) events.onPageStop(success)
                }
            }
            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLoadRequest(
                    session: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest,
                ): GeckoResult<AllowOrDeny>? = if (closed) GeckoResult.fromValue(AllowOrDeny.DENY)
                    else events.onLoadRequest(request)

                override fun onLocationChange(
                    session: GeckoSession,
                    url: String?,
                    permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
                    hasUserGesture: Boolean,
                ) {
                    if (closed) return
                    adoptedState?.onLocationChange(session, url, permissions, hasUserGesture)
                    url?.let(events::onLocation)
                }

                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    adoptedState?.onCanGoBack(session, canGoBack)
                }

                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    adoptedState?.onCanGoForward(session, canGoForward)
                }

                override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    if (closed) return null
                    val popup = events.onPopup(uri) { observer ->
                        BrowserPage(context, profile, observer, null).apply {
                            useDesktopSite(this@BrowserPage.desktopSite)
                        }
                    }
                    return popup?.let(::handOffPopup)
                }
            }
            if (initialLocation != null) session.open(BrowserRuntime.engine(context, profile))
            geckoView.setSession(session)
            if (initialLocation != null) session.loadUri(initialLocation)
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override fun close() {
        BrowserRuntime.requireUiThread()
        if (closed) return
        closed = true
        try {
            geckoView.releaseSession()
        } finally {
            closeSessionIfUnused()
        }
    }

    private fun handOffPopup(popup: BrowserPage): GeckoResult<GeckoSession> {
        val response = GeckoResult<GeckoSession>(ui)
        ui.post {
            if (closed || popup.closed || !session.isOpen) {
                response.complete(null)
                return@post
            }
            popupHandoffs++
            popup.popupHandoffs++
            // The result queues Gecko's open callback. Keep both sessions alive through that callback.
            response.complete(popup.session)
            ui.post {
                popup.finishHandoff()
                finishHandoff()
            }
        }
        return response
    }

    private fun finishHandoff() {
        popupHandoffs--
        closeSessionIfUnused()
    }

    private fun closeSessionIfUnused() {
        if (!closed || popupHandoffs != 0) return
        if (session.isOpen) {
            val personalRuntime = if (profile === BrowserProfile.Personal) BrowserRuntime.engine(context, profile) else null
            session.close()
            if (personalRuntime != null) RetiredPageMapPorts.drainInstalled(personalRuntime, session)
        }
        releaseDelegates()
    }

    /**
     * Gecko keeps a session it has opened reachable from native code after close(), through its
     * accessibility provider. Drop every callback so a closed page cannot pin its owner, its
     * activity or its views for the rest of the process.
     */
    private fun releaseDelegates() = with(session) {
        contentDelegate = null
        progressDelegate = null
        navigationDelegate = null
        promptDelegate = null
        permissionDelegate = null
        mediaSessionDelegate = null
        mediaDelegate = null
        contentBlockingDelegate = null
        historyDelegate = null
        scrollDelegate = null
        selectionActionDelegate = null
        autofillDelegate = null
        printDelegate = null
        translationsSessionDelegate = null
        textInput.setDelegate(null)
    }

    internal fun confirmPrivateFixtureBlock(context: Context, origin: String, onResult: (Boolean) -> Unit) =
        BrowserRuntime.confirmPrivateFixtureBlock(context, session, origin, onResult)

    fun navigate(uri: String) {
        BrowserRuntime.requireUiThread()
        if (!closed) session.loadUri(uri)
    }

    fun reload() {
        BrowserRuntime.requireUiThread()
        if (!closed) session.reload()
    }

    fun exitFullScreen() {
        BrowserRuntime.requireUiThread()
        if (!closed) session.exitFullScreen()
    }

    fun setDesktopSite(enabled: Boolean) {
        BrowserRuntime.requireUiThread()
        if (closed || desktopSite == enabled) return
        useDesktopSite(enabled)
        reload()
    }

    private fun useDesktopSite(desktopSite: Boolean) {
        session.settings.userAgentMode = if (desktopSite) {
            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        session.settings.viewportMode = if (desktopSite) {
            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
    }

    fun find(text: String?, backwards: Boolean, onResult: (FindMatch?) -> Unit) {
        BrowserRuntime.requireUiThread()
        if (closed) return
        session.finder.setDisplayFlags(GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL)
        val flags = if (backwards) GeckoSession.FINDER_FIND_BACKWARDS else GeckoSession.FINDER_FIND_FORWARD
        session.finder.find(text, flags).accept(
            { match -> onResult(match?.let { FindMatch(it.found, it.current, it.total) }) },
            { onResult(null) },
        )
    }

    fun clearFind() {
        BrowserRuntime.requireUiThread()
        if (!closed) session.finder.clear()
    }

    internal fun loadFixture(uri: String) = navigate(uri)

    /**
     * Call on the UI thread after binding the adopted page to the ordinary tab and its chrome.
     * Replay the latest live metadata through that binding, without issuing a navigation.
     */
    fun syncCurrentState(): Boolean {
        BrowserRuntime.requireUiThread()
        val state = adoptedState ?: return false
        fun bound() = !closed && session.isOpen && geckoView.session === session
        return state.replay(session, events, ::bound)
    }

    companion object {
        private val ui = Handler(Looper.getMainLooper())

        internal fun adoptPersonal(context: Context, session: GeckoSession, events: Events): BrowserPage? {
            val state = BrowserRuntime.takePersonalDriveSession(context, session) ?: return null
            // No initial address: the existing window, document and history are already live.
            return try {
                val ordinary = object : Events by events {
                    override fun onPageStart(location: String) {
                        state.onPageStart(session, location)
                        events.onPageStart(location)
                    }
                }
                BrowserPage(context, BrowserProfile.Personal, ordinary, initialLocation = null,
                    transferred = session, adoptedState = state)
            } catch (failure: RuntimeException) {
                if (session.isOpen) session.close()
                throw failure
            }
        }
    }
}

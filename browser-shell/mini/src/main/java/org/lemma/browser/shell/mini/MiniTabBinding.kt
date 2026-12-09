// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import org.json.JSONObject
import org.lemma.browser.core.ManualTabIcons
import org.lemma.browser.shell.TabInlineVideo
import org.lemma.browser.shell.TabMediaDelegate
import org.lemma.browser.shell.features.AppLinks
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.BrowserMedia
import org.lemma.browser.shell.features.BrowserPermissions
import org.lemma.browser.shell.features.BrowserPrompts
import org.lemma.browser.shell.features.MediaPlaybackService
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.browserOrigin
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.startIconReader
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse

/** Keeps mini presentation metadata and installs interactive delegates only on its mini surface. */
internal class MiniTabBinding(
    activity: Activity,
    val session: GeckoSession,
    initial: MiniTabPresentation,
    initialPlayback: MiniTabPlayback,
    private val faviconLoader: MiniFaviconLoader,
    private val hasMiniSurface: () -> Boolean,
    private val canInteract: () -> Boolean,
    onDownloaded: (MiniDownloads.SavedDownload) -> Unit,
    private val onChanged: () -> Unit,
) : AutoCloseable {
    private val originalMedia = session.mediaSessionDelegate
    private val fullMedia = originalMedia as? TabMediaDelegate
    private val sharedMedia = originalMedia ?:
        TabMediaDelegate(BrowserMedia(activity.applicationContext), MediaPlaybackService::clear)
    private var inlineVideo: TabInlineVideo? = fullMedia?.inlineVideo
    private var closed = false

    var page = initial.copy(address = checkedAddress(initial.address))
        private set
    private var media: MediaSession? = initialPlayback.media ?: fullMedia?.mediaSession
    private var enginePlayback = if (initialPlayback != MiniTabPlayback()) initialPlayback.state
        else MiniPlaybackState(playing = fullMedia?.playing == true, video = true.takeIf { fullMedia?.fullscreenVideo == true })
    val playbackState: MiniPlaybackState
        get() = if (inlineVideo?.playing == true) MiniPlaybackState(playing = true, video = true) else enginePlayback
    val canControlPlayback: Boolean
        get() = media != null || inlineVideo?.canControl == true

    private val owner = OwnerInteraction(secureDialogs = false) {
        canInteract() && activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed
    }
    val downloads = MiniDownloads(activity, owner, onDownloaded)
    private val links = AppLinks(activity, owner)
    private val prompts = BrowserPrompts(activity, owner)
    private val permissions = BrowserPermissions(activity, owner)
    private var surface: SurfaceDelegates? = null
    private var hasHostFavicon = initial.favicon != null
    private var requestedFavicon: Pair<String, String?>? = null
    private var iconRequest: AutoCloseable? = null
    private val suspendMedia = session.settings.suspendMediaWhenInactive

    private inner class SurfaceDelegates {
        private val originalContent = session.contentDelegate
        private val originalNavigation = session.navigationDelegate
        private val originalProgress = session.progressDelegate
        private val originalPrompt = session.promptDelegate
        private val originalPermission = session.permissionDelegate

        private val content = object : GeckoSession.ContentDelegate by
            (originalContent ?: object : GeckoSession.ContentDelegate {}) {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                originalContent?.onTitleChange(session, title)
                publishPage(page.copy(title = title.orEmpty()))
            }

            override fun onWebAppManifest(session: GeckoSession, manifest: JSONObject) {
                originalContent?.onWebAppManifest(session, manifest)
                faviconLoader.manifestIcon(page.address, manifest)?.let(::requestFavicon)
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                when {
                    hasMiniSurface() -> downloads.offer(response)
                    originalContent != null -> originalContent.onExternalResponse(session, response)
                    else -> BrowserDownloads.discard(response.body)
                }
            }

            override fun onFocusRequest(session: GeckoSession) {
                if (!hasMiniSurface() || canInteract()) originalContent?.onFocusRequest(session)
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                // In the mini surface the video enters fullscreen within its viewport.
                if (!hasMiniSurface()) originalContent?.onFullScreen(session, fullScreen)
            }
        }

        private val navigation = object : GeckoSession.NavigationDelegate by
            (originalNavigation ?: object : GeckoSession.NavigationDelegate {}) {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                originalNavigation?.onLocationChange(session, url, permissions, hasUserGesture)
                val address = checkedAddress(url.orEmpty())
                if (address != page.address) {
                    owner.cancel()
                    val sameOrigin = browserOrigin(address) == browserOrigin(page.address)
                    if (!sameOrigin) {
                        hasHostFavicon = false
                        cancelFavicon()
                    }
                    publishPage(page.copy(address = address, favicon = page.favicon.takeIf { sameOrigin }))
                    requestFavicon()
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                originalNavigation?.onCanGoBack(session, canGoBack)
                publishPage(page.copy(canGoBack = canGoBack))
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                if (!hasMiniSurface()) return originalNavigation?.onLoadRequest(session, request)
                if (!canInteract() && request.hasUserGesture) return GeckoResult.fromValue(AllowOrDeny.DENY)
                return originalNavigation?.onLoadRequest(session, request) ?: links.decide(request)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? =
                if (!hasMiniSurface() || canInteract()) originalNavigation?.onNewSession(session, uri) else null
        }

        private val progress = object : GeckoSession.ProgressDelegate by
            (originalProgress ?: object : GeckoSession.ProgressDelegate {}) {
            override fun onPageStart(session: GeckoSession, url: String) {
                originalProgress?.onPageStart(session, url)
                if (fullMedia?.inlineVideo !== inlineVideo) inlineVideo?.resetDocument()
                enginePlayback = enginePlayback.copy(video = null)
                publishPage(page.copy(loading = true, progress = 0))
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                originalProgress?.onProgressChange(session, progress)
                publishPage(page.copy(progress = progress.coerceIn(0, 100)))
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                originalProgress?.onPageStop(session, success)
                publishPage(page.copy(loading = false, progress = 100))
            }
        }

        fun install() {
            session.contentDelegate = content
            session.navigationDelegate = navigation
            session.progressDelegate = progress
            session.promptDelegate = prompts
            session.permissionDelegate = permissions
        }

        fun restore() {
            if (session.contentDelegate === content) session.contentDelegate = originalContent
            if (session.navigationDelegate === navigation) session.navigationDelegate = originalNavigation
            if (session.progressDelegate === progress) session.progressDelegate = originalProgress
            if (session.promptDelegate === prompts) session.promptDelegate = originalPrompt
            if (session.permissionDelegate === permissions) session.permissionDelegate = originalPermission
        }
    }

    private val playback = object : MediaSession.Delegate by sharedMedia {
        override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onActivated(session, mediaSession)
            trackMedia(mediaSession)
            onChanged()
        }

        override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onPlay(session, mediaSession)
            trackMedia(mediaSession)
            enginePlayback = enginePlayback.copy(playing = true)
            onChanged()
        }

        override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onPause(session, mediaSession)
            enginePlayback = enginePlayback.copy(playing = false)
            onChanged()
        }

        override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onStop(session, mediaSession)
            clearPlayback()
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onDeactivated(session, mediaSession)
            clearPlayback()
        }

        override fun onFullscreen(
            session: GeckoSession,
            mediaSession: MediaSession,
            enabled: Boolean,
            meta: MediaSession.ElementMetadata?,
        ) {
            sharedMedia.onFullscreen(session, mediaSession, enabled, meta)
            if (enabled && meta != null && (meta.videoTrackCount > 0 || meta.width > 0 && meta.height > 0)) {
                trackMedia(mediaSession)
                enginePlayback = enginePlayback.copy(video = true)
            } else if (!enabled) {
                enginePlayback = enginePlayback.copy(video = null)
            }
            onChanged()
        }
    }

    init {
        session.settings.suspendMediaWhenInactive = false
        session.mediaSessionDelegate = playback
        if (inlineVideo == null) {
            startIconReader({
                ManualTabIcons.install(activity, privateMode = false).accept({ extension ->
                    if (!closed && extension != null) {
                        fullMedia?.bindInlineVideo(session, extension)
                        inlineVideo = fullMedia?.inlineVideo ?: TabInlineVideo.bind(session, extension)
                    }
                }, {})
            }, {})
        }
    }

    fun syncSurface(latestPresentation: () -> MiniTabPresentation) {
        if (!hasMiniSurface()) {
            releaseSurface()
            return
        }
        if (surface != null) return
        surface = SurfaceDelegates().also(SurfaceDelegates::install)
        val latest = latestPresentation()
        if (latest != MiniTabPresentation()) {
            if (latest.address != page.address) enginePlayback = enginePlayback.copy(video = null)
            update(latest.copy(canGoBack = latest.canGoBack ?: page.canGoBack.takeIf { latest.address == page.address }))
        } else {
            requestFavicon()
        }
    }

    fun update(presentation: MiniTabPresentation) {
        val checked = presentation.copy(address = checkedAddress(presentation.address))
        val sameOrigin = browserOrigin(checked.address) == browserOrigin(page.address)
        if (!sameOrigin || checked.favicon != null) {
            hasHostFavicon = checked.favicon != null
            cancelFavicon()
        }
        publishPage(checked.copy(favicon = checked.favicon ?: page.favicon.takeIf { sameOrigin }))
        requestFavicon()
    }

    private fun publishPage(updated: MiniTabPresentation) {
        if (updated == page) return
        page = updated
        onChanged()
    }

    private fun requestFavicon(preferredIcon: String? = null) {
        if (surface == null || !hasMiniSurface() || hasHostFavicon) return
        val document = MiniFaviconPolicy.documentForHead(page.address)?.toASCIIString() ?: return
        val candidate = preferredIcon ?: requestedFavicon?.takeIf { it.first == document }?.second
        val request = document to candidate
        if (request == requestedFavicon) return
        cancelFavicon()
        requestedFavicon = request
        iconRequest = faviconLoader.load(page.address, candidate) { bitmap ->
            if (bitmap != null && request == requestedFavicon && hasMiniSurface() && !hasHostFavicon) {
                publishPage(page.copy(favicon = bitmap))
            }
        }
    }

    private fun cancelFavicon() {
        requestedFavicon = null
        iconRequest?.close()
        iconRequest = null
    }

    fun updateInlinePlayback(mediaSession: MediaSession?, state: MiniPlaybackState) {
        media = mediaSession ?: media
        enginePlayback = state
        onChanged()
    }

    fun togglePlayback() {
        val video = inlineVideo
        if (video?.playing == true || media == null) video?.togglePlayback()
        else if (enginePlayback.playing) media?.pause() else media?.play()
    }

    fun cancelInteraction() = owner.cancel()

    override fun close() {
        closed = true
        releaseSurface()
        prompts.clearCaptures()
        // A previously delegate-less tab can keep using the B9 notification after transfer.
        if (session.mediaSessionDelegate === playback) session.mediaSessionDelegate = sharedMedia
        session.settings.suspendMediaWhenInactive = suspendMedia
    }

    private fun releaseSurface() {
        val active = surface ?: return
        surface = null
        cancelFavicon()
        try {
            owner.cancel()
        } finally {
            active.restore()
        }
    }

    private fun clearPlayback() {
        media = null
        enginePlayback = MiniPlaybackState()
        onChanged()
    }

    private fun trackMedia(mediaSession: MediaSession) {
        if (media != null && media !== mediaSession) enginePlayback = MiniPlaybackState()
        media = mediaSession
    }

    companion object {
        private fun checkedAddress(address: String): String = geckoWebAddress(address)?.toASCIIString().orEmpty()

        fun hostOf(address: String): String = geckoWebAddress(address)?.host.orEmpty()
    }
}

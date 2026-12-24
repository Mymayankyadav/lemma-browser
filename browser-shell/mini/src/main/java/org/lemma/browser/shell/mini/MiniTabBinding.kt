// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import org.json.JSONObject
import org.lemma.browser.core.ManualTabIcons
import org.lemma.browser.shell.R
import org.lemma.browser.shell.TabFaviconCache
import org.lemma.browser.shell.TabIconConnection
import org.lemma.browser.shell.TabInlineVideo
import org.lemma.browser.shell.TabMediaDelegate
import org.lemma.browser.shell.chrome.BrowserError
import org.lemma.browser.shell.chrome.BrowserFailure
import org.lemma.browser.shell.features.AppLinks
import org.lemma.browser.shell.features.BrowserDownloadRetry
import org.lemma.browser.shell.features.BrowserDownloads
import org.lemma.browser.shell.features.DownloadRecord
import org.lemma.browser.shell.features.BrowserMedia
import org.lemma.browser.shell.features.BrowserPermissions
import org.lemma.browser.shell.features.BrowserPrompts
import org.lemma.browser.shell.features.MediaPlaybackService
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.browserOrigin
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.menuDelegate
import org.lemma.browser.shell.siteinfo.GeckoSiteInformation
import org.lemma.browser.shell.startIconReader
import org.lemma.browser.shell.tabs.GeckoTabSessionView
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/** Keeps mini presentation metadata and installs interactive delegates only on its mini surface. */
internal class MiniTabBinding(
    private val activity: Activity,
    tab: MiniPersonalTab<GeckoSession>,
    initial: MiniTabPresentation,
    initialPlayback: MiniTabPlayback,
    private val faviconCache: TabFaviconCache,
    private val hasMiniSurface: () -> Boolean,
    private val canInteract: () -> Boolean,
    onDownloaded: (DownloadRecord) -> Unit,
    private val onChanged: () -> Unit,
) : AutoCloseable {
    val session = tab.session
    var documentToken = Any()
        private set
    private val originalMedia = session.mediaSessionDelegate
    // The full shell's menu delegate forwards playback events; the view retains their current state.
    private val fullMedia = (tab.fullView as? GeckoTabSessionView)?.view?.getTag(R.id.mini_full_tab_media)
        as? TabMediaDelegate ?: originalMedia as? TabMediaDelegate
    private val sharedMedia = originalMedia ?:
        TabMediaDelegate(BrowserMedia(activity.applicationContext), MediaPlaybackService::clear)
    private var inlineVideo: TabInlineVideo? = fullMedia?.inlineVideo
    private var closed = false

    var canGoForward = false
        private set
    var page = initial.copy(address = checkedAddress(initial.address))
        private set
    /** The last top-level load that failed, until the next web page starts (bug #78: the mini page stayed blank). */
    var failure: BrowserFailure? = null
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
    val downloads = MiniDownloads(activity, owner, canInteract, onDownloaded,
        (tab.fullView as? GeckoTabSessionView)?.view?.getTag(R.id.mini_full_tab_downloads) as? BrowserDownloads)
    private val links = AppLinks(activity, owner)
    private val prompts = BrowserPrompts(activity, owner)
    private val permissions = BrowserPermissions(activity, owner)
    private var surface: SurfaceDelegates? = null
    private var hasHostFavicon = initial.favicon != null
    private var requestedFavicon: Pair<String, String?>? = null
    private var manifestFavicon: String? = null
    private var iconReader: TabIconConnection.Reader? = null
    private val suspendMedia = session.settings.suspendMediaWhenInactive

    private inner class SurfaceDelegates {
        private val originalContent = session.contentDelegate
        private val originalNavigation = session.navigationDelegate
        private val originalProgress = session.progressDelegate
        private val originalPrompt = session.promptDelegate
        private val originalPermission = session.permissionDelegate
        var siteSurface: GeckoSiteInformation.MiniSurface? = null
            private set

        private val content = object : GeckoSession.ContentDelegate by
            (originalContent ?: object : GeckoSession.ContentDelegate {}) {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                originalContent?.onTitleChange(session, title)
                publishPage(page.copy(title = title.orEmpty()))
            }

            override fun onWebAppManifest(session: GeckoSession, manifest: JSONObject) {
                originalContent?.onWebAppManifest(session, manifest)
                manifestFavicon = manifestIcon(manifest)
                requestFavicon()
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                when {
                    hasMiniSurface() -> if (!BrowserDownloadRetry.receiveBlobReplay(session, response)) downloads.offer(response)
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
                    manifestFavicon = null
                    cancelFavicon()
                    val sameOrigin = browserOrigin(address) == browserOrigin(page.address)
                    if (!sameOrigin) {
                        hasHostFavicon = false
                    }
                    publishPage(page.copy(address = address, favicon = page.favicon.takeIf { sameOrigin }))
                    requestFavicon()
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                originalNavigation?.onCanGoBack(session, canGoBack)
                publishPage(page.copy(canGoBack = canGoBack))
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                originalNavigation?.onCanGoForward(session, canGoForward)
                if (this@MiniTabBinding.canGoForward != canGoForward) {
                    this@MiniTabBinding.canGoForward = canGoForward
                    onChanged()
                }
            }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
                // The full shell draws its error page as a native view in its own window, so the mini window keeps it.
                val result = originalNavigation?.onLoadError(session, uri, error)
                val address = checkedAddress(uri.orEmpty())
                if (address.isNotEmpty() && address != page.address) {
                    publishPage(page.copy(address = address, favicon = null))
                }
                setFailure(miniLoadFailure(uri, error))
                return result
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
                // Invalidate a prior choice even when this is a reload of the same address.
                documentToken = Any()
                originalProgress?.onPageStart(session, url)
                setFailure(miniFailureAfterPageStart(failure, url))
                inlineVideo?.resetDocument()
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
            val policy = GeckoSiteInformation.forSession(session)
            if (policy == null) {
                session.promptDelegate = prompts
                session.permissionDelegate = permissions
            } else {
                siteSurface = policy.attachMini(activity, canInteract, permissions, prompts)
            }
        }

        fun restore() {
            siteSurface?.close()
            if (session.contentDelegate === content) session.contentDelegate = originalContent
            if (session.navigationDelegate === navigation) session.navigationDelegate = originalNavigation
            if (session.progressDelegate === progress) session.progressDelegate = originalProgress
            if (session.promptDelegate === prompts) session.promptDelegate = originalPrompt
            if (session.permissionDelegate === permissions) session.permissionDelegate = originalPermission
        }
    }

    private val playback = menuDelegate(MediaSession.Delegate::class.java, sharedMedia, object : MediaSession.Delegate {
        override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
            sharedMedia.onMetadata(session, mediaSession, meta)
        }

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
    })

    init {
        session.settings.suspendMediaWhenInactive = false
        session.mediaSessionDelegate = playback
        startIconReader({
            ManualTabIcons.install(activity, privateMode = false).accept({ extension ->
                if (!closed && extension != null) {
                    fullMedia?.bindInlineVideo(session, extension)
                    inlineVideo = fullMedia?.inlineVideo ?: TabInlineVideo.bind(session, extension)
                    iconReader = TabIconConnection.bind(session, extension).observe(
                        faviconCache,
                        allowed = { shouldReadFavicon() },
                        canRead = { document -> checkedAddress(document).substringBefore('#') == iconDocument() },
                        ready = { bitmap -> publishPage(page.copy(favicon = bitmap)) },
                    )
                    requestFavicon()
                }
            }, {})
        }, {})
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
        if (checked.address != page.address) manifestFavicon = null
        if (!sameOrigin || checked.favicon != null) {
            hasHostFavicon = checked.favicon != null
            cancelFavicon()
        }
        publishPage(checked.copy(favicon = checked.favicon ?: page.favicon.takeIf { sameOrigin }))
        requestFavicon()
    }

    /** Loads the failed address again, or reloads the page when nothing failed. */
    fun retry() {
        val address = failure?.address
        setFailure(null)
        if (address.isNullOrBlank()) session.reload() else session.loadUri(address)
    }

    private fun setFailure(next: BrowserFailure?) {
        if (next == failure) return
        failure = next
        onChanged()
    }

    private fun publishPage(updated: MiniTabPresentation) {
        if (updated == page) return
        if (updated.address != page.address || updated.loading && !page.loading) documentToken = Any()
        page = updated
        onChanged()
    }

    private fun shouldReadFavicon() = surface != null && hasMiniSurface() && !hasHostFavicon && iconDocument().isNotEmpty()

    private fun iconDocument() = page.address.substringBefore('#')

    private fun requestFavicon() {
        val reader = iconReader ?: return
        if (!shouldReadFavicon()) return
        val document = iconDocument()
        val request = document to manifestFavicon
        if (request == requestedFavicon) return
        requestedFavicon = request
        if (manifestFavicon == null) {
            faviconCache.get(document)?.let { bitmap ->
                publishPage(page.copy(favicon = bitmap))
                return
            }
        }
        reader.read(manifestFavicon, document)
    }

    private fun manifestIcon(manifest: JSONObject): String? {
        val icons = manifest.optJSONArray("icons") ?: return null
        for (index in 0 until minOf(icons.length(), 16)) {
            val icon = icons.optJSONObject(index) ?: continue
            val source = geckoWebAddress(icon.optString("src")) ?: continue
            val address = source.toASCIIString()
            if (address.length <= 2048 && browserOrigin(address) == browserOrigin(page.address)) return address
        }
        return null
    }

    private fun cancelFavicon() {
        requestedFavicon = null
        iconReader?.suspend()
    }

    fun updateInlinePlayback(mediaSession: MediaSession?, state: MiniPlaybackState) {
        media = mediaSession ?: media
        enginePlayback = state
        onChanged()
    }

    fun setPlaying(playing: Boolean) {
        val video = inlineVideo
        if (video?.canControl == true && (video.playing || !enginePlayback.playing || media == null)) video.setPlaying(playing)
        else if (playing) media?.play() else media?.pause()
    }

    fun cancelInteraction() {
        owner.cancel()
        surface?.siteSurface?.cancelInteraction()
    }

    override fun close() {
        closed = true
        releaseSurface()
        iconReader?.close()
        iconReader = null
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

/** Bug #78: the failure the mini window shows after Gecko reports a top-level load error. */
internal fun miniLoadFailure(uri: String?, error: WebRequestError): BrowserFailure =
    BrowserFailure(BrowserError.fromGecko(error, offline = false), uri, error.code,
        certificate = if (error.category == WebRequestError.ERROR_CATEGORY_SECURITY) {
            org.lemma.browser.shell.chrome.CertificateFacts.from(error.certificate)
        } else null)

/** A retry or a new web address clears the failure; the full shell's blank error document keeps it. */
internal fun miniFailureAfterPageStart(current: BrowserFailure?, url: String): BrowserFailure? =
    if (geckoWebAddress(url) != null) null else current

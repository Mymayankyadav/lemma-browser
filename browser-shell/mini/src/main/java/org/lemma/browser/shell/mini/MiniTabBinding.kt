// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import org.lemma.browser.shell.features.AppLinks
import org.lemma.browser.shell.features.BrowserMedia
import org.lemma.browser.shell.features.BrowserPermissions
import org.lemma.browser.shell.features.BrowserPrompts
import org.lemma.browser.shell.features.OwnerInteraction
import org.lemma.browser.shell.features.geckoWebAddress
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebResponse

/** Retains the full tab's history/navigation callbacks while it is a member of the mini window. */
internal class MiniTabBinding(
    activity: Activity,
    val session: GeckoSession,
    initial: MiniTabPresentation,
    initialPlayback: MiniTabPlayback,
    private val hasMiniSurface: () -> Boolean,
    private val canInteract: () -> Boolean,
    onDownloaded: (MiniDownloads.SavedDownload) -> Unit,
    private val onChanged: () -> Unit,
) : AutoCloseable {
    var page = initial.copy(address = checkedAddress(initial.address))
        private set
    var media: MediaSession? = initialPlayback.media
        private set
    var playbackState = initialPlayback.state
        private set

    private val owner = OwnerInteraction(secureDialogs = false) {
        canInteract() && activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed
    }
    val downloads = MiniDownloads(activity, owner, onDownloaded)
    private val links = AppLinks(activity, owner)
    private val prompts = BrowserPrompts(activity, owner)
    private val permissions = BrowserPermissions(activity, owner)
    private val originalContent = session.contentDelegate
    private val originalNavigation = session.navigationDelegate
    private val originalProgress = session.progressDelegate
    private val originalPrompt = session.promptDelegate
    private val originalPermission = session.permissionDelegate
    private val originalMedia = session.mediaSessionDelegate
    private val sharedMedia = originalMedia ?: BrowserMedia(activity.applicationContext)
    private val suspendMedia = session.settings.suspendMediaWhenInactive

    private val content = object : GeckoSession.ContentDelegate by
        (originalContent ?: object : GeckoSession.ContentDelegate {}) {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            originalContent?.onTitleChange(session, title)
            update(page.copy(title = title.orEmpty()))
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            downloads.offer(response)
        }

        override fun onFocusRequest(session: GeckoSession) {
            if (canInteract()) originalContent?.onFocusRequest(session)
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            // The video can go fullscreen within the mini viewport without hiding host chrome.
            if (fullScreen && !hasMiniSurface()) session.exitFullScreen()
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
                val sameHost = hostOf(address) == hostOf(page.address)
                update(page.copy(address = address, favicon = page.favicon.takeIf { sameHost }))
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            originalNavigation?.onCanGoBack(session, canGoBack)
            update(page.copy(canGoBack = canGoBack))
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            if (!canInteract() && request.hasUserGesture) {
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            return originalNavigation?.onLoadRequest(session, request)
                ?: if (hasMiniSurface()) links.decide(request) else null
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? =
            if (canInteract()) originalNavigation?.onNewSession(session, uri) else null
    }

    private val progress = object : GeckoSession.ProgressDelegate by
        (originalProgress ?: object : GeckoSession.ProgressDelegate {}) {
        override fun onPageStart(session: GeckoSession, url: String) {
            originalProgress?.onPageStart(session, url)
            update(page.copy(loading = true, progress = 0))
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            originalProgress?.onProgressChange(session, progress)
            update(page.copy(progress = progress.coerceIn(0, 100)))
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            originalProgress?.onPageStop(session, success)
            update(page.copy(loading = false, progress = 100))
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
            playbackState = playbackState.copy(playing = true)
            onChanged()
        }

        override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
            sharedMedia.onPause(session, mediaSession)
            playbackState = playbackState.copy(playing = false)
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
                playbackState = playbackState.copy(video = true)
                onChanged()
            }
        }
    }

    init {
        session.settings.suspendMediaWhenInactive = false
        session.contentDelegate = content
        session.navigationDelegate = navigation
        session.progressDelegate = progress
        session.promptDelegate = prompts
        session.permissionDelegate = permissions
        session.mediaSessionDelegate = playback
    }

    fun update(presentation: MiniTabPresentation) {
        val checked = presentation.copy(address = checkedAddress(presentation.address))
        if (checked != page) {
            page = checked
            onChanged()
        }
    }

    fun updateInlinePlayback(mediaSession: MediaSession?, state: MiniPlaybackState) {
        media = mediaSession ?: media
        playbackState = state
        onChanged()
    }

    fun cancelInteraction() = owner.cancel()

    override fun close() {
        owner.cancel()
        prompts.clearCaptures()
        if (session.contentDelegate === content) session.contentDelegate = originalContent
        if (session.navigationDelegate === navigation) session.navigationDelegate = originalNavigation
        if (session.progressDelegate === progress) session.progressDelegate = originalProgress
        if (session.promptDelegate === prompts) session.promptDelegate = originalPrompt
        if (session.permissionDelegate === permissions) session.permissionDelegate = originalPermission
        // A previously delegate-less tab can keep using the B9 notification after transfer.
        if (session.mediaSessionDelegate === playback) session.mediaSessionDelegate = sharedMedia
        session.settings.suspendMediaWhenInactive = suspendMedia
    }

    private fun clearPlayback() {
        media = null
        playbackState = MiniPlaybackState()
        onChanged()
    }

    private fun trackMedia(mediaSession: MediaSession) {
        if (media != null && media !== mediaSession) playbackState = MiniPlaybackState()
        media = mediaSession
    }

    companion object {
        private fun checkedAddress(address: String): String = geckoWebAddress(address)?.toASCIIString().orEmpty()

        fun hostOf(address: String): String = geckoWebAddress(address)?.host.orEmpty()
    }
}

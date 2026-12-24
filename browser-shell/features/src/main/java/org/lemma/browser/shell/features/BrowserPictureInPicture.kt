// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import org.lemma.browser.shell.R
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import java.util.IdentityHashMap
import java.util.UUID

/** Binds system PiP actions to the personal tab that provided the visible Gecko view. */
internal class BrowserPictureInPicture(
    private val activity: Activity,
    private val page: GeckoView?,
    private val wasFullscreen: Boolean,
    private val onReturn: () -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val v12 = BrowserChromePreferences(activity).v12Look
    private val line = BrowserChromePreferences(activity).lineLook
    private val session = page?.session
    private val playback: PipPlayback<MediaSession>?
        get() {
            val tab = session ?: return null
            if (page?.isAttachedToWindow != true || page.session !== tab || !tab.isOpen) return null
            return playbacks[tab]
        }
    private val entry = UUID.randomUUID().toString()
    private var revision = 0
    private var mediaAction: MediaControl? = null
    private var watching = false
    private val backAction = RemoteAction(
        Icon.createWithResource(activity, when {
            line -> Signs.drawable.line_icon_expand
            v12 -> V12Icon.EXTERNAL.resource
            else -> android.R.drawable.ic_menu_revert
        }),
        activity.getText(R.string.browser_pip_back_to_tab),
        activity.getText(R.string.browser_pip_back_to_tab),
        PendingIntent.getActivity(
            activity, ++lastBackRequest, Intent().setComponent(activity.componentName).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ), PendingIntent.FLAG_IMMUTABLE,
        ),
    )
    private fun refreshActions() {
        if (watching && !activity.isDestroyed && !activity.isFinishing) {
            try {
                activity.setPictureInPictureParams(parameters())
            } catch (_: IllegalStateException) {
                // The platform may already be removing this PiP window.
            }
        }
    }

    fun enter(): Boolean {
        var entered = false
        try {
            entered = activity.enterPictureInPictureMode(parameters())
            if (entered) {
                watching = true
                active[entry] = this
                activity.application.registerActivityLifecycleCallbacks(this)
            }
            return entered
        } finally {
            if (!entered) release()
        }
    }

    private fun parameters(): PictureInPictureParams {
        val target = playback
        if (mediaAction?.target?.matches(target) != true) {
            mediaAction?.action?.actionIntent?.cancel()
            mediaAction = target?.let(::newMediaAction)
        }
        val actions = listOfNotNull(mediaAction?.action, backAction)
        return PictureInPictureParams.Builder().setActions(actions).build()
    }

    private data class MediaControl(
        val target: PipPlayback<MediaSession>,
        val address: Uri,
        val action: RemoteAction,
    )

    private fun newMediaAction(target: PipPlayback<MediaSession>): MediaControl {
        val address = Uri.Builder().scheme("lemma-pip").authority(entry).appendPath((++revision).toString()).build()
        val command = Intent(activity, MediaPlaybackService::class.java).setAction(PLAYBACK_ACTION).setData(address)
        val intent = PendingIntent.getService(activity, 0, command, PendingIntent.FLAG_IMMUTABLE)
        val pause = target.action == PipPlayback.Action.PAUSE
        val icon = if (line) {
            if (pause) Signs.drawable.line_icon_pause else Signs.drawable.line_icon_play
        } else if (v12) {
            if (pause) V12Icon.PAUSE.resource else V12Icon.PLAY.resource
        } else if (pause) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val label = activity.getText(if (pause) R.string.browser_pause else R.string.browser_play)
        return MediaControl(target, address, RemoteAction(Icon.createWithResource(activity, icon), label, label, intent))
    }

    private fun playOrPause(command: Uri) {
        val issued = mediaAction ?: return
        if (!activity.isInPictureInPictureMode || issued.address != command || !issued.target.matches(playback)
        ) return
        when (issued.target.action) {
            PipPlayback.Action.PLAY -> issued.target.engine.play()
            PipPlayback.Action.PAUSE -> issued.target.engine.pause()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        if (activity !== this.activity || activity.isInPictureInPictureMode) return
        // Android reuses the pinned activity, so the same tab is still attached on return.
        if (wasFullscreen && page?.session === session && session?.isOpen == true) session.exitFullScreen()
        release()
        onReturn()
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity === this.activity && !activity.isInPictureInPictureMode) {
            release()
            onReturn()
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (activity === this.activity) release()
    }

    private fun release() {
        if (watching) {
            watching = false
            activity.application.unregisterActivityLifecycleCallbacks(this)
            active.remove(entry)
        }
        mediaAction?.action?.actionIntent?.cancel()
        mediaAction = null
        backAction.actionIntent.cancel()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    companion object {
        /** Pin the mini surface selected by the owner. Searching this window could find another page. */
        fun enterMini(activity: Activity, page: GeckoView, expected: GeckoSession, returned: () -> Unit): Boolean {
            if (activity.isDestroyed || activity.isFinishing || activity.isInPictureInPictureMode ||
                !BrowserChromePreferences(activity).lineLook || !page.isAttachedToWindow ||
                page.session !== expected || !expected.isOpen ||
                geckoTabSessionKind(expected) != TabSessionKind.PERSONAL) return false
            return try {
                BrowserPictureInPicture(activity, page, false, returned).enter()
            } catch (_: IllegalStateException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        private const val PLAYBACK_ACTION = "org.lemma.browser.media.PIP_PLAYBACK"
        private val active = mutableMapOf<String, BrowserPictureInPicture>()
        // Media callbacks carry the original Gecko tab even when the shell wraps the delegate.
        private val playbacks = IdentityHashMap<GeckoSession, PipPlayback<MediaSession>>()
        private var lastBackRequest = 0

        fun mediaActivated(tab: GeckoSession, media: MediaSession) {
            if (playbacks[tab]?.engine !== media) updatePlayback(tab, PipPlayback(media, playing = false))
        }

        fun mediaPlaying(tab: GeckoSession, media: MediaSession, playing: Boolean) {
            if (playing || playbacks[tab]?.engine === media) updatePlayback(tab, PipPlayback(media, playing))
        }

        fun mediaWithdrawn(media: MediaSession) {
            val tab = playbacks.entries.firstOrNull { it.value.engine === media }?.key ?: return
            updatePlayback(tab, null)
        }

        private fun updatePlayback(tab: GeckoSession, playback: PipPlayback<MediaSession>?) {
            if (playback?.matches(playbacks[tab]) == true) return
            if (playback == null) playbacks.remove(tab) else playbacks[tab] = playback
            active.values.filter { it.session === tab }.forEach { it.refreshActions() }
        }

        /** Called only by the existing, non-exported media service. */
        fun handlePlaybackCommand(intent: Intent?): Boolean {
            if (intent?.action != PLAYBACK_ACTION) return false
            val address = intent.data ?: return true
            val entry = address.authority ?: return true
            active[entry]?.playOrPause(address)
            return true
        }
    }
}

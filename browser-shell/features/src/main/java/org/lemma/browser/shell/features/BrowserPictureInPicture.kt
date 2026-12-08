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
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import java.util.UUID

/** Binds system PiP actions to the personal tab that provided the visible Gecko view. */
internal class BrowserPictureInPicture(
    private val activity: Activity,
    private val page: GeckoView?,
    private val wasFullscreen: Boolean,
    private val onReturn: () -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private val session = page?.session
    private val media = session?.mediaSessionDelegate as? BrowserMedia
    private val entry = UUID.randomUUID().toString()
    private var revision = 0
    private var mediaAction: MediaControl? = null
    private var watching = false
    private val backAction = RemoteAction(
        Icon.createWithResource(activity, android.R.drawable.ic_menu_revert),
        activity.getText(R.string.browser_pip_back_to_tab),
        activity.getText(R.string.browser_pip_back_to_tab),
        PendingIntent.getActivity(
            activity, ++lastBackRequest, Intent().setComponent(activity.componentName).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ), PendingIntent.FLAG_IMMUTABLE,
        ),
    )
    private val onPlaybackChanged: () -> Unit = {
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
                media?.onPipPlaybackChanged = onPlaybackChanged
                activity.application.registerActivityLifecycleCallbacks(this)
            }
            return entered
        } finally {
            if (!entered) release()
        }
    }

    private fun parameters(): PictureInPictureParams {
        val target = media?.pipPlayback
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
        val icon = if (pause) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val label = activity.getText(if (pause) R.string.browser_pause else R.string.browser_play)
        return MediaControl(target, address, RemoteAction(Icon.createWithResource(activity, icon), label, label, intent))
    }

    private fun playOrPause(command: Uri) {
        val issued = mediaAction ?: return
        if (!activity.isInPictureInPictureMode || page?.session !== session || issued.address != command ||
            !issued.target.matches(media?.pipPlayback)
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
            if (media != null && media.onPipPlaybackChanged === onPlaybackChanged) media.onPipPlaybackChanged = null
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
        private const val PLAYBACK_ACTION = "org.lemma.browser.media.PIP_PLAYBACK"
        private val active = mutableMapOf<String, BrowserPictureInPicture>()
        private var lastBackRequest = 0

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

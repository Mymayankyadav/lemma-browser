// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession as AndroidMediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import org.lemma.browser.shell.R
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession

/** The notification controls the same Gecko media session the owner started in the shell. */
class MediaPlaybackService : Service() {
    private lateinit var session: AndroidMediaSession

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.browser_media), NotificationManager.IMPORTANCE_LOW),
        )
        session = AndroidMediaSession(this, "Lemma browser media").apply {
            setCallback(object : AndroidMediaSession.Callback() {
                override fun onPlay() { current?.engine?.play() }
                override fun onPause() { current?.engine?.pause() }
                override fun onStop() { stopPlayback() }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        refresh()
        when (intent?.action) {
            PLAY -> current?.engine?.play()
            PAUSE -> current?.engine?.pause()
            STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun refresh() {
        val playback = current
        val playing = playback?.playing == true
        val title = playback?.title?.takeIf(String::isNotBlank) ?: getString(R.string.browser_media)
        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        session.setSessionActivity(openApp)
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (playing) 1f else 0f)
            .build())
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOngoing(playing)
            .addAction(if (playing) action(PAUSE, R.string.browser_pause, android.R.drawable.ic_media_pause)
                else action(PLAY, R.string.browser_play, android.R.drawable.ic_media_play))
            .addAction(action(STOP, R.string.browser_stop, android.R.drawable.ic_menu_close_clear_cancel))
            .setDeleteIntent(command(STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION, notification)
        }
        if (playback == null) stopNotification()
    }

    private fun action(operation: String, label: Int, icon: Int) = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(this, icon), getString(label), command(operation),
    ).build()

    private fun command(action: String) = PendingIntent.getService(
        this, 0, Intent(this, MediaPlaybackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun stopPlayback() {
        val playback = current
        current = null
        playback?.engine?.stop()
        stopNotification()
    }

    private fun stopNotification() {
        if (instance === this) instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (instance === this) instance = null
        session.release()
        super.onDestroy()
    }

    internal data class Playback(val engine: MediaSession, val title: String, val playing: Boolean)

    companion object {
        private const val CHANNEL = "lemma_browser_media"
        private const val NOTIFICATION = 0x4c42
        private const val PLAY = "org.lemma.browser.media.PLAY"
        private const val PAUSE = "org.lemma.browser.media.PAUSE"
        private const val STOP = "org.lemma.browser.media.STOP"
        private var current: Playback? = null
        private var instance: MediaPlaybackService? = null

        internal fun publish(context: Context, playback: Playback) {
            current = playback
            val service = instance
            if (service != null) {
                service.refresh()
                return
            }
            try {
                context.startForegroundService(Intent(context, MediaPlaybackService::class.java))
            } catch (_: IllegalStateException) {
                current = null
            } catch (_: SecurityException) {
                current = null
            }
        }

        internal fun update(playback: Playback) {
            if (current?.engine !== playback.engine) return
            current = playback
            instance?.refresh()
        }

        internal fun clear(engine: MediaSession) {
            if (current?.engine !== engine) return
            current = null
            instance?.stopNotification()
        }
    }
}

internal class BrowserMedia(private val context: Context) : MediaSession.Delegate {
    private var active: MediaSession? = null
    private var title = ""
    private var playing = false

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
        playing = true
        MediaPlaybackService.publish(context, MediaPlaybackService.Playback(mediaSession, title, true))
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        playing = false
        MediaPlaybackService.update(MediaPlaybackService.Playback(mediaSession, title, false))
    }

    override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
        title = meta.title.orEmpty().take(200)
        MediaPlaybackService.update(MediaPlaybackService.Playback(mediaSession, title, playing))
    }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) = close()

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) = close()

    fun close() {
        active?.let(MediaPlaybackService::clear)
        active = null
        title = ""
        playing = false
    }
}

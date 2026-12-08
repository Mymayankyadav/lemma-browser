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
        if (BrowserPictureInPicture.handlePlaybackCommand(intent)) {
            if (instance !== this) stopSelfResult(startId)
            return START_NOT_STICKY
        }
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
        val playback = current ?: return stopNotification()
        clear(playback.engine)
        playback.engine.stop()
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

    companion object {
        private const val CHANNEL = "lemma_browser_media"
        private const val NOTIFICATION = 0x4c42
        private const val PLAY = "org.lemma.browser.media.PLAY"
        private const val PAUSE = "org.lemma.browser.media.PAUSE"
        private const val STOP = "org.lemma.browser.media.STOP"
        private val sessions = MediaPlaybackSessions<MediaSession>()
        private val current get() = sessions.current
        private var instance: MediaPlaybackService? = null

        internal fun publish(context: Context, playback: Playback<MediaSession>) {
            sessions.play(playback)
            val service = instance
            if (service != null) {
                service.refresh()
                return
            }
            try {
                context.startForegroundService(Intent(context, MediaPlaybackService::class.java))
            } catch (_: IllegalStateException) {
                sessions.remove(playback.engine)
            } catch (_: SecurityException) {
                sessions.remove(playback.engine)
            }
        }

        internal fun update(playback: Playback<MediaSession>) {
            val previous = current
            sessions.update(playback)
            if (previous != current) instance?.refresh()
        }

        internal fun clear(engine: MediaSession) {
            val previous = current
            sessions.remove(engine)
            if (previous == current) return
            if (current == null) instance?.stopNotification() else instance?.refresh()
        }
    }
}

internal data class Playback<Engine : Any>(val engine: Engine, val title: String, val playing: Boolean)

/** Prefer the most recently started playing tab. Paused tabs remain available for resume. */
internal class MediaPlaybackSessions<Engine : Any> {
    private val sessions = LinkedHashMap<Engine, Playback<Engine>>()

    val current: Playback<Engine>?
        get() = sessions.values.lastOrNull { it.playing } ?: sessions.values.lastOrNull()

    fun play(playback: Playback<Engine>) {
        sessions.remove(playback.engine)
        sessions[playback.engine] = playback
    }

    fun update(playback: Playback<Engine>) {
        sessions.replace(playback.engine, playback)
    }

    fun remove(engine: Engine) {
        sessions.remove(engine)
    }
}

internal class BrowserMedia(private val context: Context) : MediaSession.Delegate {
    private var active: MediaSession? = null
    private var title = ""
    private var playing = false
    var onPipPlaybackChanged: (() -> Unit)? = null
    val pipPlayback: PipPlayback<MediaSession>? get() = active?.let { PipPlayback(it, playing) }

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
        onPipPlaybackChanged?.invoke()
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
        playing = true
        MediaPlaybackService.publish(context, Playback(mediaSession, title, true))
        onPipPlaybackChanged?.invoke()
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        playing = false
        MediaPlaybackService.update(Playback(mediaSession, title, false))
        onPipPlaybackChanged?.invoke()
    }

    override fun onMetadata(session: GeckoSession, mediaSession: MediaSession, meta: MediaSession.Metadata) {
        title = meta.title.orEmpty().take(200)
        MediaPlaybackService.update(Playback(mediaSession, title, playing))
    }

    override fun onStop(session: GeckoSession, mediaSession: MediaSession) = close()

    override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) = close()

    fun close() {
        active?.let(MediaPlaybackService::clear)
        active = null
        title = ""
        playing = false
        onPipPlaybackChanged?.invoke()
    }
}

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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.pagetools.NarrationCommands
import org.lemma.browser.shell.pagetools.NarrationNotification
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.MediaSession

/** The notification controls the owner's current browser playback or Reader narration. */
open class MediaPlaybackService : Service() {
    private lateinit var session: AndroidMediaSession

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.browser_media), NotificationManager.IMPORTANCE_LOW),
        )
        session = AndroidMediaSession(this, "Lemma browser media").apply {
            setCallback(object : AndroidMediaSession.Callback() {
                override fun onPlay() { playCurrent() }
                override fun onPause() { pauseCurrent() }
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
            PLAY -> playCurrent()
            PAUSE -> pauseCurrent()
            STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    private fun playCurrent() {
        when (val engine = current?.engine) {
            is MediaSession -> engine.play()
            is NarrationCommands -> engine.play()
        }
    }

    private fun pauseCurrent() {
        when (val engine = current?.engine) {
            is MediaSession -> engine.pause()
            is NarrationCommands -> engine.pause()
        }
    }

    private fun refresh() {
        val playback = current
        val playing = playback?.playing == true
        val title = playback?.title?.takeIf(String::isNotBlank) ?: getString(R.string.browser_media)
        val openApp = if (this is PrivateMediaPlaybackService) null else packageManager.getLaunchIntentForPackage(packageName)?.let {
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
        val id = if (this is PrivateMediaPlaybackService) NOTIFICATION + 1 else NOTIFICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(id, notification)
        }
        if (playback == null) stopNotification()
    }

    private fun action(operation: String, label: Int, icon: Int) = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(this, icon), getString(label), command(operation),
    ).build()

    private fun command(action: String) = PendingIntent.getService(
        this, 0, Intent(this, javaClass).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun stopPlayback() {
        val playback = current ?: return stopNotification()
        removePlayback(playback.engine)
        when (val engine = playback.engine) {
            is MediaSession -> engine.stop()
            is NarrationCommands -> engine.stop()
        }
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
        private val sessions = MediaPlaybackSessions<Any>()
        private val current get() = sessions.current
        private var instance: MediaPlaybackService? = null
        // A start may arrive after publish but before Android creates the service.
        // Retain only the Personal application context, never a tab or its activity.
        private var personalApp: Context? = null

        @JvmStatic
        fun studyStarted() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                Handler(Looper.getMainLooper()).post { studyStarted() }
                return
            }
            val app = personalApp ?: return
            val settings = BrowserChromePreferences(app)
            sessions.studyStarted(settings.lineLook, settings.quietWhenStudying) { engine ->
                when (engine) {
                    is MediaSession -> engine.pause()
                    is NarrationCommands -> engine.pause()
                    else -> Unit
                }
            }
        }

        internal fun publish(context: Context, playback: Playback<MediaSession>) =
            publish(context, playback, MediaPlaybackService::class.java)

        private fun publish(context: Context, playback: Playback<Any>, component: Class<out MediaPlaybackService>) {
            if (component === MediaPlaybackService::class.java) personalApp = context.applicationContext
            sessions.play(playback, privateProfile = component === PrivateMediaPlaybackService::class.java)
            val service = instance
            if (service != null) {
                service.refresh()
                return
            }
            try {
                context.startForegroundService(Intent(context, component))
            } catch (_: IllegalStateException) {
                sessions.remove(playback.engine)
            } catch (_: SecurityException) {
                sessions.remove(playback.engine)
            }
        }

        internal fun update(playback: Playback<MediaSession>) = updatePlayback(playback)

        private fun updatePlayback(playback: Playback<Any>) {
            val previous = current
            sessions.update(playback)
            if (previous != current) instance?.refresh()
        }

        internal fun clear(engine: MediaSession) = removePlayback(engine)

        private fun removePlayback(engine: Any) {
            if (engine is MediaSession) BrowserPictureInPicture.mediaWithdrawn(engine)
            val previous = current
            sessions.remove(engine)
            if (current == null) personalApp = null
            if (previous == current) return
            if (current == null) instance?.stopNotification() else instance?.refresh()
        }

        @JvmStatic
        @JvmName("narrationNotification")
        internal fun narrationNotification(context: Context, privateMode: Boolean): NarrationNotification {
            val app = context.applicationContext
            val component = if (privateMode) PrivateMediaPlaybackService::class.java else MediaPlaybackService::class.java
            fun playbackTitle(title: String) = if (privateMode) app.getString(R.string.page_listen) else title
            return object : NarrationNotification {
                override fun started(commands: NarrationCommands, title: String) =
                    publish(app, Playback(commands, playbackTitle(title), true), component)

                override fun paused(commands: NarrationCommands, title: String) =
                    updatePlayback(Playback(commands, playbackTitle(title), false))

                override fun clear(commands: NarrationCommands) = removePlayback(commands)
            }
        }
    }
}

/** The Strict Private host keeps its playback queue and controls in its own process. */
class PrivateMediaPlaybackService : MediaPlaybackService()

internal data class Playback<out Engine : Any>(val engine: Engine, val title: String, val playing: Boolean)

/** Prefer the most recently started playing tab. Paused tabs remain available for resume. */
internal class MediaPlaybackSessions<Engine : Any> {
    private val sessions = LinkedHashMap<Engine, Playback<Engine>>()
    private val privatePlayers = HashSet<Engine>()

    val current: Playback<Engine>?
        get() = sessions.values.lastOrNull { it.playing } ?: sessions.values.lastOrNull()

    @JvmOverloads fun play(playback: Playback<Engine>, privateProfile: Boolean = false) {
        if (privateProfile) privatePlayers.add(playback.engine) else privatePlayers.remove(playback.engine)
        sessions.remove(playback.engine)
        sessions[playback.engine] = playback
    }

    fun update(playback: Playback<Engine>) {
        sessions.replace(playback.engine, playback)
    }

    /** Engine callbacks can update or withdraw a session synchronously. Do not pause
     * a replacement, bring anything forward, or turn an already paused tab back on. */
    fun studyStarted(line: Boolean, quiet: Boolean, pause: (Engine) -> Unit) {
        if (!line || !quiet) return
        for (entry in sessions.values.toList()) {
            if (entry.playing && entry.engine !in privatePlayers && sessions[entry.engine] === entry) {
                runCatching { pause(entry.engine) }
            }
        }
    }

    fun remove(engine: Engine) {
        privatePlayers.remove(engine)
        sessions.remove(engine)
    }
}

internal class BrowserMedia(private val context: Context) : MediaSession.Delegate {
    private var active: MediaSession? = null
    private var title = ""
    private var playing = false

    override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
        BrowserPictureInPicture.mediaActivated(session, mediaSession)
    }

    override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
        active = mediaSession
        playing = true
        MediaPlaybackService.publish(context, Playback(mediaSession, title, true))
        BrowserPictureInPicture.mediaPlaying(session, mediaSession, playing = true)
    }

    override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
        playing = false
        MediaPlaybackService.update(Playback(mediaSession, title, false))
        BrowserPictureInPicture.mediaPlaying(session, mediaSession, playing = false)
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
    }
}

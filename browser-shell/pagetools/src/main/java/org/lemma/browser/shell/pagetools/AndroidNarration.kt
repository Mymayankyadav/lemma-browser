// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.util.Locale

internal interface NarrationCommands {
    fun play()
    fun pause()
    fun stop()
}

internal interface NarrationNotification {
    fun started(commands: NarrationCommands, title: String)
    fun paused(commands: NarrationCommands, title: String)
    fun clear(commands: NarrationCommands)
}

internal class AndroidNarration(
    context: Context,
    private val title: String,
    private val text: String,
    private val locale: Locale,
    private val notification: NarrationNotification,
    private val changed: (AndroidNarration) -> Unit,
    private val highlight: (SpeechSentence?) -> Unit,
) : NarrationCommands, AutoCloseable {
    enum class State { PREPARING, READY, UNAVAILABLE }

    private val cacheDir = context.cacheDir
    private val ui = Handler(Looper.getMainLooper())
    private val sentences = speechSentences(text, locale)
    private val cursor = ListenCursor(sentences.size)
    private val timing by lazy { NarrationTime.from(text, sentences, locale) }
    private val audio = context.getSystemService(AudioManager::class.java)
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lemma:ReaderAudio")?.apply { setReferenceCounted(false) }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) pause() }, ui)
        .build()
    private val clips = LinkedHashMap<Int, ParcelFileDescriptor>(20, 0.75f, true)
    private var rendering: RenderJob? = null
    private var voicePreferences: NarrationVoicePreferences? = null
    private var voicePrivateMode = true
    private var platformVoices: Map<String, Voice> = emptyMap()
    private var selectedVoice: NarrationVoiceOption? = null
    var voices: List<NarrationVoiceOption> = emptyList()
        private set
    val selectedVoiceId get() = selectedVoice?.id
    private var previewing = false
    private var previewFile: ParcelFileDescriptor? = null
    private var player: MediaPlayer? = null
    private var playerSentence: Int? = null
    private var playerReady = false
    private var nextId = 0L
    private var wantsPlay = false
    private var ownsFocus = false
    private var closed = false
    var state = State.PREPARING
        private set
    val playing get() = cursor.playing
    val speed get() = cursor.speed
    val buffering get() = playing && !playerReady
    private val tts = TextToSpeech(context.applicationContext) { status -> ui.post { initialize(status) } }

    /** Called by the Line reader before the asynchronous engine initialization is delivered. */
    fun enableVoiceChoice(preferences: NarrationVoicePreferences, privateMode: Boolean) {
        if (closed || state != State.PREPARING) return
        voicePreferences = preferences
        voicePrivateMode = privateMode
    }

    private fun initialize(status: Int) {
        if (closed) return
        if (status != TextToSpeech.SUCCESS || sentences.isEmpty()) {
            fail()
            return
        }
        platformVoices = runCatching { tts.voices.orEmpty().associateBy { it.name } }.getOrDefault(emptyMap())
        val catalog = NarrationVoices(platformVoices.values.map {
            NarrationVoiceOption(it.name, it.locale, it.isNetworkConnectionRequired,
                "notInstalled" !in it.features.orEmpty(), it.quality)
        }, locale, voicePrivateMode)
        if (voicePreferences != null) voices = catalog.choices
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { ui.post { completeSynthesis(id, success = true) } }
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String?) { ui.post { completeSynthesis(id, success = false) } }
        })
        val selected = if (voicePreferences != null) catalog.initial(voicePreferences?.chosen(locale))
            else platformVoices.values.filter {
                !it.isNetworkConnectionRequired && it.locale.language == locale.language &&
                    "notInstalled" !in it.features.orEmpty()
            }.maxWithOrNull(compareBy({ it.locale.country == locale.country }, { it.quality }))?.let {
                NarrationVoiceOption(it.name, it.locale, false, true, it.quality)
            }
        val voice = selected?.let { platformVoices[it.id] }
        if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
            fail()
            return
        }
        selectedVoice = selected
        state = State.READY
        changed(this)
        if (wantsPlay) play()
    }

    override fun play() {
        cancelVoicePreview()
        if (closed || state == State.UNAVAILABLE || playing) return
        wantsPlay = true
        if (state != State.READY) return
        if (cursor.firstSentence > 0 && cursor.fullyRendered && cursor.positionMillis >= cursor.renderedMillis) {
            discardAudio(0)
        }
        if (audio?.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        ownsFocus = true
        cursor.play()
        notification.started(this, title)
        prepareAudio()
    }

    override fun pause() {
        wantsPlay = false
        if (previewing) {
            cancelVoicePreview()
            return
        }
        if (!playing) return
        rememberPosition()
        cursor.pause()
        releasePlayer()
        releaseFocus()
        releaseWakeLock()
        notification.paused(this, title)
        changed(this)
    }

    override fun stop() {
        val pending = rendering
        rendering = null
        tts.stop()
        pending?.close()
        finish()
        if (cursor.firstSentence > 0) discardAudio(0) else cursor.moveTo(0)
    }

    /** One explicit row tap chooses a voice and previews only the current sentence. */
    fun chooseVoice(id: String): Boolean {
        if (closed || voicePreferences == null) return false
        val choice = voices.firstOrNull { it.id == id } ?: return false
        val voice = platformVoices[id] ?: return false
        rememberPosition()
        val sentence = cursor.currentSentence
        pause()
        discardAudio(sentence)
        if (tts.setVoice(voice) != TextToSpeech.SUCCESS) {
            fail()
            return false
        }
        selectedVoice = choice
        voicePreferences?.choose(locale, id)
        state = State.READY
        wantsPlay = false
        if (audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            ownsFocus = true
            previewing = true
            keepAwake()
            highlight(sentences[sentence])
            renderSentence(sentence, preview = true)
        }
        changed(this)
        return true
    }

    fun cancelVoicePreview() {
        if (!previewing) return
        previewing = false
        val pending = rendering?.takeIf { it.preview }
        if (pending != null) {
            rendering = null
            tts.stop()
            pending.close()
        }
        releasePlayer()
        releaseFocus()
        releaseWakeLock()
        highlight(null)
        if (!closed) changed(this)
    }

    private fun discardAudio(firstSentence: Int) {
        val pending = rendering
        rendering = null
        tts.stop()
        pending?.close()
        previewing = false
        releasePlayer()
        releaseFocus()
        releaseWakeLock()
        clips.values.forEach(::closeFile)
        clips.clear()
        cursor.resetFrom(firstSentence)
    }

    val sentenceIndex get() = cursor.currentSentence
    val lastSentence get() = cursor.lastSentence

    val secondsLeft: Int?
        get() {
            if (cursor.fullyRendered && cursor.positionMillis >= cursor.renderedMillis) return 0
            val point = cursor.point()
            val index = playerSentence ?: point?.sentence ?: cursor.renderedCount
            val duration = cursor.startOf(index + 1) - cursor.startOf(index)
            val saved = if (duration > 0) (point?.offsetMillis ?: 0L).toDouble() / duration else 0.0
            val fraction = if (playerReady && !previewing) runCatching {
                player?.let { if (it.duration > 0) it.currentPosition.toDouble() / it.duration else saved } ?: saved
            }.getOrDefault(saved) else saved
            return timing.secondsLeft(index, fraction, speed)
        }

    fun selectSentence(index: Int) {
        if (closed || state != State.READY) return
        cancelVoicePreview()
        if (index.coerceAtLeast(0) < cursor.firstSentence) {
            val resume = playing
            pause()
            discardAudio(index)
            if (resume) play() else prepareAudio()
            return
        }
        rememberPosition()
        releasePlayer()
        cursor.selectSentence(index)
        prepareAudio()
    }

    fun move(seconds: Int) {
        if (closed || state != State.READY) return
        cancelVoicePreview()
        rememberPosition()
        releasePlayer()
        cursor.seek(seconds)
        prepareAudio()
    }

    fun setSpeed(speed: Float) {
        cursor.rate(speed)
        val playingNow = player
        if (playing && playerReady && playingNow != null) {
            runCatching {
                playingNow.playbackParams = playbackParams()
                keepAwake()
            }.onFailure { fail() }
        }
        changed(this)
    }

    private fun prepareAudio() {
        if (previewing) return
        val point = cursor.point()
        if (playing && cursor.fullyRendered && point == null) {
            finish()
            return
        }
        if (playing) keepAwake()
        if (player == null) {
            highlight(point?.let { sentences[it.sentence] })
            if (playing && point != null) clips[point.sentence]?.let { startPlayer(point, it) }
        }
        if (rendering == null && state == State.READY) {
            val missing = point?.sentence?.takeIf { it !in clips }
            val ahead = !cursor.fullyRendered && cursor.renderedMillis - cursor.positionMillis < PREFETCH_MILLIS &&
                cursor.renderedCount - (point?.sentence ?: cursor.renderedCount) < MAX_CLIPS - 4
            val needsMoreAudio = (playing && ahead) || (!cursor.fullyRendered && point == null)
            val next = missing ?: cursor.renderedCount.takeIf { needsMoreAudio }
            next?.let(::renderSentence)
        }
        changed(this)
    }

    private fun renderSentence(index: Int, preview: Boolean = false) {
        val sentence = sentences[index]
        val id = (++nextId).toString()
        @Suppress("DEPRECATION")
        val params = Bundle().apply {
            putBoolean(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, selectedVoice?.needsNetwork == true)
        }
        val result = runCatching {
            val file = File.createTempFile("reader-audio-", ".wav", cacheDir)
            try {
                val reader = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                rendering = RenderJob(id, index, reader, preview)
                val speech = text.substring(sentence.start, sentence.end)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY).use { writer ->
                        check(file.delete())
                        tts.synthesizeToFile(speech, params, writer, id)
                    }
                } else {
                    tts.synthesizeToFile(speech, params, file, id)
                }
            } finally {
                // A decoder gets the descriptor, never a stable filename. The audio disappears on close.
                file.delete()
            }
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) fail()
        else ui.postDelayed({ if (rendering?.id == id) fail() }, SYNTHESIS_TIMEOUT_MILLIS)
    }

    private fun completeSynthesis(id: String?, success: Boolean) {
        val job = rendering?.takeIf { it.id == id } ?: return
        rendering = null
        val duration = if (success) renderedAudioDuration(job, cursor) else null
        if (duration == null) {
            job.close()
            fail()
            return
        }
        if (job.preview) {
            if (!previewing || closed) {
                job.close()
                return
            }
            previewFile = job.file
            startPlayer(SpeechPosition(job.index, 0), job.file, preview = true)
            return
        }
        if (job.index == cursor.renderedCount) cursor.rendered(duration)
        clips[job.index] = job.file
        while (clips.size > MAX_CLIPS) {
            val current = cursor.point()?.sentence ?: cursor.renderedCount
            val farthest = clips.keys.maxBy { kotlin.math.abs(it - current) }
            closeFile(clips.remove(farthest))
        }
        prepareAudio()
    }

    private fun startPlayer(point: SpeechPosition, file: ParcelFileDescriptor, preview: Boolean = false) {
        val next = MediaPlayer()
        player = next
        playerReady = false
        playerSentence = point.sentence
        try {
            next.setAudioAttributes(attributes)
            next.setDataSource(file.fileDescriptor)
            next.setOnPreparedListener {
                if (player !== next || !(playing || previewing)) return@setOnPreparedListener
                if (point.offsetMillis > 0) {
                    next.setOnSeekCompleteListener { startPrepared(next) }
                    next.seekTo(point.offsetMillis.coerceIn(0L, (next.duration - 1L).coerceAtLeast(0L)),
                        MediaPlayer.SEEK_CLOSEST)
                } else startPrepared(next)
            }
            next.setOnCompletionListener {
                if (player !== next) return@setOnCompletionListener
                if (preview) {
                    cancelVoicePreview()
                    return@setOnCompletionListener
                }
                cursor.moveTo(cursor.startOf(point.sentence + 1))
                releasePlayer()
                prepareAudio()
            }
            next.setOnErrorListener { _, _, _ ->
                if (player === next) fail()
                true
            }
            next.prepareAsync()
        } catch (_: Exception) {
            fail()
        }
    }

    private fun startPrepared(next: MediaPlayer) {
        if (player !== next || !(playing || previewing)) return
        runCatching {
            playerReady = true
            next.playbackParams = playbackParams()
            next.start()
            keepAwake()
            changed(this)
        }.onFailure { fail() }
    }

    private fun playbackParams() = PlaybackParams().allowDefaults().setSpeed(speed).setPitch(1f)

    private fun rememberPosition() {
        if (!playerReady || previewing) return
        val sentence = playerSentence ?: return
        player?.let { cursor.moveTo(cursor.startOf(sentence) + it.currentPosition) }
    }

    private fun releasePlayer() {
        val previous = player
        player = null
        playerSentence = null
        playerReady = false
        previous?.release()
        closeFile(previewFile)
        previewFile = null
    }

    private fun releaseFocus() {
        if (ownsFocus) audio?.abandonAudioFocusRequest(focus)
        ownsFocus = false
    }

    private fun keepAwake() {
        val remaining = if (playerReady) player?.let { it.duration - it.currentPosition } ?: 0 else 0
        wakeLock?.acquire(SYNTHESIS_TIMEOUT_MILLIS + (remaining.coerceAtLeast(0) / speed).toLong())
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
    }

    private fun fail() {
        state = State.UNAVAILABLE
        tts.stop()
        rendering?.close()
        rendering = null
        finish()
    }

    private fun finish() {
        wantsPlay = false
        previewing = false
        cursor.pause()
        releasePlayer()
        releaseFocus()
        releaseWakeLock()
        notification.clear(this)
        highlight(null)
        if (!closed) changed(this)
    }

    override fun close() {
        if (closed) return
        closed = true
        finish()
        tts.shutdown()
        rendering?.close()
        rendering = null
        clips.values.forEach(::closeFile)
        clips.clear()
        ui.removeCallbacksAndMessages(null)
    }

    private class RenderJob(val id: String, val index: Int, val file: ParcelFileDescriptor, val preview: Boolean) {
        fun close() = closeFile(file)
    }

    private companion object {
        const val SYNTHESIS_TIMEOUT_MILLIS = 90_000L
        const val PREFETCH_MILLIS = 32_000L
        const val MAX_CLIPS = 18

        fun closeFile(file: ParcelFileDescriptor?) { runCatching { file?.close() } }

        fun renderedAudioDuration(job: RenderJob, cursor: ListenCursor): Long? {
            if (!job.preview && job.index < cursor.renderedCount) return cursor.startOf(job.index + 1) - cursor.startOf(job.index)
            val header = ByteArray(44)
            return runCatching {
                if (android.system.Os.pread(job.file.fileDescriptor, header, 0, header.size, 0) == header.size) {
                    renderedSpeechMillis(header)
                } else null
            }.getOrNull()
        }
    }
}

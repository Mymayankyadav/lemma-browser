// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
    private val application = context.applicationContext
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
    private var sampleSentence = ""
    private var voiceSession: NarrationVoiceSession? = null
    private var platformVoices: Map<String, Voice> = emptyMap()
    private var selectedVoice: NarrationVoiceOption? = null
    var voices: List<NarrationVoiceOption> = emptyList()
        private set
    val selectedVoiceId get() = selectedVoice?.id
    val candidateVoiceId get() = voiceSession?.candidate?.id
    var needsInternet = false
        private set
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
    fun enableVoiceChoice(preferences: NarrationVoicePreferences, privateMode: Boolean, sampleSentence: String) {
        if (closed || state != State.PREPARING) return
        voicePreferences = preferences
        voicePrivateMode = privateMode
        this.sampleSentence = sampleSentence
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
        if (voicePreferences != null) voiceSession =
            NarrationVoiceSession(catalog, voicePreferences?.chosen(locale), sampleSentence)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { ui.post { completeSynthesis(id, success = true) } }
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(id: String?) { ui.post { completeSynthesis(id, success = false) } }
        })
        val selected = if (voicePreferences != null) voiceSession?.selected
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
        if (selectedVoice?.needsNetwork == true && !online()) {
            fail(network = true)
            return
        }
        needsInternet = false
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

    /** A network row samples fixed Lemma words, without changing the article voice or its default. */
    fun chooseVoice(id: String): Boolean {
        if (closed || voicePreferences == null) return false
        val session = voiceSession ?: return false
        if (voices.none { it.id == id }) return false
        rememberPosition()
        val sentence = cursor.currentSentence
        pause()
        discardAudio(sentence)
        val span = sentences[sentence]
        val request = session.preview(id, text.substring(span.start, span.end), online())
        selectedVoice = session.selected
        val speech = when (request) {
            NarrationVoiceRequest.NeedsInternet -> {
                fail(network = true)
                return true
            }
            NarrationVoiceRequest.Unavailable -> return false
            is NarrationVoiceRequest.Speak -> request
        }
        if (!applyVoice(speech.voice)) {
            fail(network = speech.voice.needsNetwork)
            return false
        }
        voicePreferences?.choose(locale, id, needsNetwork = speech.voice.needsNetwork)
        needsInternet = false
        state = if (selectedVoice == null) State.UNAVAILABLE else State.READY
        wantsPlay = false
        if (audio?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            ownsFocus = true
            previewing = true
            keepAwake()
            highlight(span.takeUnless { speech.voice.needsNetwork })
            renderSpeech(sentence, speech)
        }
        changed(this)
        return true
    }

    /** Separate owner action. This permission lives only in this article's narration object. */
    fun useVoiceForArticle(id: String): Boolean {
        if (closed || voicePrivateMode || voicePreferences == null) return false
        val session = voiceSession ?: return false
        val choice = session.candidate?.takeIf { it.id == id && it.needsNetwork } ?: return false
        if (!online()) {
            fail(network = true)
            return false
        }
        rememberPosition()
        val sentence = cursor.currentSentence
        pause()
        discardAudio(sentence)
        if (!applyVoice(choice)) {
            fail(network = true)
            return false
        }
        if (!session.useForArticle(id)) return false
        selectedVoice = session.selected
        needsInternet = false
        state = State.READY
        changed(this)
        return true
    }

    fun dismissVoiceChoices() {
        voiceSession?.dismissPreview()
        cancelVoicePreview()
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
        // Article consent is not a request to render page text while the player is paused.
        if (selectedVoice?.needsNetwork == true && !playing) {
            changed(this)
            return
        }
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

    private fun renderSentence(index: Int) {
        val sentence = sentences[index]
        val words = text.substring(sentence.start, sentence.end)
        val request = voiceSession?.article(words, online()) ?: selectedVoice?.let {
            NarrationVoiceRequest.Speak(it, words, false)
        } ?: NarrationVoiceRequest.Unavailable
        when (request) {
            NarrationVoiceRequest.NeedsInternet -> fail(network = true)
            NarrationVoiceRequest.Unavailable -> fail()
            is NarrationVoiceRequest.Speak -> renderSpeech(index, request)
        }
    }

    private fun renderSpeech(index: Int, speech: NarrationVoiceRequest.Speak) {
        // Set the named voice for every request: a temporary sample cannot become a fallback.
        if (voicePreferences != null &&
            ((speech.voice.needsNetwork && !online()) || !applyVoice(speech.voice))) {
            fail(network = speech.voice.needsNetwork)
            return
        }
        val id = (++nextId).toString()
        @Suppress("DEPRECATION")
        val params = Bundle().apply {
            putBoolean(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, speech.voice.needsNetwork)
            if (voicePreferences != null)
                putBoolean(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, !speech.voice.needsNetwork)
        }
        val result = runCatching {
            val file = File.createTempFile("reader-audio-", ".wav", cacheDir)
            try {
                val reader = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                rendering = RenderJob(id, index, reader, speech.preview, speech.voice.needsNetwork)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY).use { writer ->
                        check(file.delete())
                        tts.synthesizeToFile(speech.text, params, writer, id)
                    }
                } else {
                    tts.synthesizeToFile(speech.text, params, file, id)
                }
            } finally {
                // A decoder gets the descriptor, never a stable filename. The audio disappears on close.
                file.delete()
            }
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) fail(network = speech.voice.needsNetwork)
        else ui.postDelayed({ if (rendering?.id == id) fail(network = speech.voice.needsNetwork) },
            SYNTHESIS_TIMEOUT_MILLIS)
    }

    private fun applyVoice(choice: NarrationVoiceOption): Boolean {
        if (choice.needsNetwork && (voicePrivateMode || voicePreferences == null)) return false
        val platform = platformVoices[choice.id] ?: return false
        if (platform.isNetworkConnectionRequired != choice.needsNetwork) return false
        return runCatching {
            tts.setVoice(platform) == TextToSpeech.SUCCESS && tts.voice?.name == choice.id
        }.getOrDefault(false)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun online(): Boolean {
        if (application.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE) !=
            PackageManager.PERMISSION_GRANTED) return false
        return runCatching {
            val manager = application.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    private fun completeSynthesis(id: String?, success: Boolean) {
        val job = rendering?.takeIf { it.id == id } ?: return
        rendering = null
        val duration = if (success) renderedAudioDuration(job, cursor) else null
        if (duration == null) {
            job.close()
            fail(network = job.network)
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

    private fun fail(network: Boolean = rendering?.network == true || selectedVoice?.needsNetwork == true) {
        needsInternet = network
        state = if (network && selectedVoice != null) State.READY else State.UNAVAILABLE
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

    private class RenderJob(val id: String, val index: Int, val file: ParcelFileDescriptor, val preview: Boolean,
        val network: Boolean) {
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

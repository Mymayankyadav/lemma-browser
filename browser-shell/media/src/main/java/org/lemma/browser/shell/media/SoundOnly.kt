// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import org.lemma.browser.agent.media.MAX_STAGED_MEDIA_BYTES
import java.io.File
import java.nio.ByteBuffer

/** The normal file permission, player check and complete-file verifier run first.
 * Copy one clear audio track. A failure must never offer the original video instead. */
internal object SoundOnly {
    class Track(val index: Int, val mime: String, val suffix: String)
    class Output(val file: File, val suffix: String)

    fun offered(line: Boolean, video: Boolean, saveFile: Boolean, siteLink: Boolean) =
        line && video && saveFile && !siteLink

    fun choose(types: List<String>, suffix: String): Track? {
        if (types.none { it.startsWith("video/") }) return null
        return types.mapIndexedNotNull { index, type ->
            when {
                suffix == "mp4" && type == MediaFormat.MIMETYPE_AUDIO_AAC -> Track(index, type, "m4a")
                suffix == "webm" && type in setOf(MediaFormat.MIMETYPE_AUDIO_VORBIS, MediaFormat.MIMETYPE_AUDIO_OPUS) ->
                    Track(index, type, "webm")
                else -> null
            }
        }.firstOrNull()
    }

    /** Preserve the presentation offsets. A missing or fragmented packet is not an audio file. */
    fun packetAllowed(size: Int, time: Long, previous: Long, flags: Int, copied: Long): Boolean =
        size > 0 && time >= 0 && time >= previous && flags and MediaExtractor.SAMPLE_FLAG_SYNC.inv() == 0 &&
            copied in 0..(MAX_STAGED_MEDIA_BYTES - size)

    fun extract(verified: File, suffix: String): Output {
        require(verified.length() in 1..MAX_STAGED_MEDIA_BYTES)
        return read(verified) { input ->
            val types = List(input.trackCount) { input.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            val track = checkNotNull(choose(types, suffix))
            input.selectTrack(types.indexOfFirst { it.startsWith("video/") })
            check(input.sampleTrackIndex >= 0)
            input.unselectTrack(input.sampleTrackIndex)
            input.selectTrack(track.index)
            input.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val file = File.createTempFile("owner-media-", ".part", checkNotNull(verified.parentFile))
            try {
                val format = if (track.suffix == "m4a") MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                    else MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
                val output = MediaMuxer(file.absolutePath, format)
                val count = try {
                    val target = output.addTrack(input.getTrackFormat(track.index))
                    output.start()
                    val packets = transfer(input, track.index, output, target)
                    output.stop()
                    packets
                } finally { output.release() }
                check(file.length() in 1..MAX_STAGED_MEDIA_BYTES)
                read(file) { result ->
                    check(result.trackCount == 1 && result.getTrackFormat(0).getString(MediaFormat.KEY_MIME) == track.mime)
                    check(transfer(result, 0, null, 0) == count)
                }
                Output(file, track.suffix)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
    }

    private inline fun <T> read(file: File, block: (MediaExtractor) -> T): T {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            check(extractor.trackCount in 1..64 && extractor.drmInitData == null)
            return block(extractor)
        } finally { extractor.release() }
    }

    private fun transfer(source: MediaExtractor, index: Int, output: MediaMuxer?, target: Int): Long {
        if (output == null) source.selectTrack(index)
        val buffer = ByteBuffer.allocateDirect(1024 * 1024)
        val info = MediaCodec.BufferInfo()
        // Leading edit lists can start before zero. Retain every packet and
        // its relative presentation time in the single-track container.
        val first = source.sampleTime
        var previous = -1L
        var bytes = 0L
        while (source.sampleTrackIndex >= 0) {
            check(source.sampleTrackIndex == index)
            val time = Math.subtractExact(source.sampleTime, first)
            val flags = source.sampleFlags
            buffer.clear()
            val size = source.readSampleData(buffer, 0)
            check(packetAllowed(size, time, previous, flags, bytes))
            info.set(0, size, time, if (flags == 0) 0 else MediaCodec.BUFFER_FLAG_KEY_FRAME)
            output?.writeSampleData(target, buffer, info)
            previous = time
            bytes += size
            if (!source.advance()) break
        }
        check(bytes > 0)
        return bytes
    }
}

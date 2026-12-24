// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import org.lemma.browser.agent.media.MediaFileCheckKt;
import org.lemma.browser.shell.media.SoundOnly;

/** Decode the extracted track through EOS and compare every packet with the synthetic silent signal.
 * The only local server input is the same five-second video used by the media policy tests. */
public final class B69SoundOnlyTest extends InstrumentationTestCase {
    private static final URI VIDEO = URI.create("http://127.0.0.1:8765/b36/direct.mp4");
    // AAC LC, 44.1 kHz, mono. One raw silence frame, 1024 samples, without ADTS framing.
    private static final byte[] SILENCE = {1, 24, 32, 7};
    private static final int FRAMES = 86;

    public void testClearVideoYieldsExactlyOnePlayableUnchangedAudioTrack() throws Exception {
        File directory = Files.createTempDirectory(getInstrumentation().getTargetContext()
                .getCacheDir().toPath(), "sound-check-").toFile();
        File silent = new File(directory, "silent.mp4");
        File video = new File(directory, "video.mp4");
        try {
            HttpURLConnection source = (HttpURLConnection) VIDEO.toURL().openConnection();
            source.setInstanceFollowRedirects(false);
            source.setReadTimeout(5000);
            source.setConnectTimeout(5000);
            try {
                assertEquals(200, source.getResponseCode());
                try (InputStream stream = source.getInputStream()) {
                    Files.copy(stream, silent.toPath());
                }
            } finally { source.disconnect(); }

            assertEquals("mp4", MediaFileCheckKt.verifiedMediaSuffix(silent, VIDEO, "video/mp4", false));
            try {
                SoundOnly.INSTANCE.extract(silent, "mp4");
                fail("A video with no audio was offered");
            } catch (IllegalStateException expected) {
                assertEquals(1, directory.list().length);
            }

            addTrack(silent, video);
            assertEquals("mp4", MediaFileCheckKt.verifiedMediaSuffix(video, VIDEO, "video/mp4", false));
            SoundOnly.Output sound = SoundOnly.INSTANCE.extract(video, "mp4");
            assertEquals("m4a", sound.getSuffix());
            assertTrue(sound.getFile().length() > 0 && sound.getFile().length() < video.length());
            assertPackets(sound.getFile());
            assertDecodesToEnd(sound.getFile());
        } finally {
            File[] files = directory.listFiles();
            if (files != null) for (File file : files) file.delete();
            directory.delete();
        }
    }

    private static void addTrack(File silent, File video) throws Exception {
        MediaExtractor source = new MediaExtractor();
        MediaMuxer muxer = new MediaMuxer(video.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        try {
            source.setDataSource(silent.getPath());
            assertEquals(1, source.getTrackCount());
            int picture = muxer.addTrack(source.getTrackFormat(0));
            MediaFormat audio = MediaFormat.createAudioFormat("audio/mp4a-latm", 44100, 1);
            audio.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{0x12, 0x08}));
            int track = muxer.addTrack(audio);
            muxer.start();
            source.selectTrack(0);
            ByteBuffer buffer = ByteBuffer.allocateDirect(16384);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            do {
                buffer.clear();
                int size = source.readSampleData(buffer, 0);
                assertTrue(size > 0);
                int sync = (source.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) == 0
                        ? 0 : MediaCodec.BUFFER_FLAG_KEY_FRAME;
                info.set(0, size, source.getSampleTime(), sync);
                muxer.writeSampleData(picture, buffer, info);
            } while (source.advance());
            for (int index = 0; index < FRAMES; index++) {
                buffer.clear();
                buffer.put(SILENCE).flip();
                info.set(0, SILENCE.length, index * 1024000000L / 44100, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                muxer.writeSampleData(track, buffer, info);
            }
            muxer.stop();
        } finally {
            source.release();
            muxer.release();
        }
    }

    private static void assertPackets(File sound) throws Exception {
        MediaExtractor result = new MediaExtractor();
        try {
            result.setDataSource(sound.getPath());
            assertEquals(1, result.getTrackCount());
            assertEquals("audio/mp4a-latm", result.getTrackFormat(0).getString(MediaFormat.KEY_MIME));
            result.selectTrack(0);
            ByteBuffer packet = ByteBuffer.allocateDirect(128);
            int frames = 0;
            do {
                packet.clear();
                assertEquals(SILENCE.length, result.readSampleData(packet, 0));
                for (int i = 0; i < SILENCE.length; i++) assertEquals(SILENCE[i], packet.get(i));
                frames++;
            } while (result.advance());
            assertEquals(FRAMES, frames);
        } finally { result.release(); }
    }

    /** The test needs a working decoder. A muted player also waits for an unrelated audio sink clock. */
    private static void assertDecodesToEnd(File audio) throws Exception {
        MediaExtractor source = new MediaExtractor();
        try {
            source.setDataSource(audio.getPath());
            MediaFormat format = source.getTrackFormat(0);
            assertTrue("The extracted track is too short", format.getLong(MediaFormat.KEY_DURATION) / 1000L > 1500);
            assertEquals(44100, format.getInteger(MediaFormat.KEY_SAMPLE_RATE));
            assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT));
            source.selectTrack(0);
            MediaCodec decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            try {
                decoder.configure(format, null, null, 0);
                decoder.start();
                try {
                    decode(source, decoder);
                } finally { decoder.stop(); }
            } finally { decoder.release(); }
        } finally { source.release(); }
    }

    private static void decode(MediaExtractor source, MediaCodec decoder) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int packets = 0;
        long samples = 0;
        boolean inputEnded = false;
        boolean outputEnded = false;
        long deadline = SystemClock.elapsedRealtime() + 10_000L;
        while (!outputEnded && SystemClock.elapsedRealtime() < deadline) {
            // Interleave input and output. A decoder can hold input until its output buffers are drained.
            if (!inputEnded) {
                int index = decoder.dequeueInputBuffer(5000L);
                if (index >= 0) {
                    if (source.getSampleTrackIndex() < 0) {
                        decoder.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputEnded = true;
                    } else {
                        ByteBuffer input = decoder.getInputBuffer(index);
                        assertNotNull(input);
                        input.clear();
                        int size = source.readSampleData(input, 0);
                        assertEquals(SILENCE.length, size);
                        decoder.queueInputBuffer(index, 0, size, source.getSampleTime(), 0);
                        packets++;
                        source.advance();
                    }
                }
            }

            int index = decoder.dequeueOutputBuffer(info, 5000L);
            if (index < 0) continue; // No data yet, a format change, or a buffer change.
            try {
                // The last nonempty buffer may itself carry EOS. Count it before finishing.
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    ByteBuffer pcm = decoder.getOutputBuffer(index);
                    assertNotNull(pcm);
                    assertTrue(pcm.remaining() >= info.size);
                    MediaFormat raw = decoder.getOutputFormat(index);
                    assertEquals(MediaFormat.MIMETYPE_AUDIO_RAW, raw.getString(MediaFormat.KEY_MIME));
                    assertEquals(44100, raw.getInteger(MediaFormat.KEY_SAMPLE_RATE));
                    int encoding = raw.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? raw.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                    assertTrue(encoding == AudioFormat.ENCODING_PCM_16BIT || encoding == AudioFormat.ENCODING_PCM_FLOAT);
                    int frameBytes = raw.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            * (encoding == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2);
                    assertTrue(frameBytes > 0);
                    assertEquals(0, info.size % frameBytes);
                    samples += info.size / frameBytes;
                }
                outputEnded = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            } finally { decoder.releaseOutputBuffer(index, false); }
        }
        assertEquals(FRAMES, packets);
        assertTrue("No input EOS after the last AAC packet", inputEnded);
        assertTrue("No decoder EOS after " + samples + " PCM frames", outputEnded);
        assertTrue("Decoded audio is too short: " + samples + " PCM frames", samples * 1000L / 44100 > 1500);
    }
}

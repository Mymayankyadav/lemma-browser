// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaPlayer;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.lemma.browser.agent.media.MediaFileCheckKt;
import org.lemma.browser.shell.media.SoundOnly;

/** Play the extracted track, comparing the packets with a synthetic silent signal.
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
            assertPlays(sound.getFile());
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

    private static void assertPlays(File audio) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean error = new AtomicBoolean();
        MediaPlayer player = new MediaPlayer();
        try (FileInputStream input = new FileInputStream(audio)) {
            player.setDataSource(input.getFD());
            player.setOnErrorListener((mp, what, extra) -> {
                error.set(true);
                done.countDown();
                return true;
            });
            player.setOnCompletionListener(mp -> done.countDown());
            player.prepare();
            player.setVolume(0f, 0f);
            assertTrue(player.getDuration() > 1500);
            player.start();
            assertTrue("Silent signal did not finish", done.await(10, TimeUnit.SECONDS));
            assertFalse("Audio decoder failed", error.get());
        } finally { player.release(); }
    }
}

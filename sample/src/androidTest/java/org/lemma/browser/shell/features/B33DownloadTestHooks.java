// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import static junit.framework.Assert.assertFalse;
import static junit.framework.Assert.assertTrue;
import static junit.framework.Assert.fail;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import java.io.File;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;

public final class B33DownloadTestHooks {
    public static void resetNotificationRequest(DownloadController controller) throws ReflectiveOperationException {
        Field asked = DownloadController.class.getDeclaredField("askedNotificationPermission");
        asked.setAccessible(true);
        asked.setBoolean(controller, false);
    }

    public static void enqueueFailedPdf(DownloadController controller, String address, String title) {
        controller.enqueuePagePdf(address, title, new InputStream() {
            @Override public int read() throws IOException { throw new IOException("Synthetic PDF read failure"); }
        }, result -> Unit.INSTANCE);
    }

    public static Uri legacyUri(Context context, String id, File file, String mime) throws IOException {
        return CameraCaptureProvider.Companion.downloadUri(context, id, file, mime, LegacyDownloadFile.identity(file));
    }

    public static void verifyLegacyResume(Context context) throws IOException {
        Path folder = Files.createTempDirectory(context.getCacheDir().toPath(), "b33-legacy-pending");
        DownloadFiles files = new DownloadFiles(context);
        try {
            Path original = Files.createFile(folder.resolve("original.pending"));
            DownloadFiles.Pending intact = files.legacyPending(original.toFile(), "intact.bin", null);
            try (OutputStream stream = intact.output(0)) { stream.write(new byte[] {1, 2}); }
            try (OutputStream stream = intact.output(2)) { stream.write(new byte[] {3, 4}); }
            intact.publish();
            assertTrue(Arrays.equals(new byte[] {1, 2, 3, 4}, Files.readAllBytes(folder.resolve("intact.bin"))));

            for (boolean replace : new boolean[] {false, true}) {
                Path partial = Files.createFile(folder.resolve("lost-" + replace + ".pending"));
                DownloadFiles.Pending pending = files.legacyPending(partial.toFile(), "lost-" + replace + ".bin", null);
                String recordedIdentity;
                try (OutputStream stream = pending.output(0)) {
                    stream.write(new byte[] {1, 2});
                    recordedIdentity = pending.snapshotIdentity();
                }
                Files.move(partial, folder.resolve("moved-" + replace + ".pending"));
                if (replace) Files.write(partial, new byte[] {8, 9});
                try (OutputStream stream = pending.output(2)) {
                    stream.write(new byte[] {3, 4});
                    fail("Resume opened a missing or replaced partial");
                } catch (IOException expected) { }
                try {
                    pending.publish();
                    fail("Publication accepted a missing or replaced partial");
                } catch (IOException expected) { }
                if (replace) assertFalse(LegacyDownloadFile.delete(partial.toFile(), recordedIdentity));
                pending.discard();
                if (replace) assertTrue(Arrays.equals(new byte[] {8, 9}, Files.readAllBytes(partial)));
                else assertFalse(Files.exists(partial));
            }

            Path interrupted = Files.createFile(folder.resolve("interrupted.pending"));
            DownloadFiles.Pending checkpoint = files.legacyPending(interrupted.toFile(), "interrupted.bin", null);
            String recordedIdentity;
            try (OutputStream stream = checkpoint.output(0)) {
                stream.write(new byte[] {1, 2});
                recordedIdentity = checkpoint.snapshotIdentity();
            }
            assertTrue(LegacyDownloadFile.delete(interrupted.toFile(), recordedIdentity));
        } finally {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(folder)) {
                for (Path entry : entries) Files.deleteIfExists(entry);
            }
            Files.deleteIfExists(folder);
        }
    }

    public static void enqueuePdf(DownloadController controller, String address, String title, byte[] bytes) {
        controller.enqueuePagePdf(address, title, new ByteArrayInputStream(bytes), result -> Unit.INSTANCE);
    }

    public static void seedPublishedPdf(File directory, String address, String title, Uri uri, long size,
            boolean linkFailed) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Fixture directory unavailable");
        DownloadRecord record = new DownloadRecord("b33-recovered", title + ".pdf", "application/pdf",
                "fixture.invalid", System.currentTimeMillis(), size, size,
                linkFailed ? DownloadState.FAILED : DownloadState.DOWNLOADING, address, null, uri.toString(),
                true, !linkFailed, null, null, title, linkFailed, false, false);
        new DownloadStore(new File(directory, "lemma-downloads")).add(new DownloadEntry(record));
    }

    public static DownloadController recover(Context base, File directory) throws Exception {
        Context isolated = new ContextWrapper(base) {
            @Override public File getNoBackupFilesDir() { return directory; }
            @Override public File getCacheDir() { return new File(directory, "cache"); }
            @Override public Context getApplicationContext() { return this; }
        };
        Constructor<DownloadController> constructor = DownloadController.class.getDeclaredConstructor(Context.class);
        constructor.setAccessible(true);
        return constructor.newInstance(isolated);
    }

    public static void stop(DownloadController controller) throws Exception {
        Field disk = DownloadController.class.getDeclaredField("disk");
        disk.setAccessible(true);
        ExecutorService executor = (ExecutorService) disk.get(controller);
        executor.shutdown();
        if (!executor.awaitTermination(10, TimeUnit.SECONDS)) throw new IOException("Fixture writer did not finish");
    }
}

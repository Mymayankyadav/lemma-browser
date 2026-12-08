// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import android.content.Context;
import android.content.ContextWrapper;
import android.net.Uri;
import java.io.File;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;

public final class B33DownloadTestHooks {
    public static void enqueueFailedPdf(DownloadController controller, String address, String title) {
        controller.enqueuePagePdf(address, title, new InputStream() {
            @Override public int read() throws IOException { throw new IOException("Synthetic PDF read failure"); }
        }, result -> Unit.INSTANCE);
    }

    public static Uri legacyUri(Context context, String id, File file, String mime) throws IOException {
        return CameraCaptureProvider.Companion.downloadUri(context, id, file, mime, LegacyDownloadFile.identity(file));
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
                true, !linkFailed, null, null, title, linkFailed);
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

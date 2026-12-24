// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import kotlin.LazyKt;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.json.JSONObject;
import org.lemma.browser.shell.R;
import org.lemma.browser.shell.omnibox.BrowserChromePreferences;

/** Real controller, store and copy workers; synthetic responses and a fixture connection only.
 * The cases stay beside the download classes they reach. {@code org.lemma.browser.sample.B69DownloadWifiTest}
 * runs them: a focused device run starts only classes of that package in this app. */
@SuppressWarnings("deprecation")
public abstract class B69DownloadWifiCases extends InstrumentationTestCase {
    public void testOnlySuccessfulExactLengthsBecomeVisibleSizeWords() throws Exception {
        assertEquals(Long.valueOf(340_000L), DownloadSizeKt.downloadSize(new JSONObject().put("ok", true).put("size", 340_000)));
        assertEquals(Long.valueOf(0L), DownloadSizeKt.downloadSize(new JSONObject().put("ok", true).put("size", 0)));
        assertEquals(1_500L, DownloadSizeKt.DOWNLOAD_SIZE_DEADLINE_MILLIS);
        assertNull(DownloadSizeKt.downloadSize(null));
        assertNull(DownloadSizeKt.downloadSize(new JSONObject().put("ok", false).put("size", 340_000)));
        assertNull(DownloadSizeKt.downloadSize(new JSONObject().put("ok", true)));
        for (Object value : new Object[]{-1L, "340000", 3.5, 9_007_199_254_740_992L, JSONObject.NULL}) {
            assertNull(DownloadSizeKt.downloadSize(new JSONObject().put("ok", true).put("size", value)));
        }
    }

    public void test101MBWaitsNowIsPerTransferAndWifiStartsTheOtherFile() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        // The Line look is on only when both switches are. Keep and put back each stored value.
        SharedPreferences looks = context.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE);
        Object lineBefore = looks.getAll().get(BrowserChromePreferences.KEY_LINE_LOOK);
        Object v12Before = looks.getAll().get(BrowserChromePreferences.KEY_V12_LOOK);
        File folder = Files.createTempDirectory(context.getCacheDir().toPath(), "b69-wifi-").toFile();
        DownloadController controller = B33DownloadTestHooks.recover(context, folder);
        Connection connection = installConnection(controller);
        Body first = new Body();
        Body second = new Body();
        try {
            assertTrue(looks.edit().putBoolean(BrowserChromePreferences.KEY_V12_LOOK, true)
                .putBoolean(BrowserChromePreferences.KEY_LINE_LOOK, true).commit());
            assertTrue(new BrowserChromePreferences(context).getLineLook());
            enqueue(controller, "first.bin", first);
            enqueue(controller, "second.bin", second);
            DownloadRecord one = awaitRow(controller, "first.bin", DownloadState.WAITING_WIFI);
            DownloadRecord two = awaitRow(controller, "second.bin", DownloadState.WAITING_WIFI);
            assertTrue(connection.observing.get());
            assertEquals(101_000_000L, one.getTotalBytes().longValue());
            assertEquals(0L, one.getBytesDownloaded());
            assertFalse(first.started.await(100, TimeUnit.MILLISECONDS));
            assertFalse(second.started.await(100, TimeUnit.MILLISECONDS));
            assertEquals("Now", context.getString(R.string.line_download_now));
            assertTrue(context.getString(R.string.line_download_waits_wifi_size,
                android.text.format.Formatter.formatShortFileSize(context, 101_000_000L))
                .startsWith("Waits for Wi-Fi, "));

            controller.now(one.getId());
            assertTrue(first.started.await(5, TimeUnit.SECONDS));
            awaitRow(controller, "first.bin", DownloadState.DOWNLOADING);
            assertFalse(second.started.await(100, TimeUnit.MILLISECONDS));
            awaitRow(controller, "second.bin", DownloadState.WAITING_WIFI);

            connection.unmetered.set(true);
            networkChanged(controller);
            assertTrue(second.started.await(5, TimeUnit.SECONDS));
            awaitRow(controller, "second.bin", DownloadState.DOWNLOADING);

            connection.unmetered.set(false);
            networkChanged(controller);
            awaitRow(controller, "first.bin", DownloadState.DOWNLOADING);
            awaitRow(controller, "second.bin", DownloadState.WAITING_WIFI);
            controller.cancel(one.getId());
            controller.cancel(two.getId());
            assertTrue(first.finished.await(5, TimeUnit.SECONDS));
            assertTrue(second.finished.await(5, TimeUnit.SECONDS));
            assertFalse(connection.observing.get());
        } finally {
            cancelAll(controller, first, second);
            putBack(looks, BrowserChromePreferences.KEY_LINE_LOOK, lineBefore);
            putBack(looks, BrowserChromePreferences.KEY_V12_LOOK, v12Before);
            B33DownloadTestHooks.stop(controller);
            removeFolder(folder);
        }
    }

    public void testPreviousLookDoesNotWaitOrObserveTheConnection() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        BrowserChromePreferences preferences = new BrowserChromePreferences(context);
        boolean before = preferences.getLineLook();
        File folder = Files.createTempDirectory(context.getCacheDir().toPath(), "b69-old-download-").toFile();
        DownloadController controller = B33DownloadTestHooks.recover(context, folder);
        Connection connection = installConnection(controller);
        Body body = new Body();
        try {
            preferences.setLineLook(false);
            enqueue(controller, "previous-look.bin", body);
            assertTrue(body.started.await(5, TimeUnit.SECONDS));
            DownloadRecord row = awaitRow(controller, "previous-look.bin", DownloadState.DOWNLOADING);
            assertFalse(connection.observing.get());
            controller.cancel(row.getId());
            assertTrue(body.finished.await(5, TimeUnit.SECONDS));
        } finally {
            cancelAll(controller, body);
            preferences.setLineLook(before);
            B33DownloadTestHooks.stop(controller);
            removeFolder(folder);
        }
    }

    private static void putBack(SharedPreferences looks, String key, Object value) {
        SharedPreferences.Editor editor = looks.edit();
        if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value); else editor.remove(key);
        editor.commit();
    }

    private static Connection installConnection(DownloadController controller) throws Exception {
        Connection connection = new Connection();
        Field delegate = DownloadController.class.getDeclaredField("network$delegate");
        delegate.setAccessible(true);
        delegate.set(controller, LazyKt.lazy(() -> connection));
        return connection;
    }

    private static void networkChanged(DownloadController controller) throws Exception {
        Field field = DownloadController.class.getDeclaredField("disk");
        field.setAccessible(true);
        Method changed = DownloadController.class.getDeclaredMethod("networkChanged");
        changed.setAccessible(true);
        ((ExecutorService) field.get(controller)).submit(() -> {
            try { changed.invoke(controller); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }).get(5, TimeUnit.SECONDS);
    }

    private static void enqueue(DownloadController controller, String name, Body body) throws Exception {
        String address = "https://fixture.example.invalid/" + name;
        DownloadResponse response = new DownloadResponse(body, name, "application/octet-stream",
            101_000_000L, "fixture.example.invalid", 200, Collections.emptyMap(), address, null, null);
        for (Method method : DownloadController.class.getDeclaredMethods()) {
            if (method.getName().startsWith("enqueue$") && method.getParameterCount() == 6) {
                method.invoke(controller, address, response, false,
                    (Function1<String, Object>) ignored -> null, null,
                    (Function1<Object, Unit>) ignored -> { body.finished.countDown(); return Unit.INSTANCE; });
                return;
            }
        }
        throw new AssertionError("The real download entry point was not found");
    }

    private static DownloadRecord awaitRow(DownloadController controller, String name, DownloadState state)
            throws Exception {
        long until = SystemClock.uptimeMillis() + 5_000;
        do {
            for (DownloadRecord row : controller.records()) {
                if (row.getName().equals(name) && row.getState() == state) return row;
            }
            Thread.sleep(20);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Missing " + name + " in " + state);
    }

    private static void cancelAll(DownloadController controller, Body... bodies) throws Exception {
        for (DownloadRecord row : controller.records()) controller.cancel(row.getId());
        for (Body body : bodies) {
            body.close();
            body.finished.await(5, TimeUnit.SECONDS);
        }
    }

    private static void removeFolder(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) removeFolder(child);
        if (file.exists() && !file.delete()) throw new IOException("Fixture cleanup failed");
    }

    private static final class Connection implements DownloadConnection {
        final AtomicBoolean unmetered = new AtomicBoolean();
        final AtomicBoolean observing = new AtomicBoolean();
        @Override public boolean unmetered() { return unmetered.get(); }
        @Override public void observe(boolean active) { observing.set(active); }
    }

    private static final class Body extends InputStream {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        @Override public int read() throws IOException { return read(new byte[1], 0, 1); }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            started.countDown();
            try { closed.await(15, TimeUnit.SECONDS); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            throw new IOException("Synthetic response closed");
        }
        @Override public void close() { closed.countDown(); }
    }
}

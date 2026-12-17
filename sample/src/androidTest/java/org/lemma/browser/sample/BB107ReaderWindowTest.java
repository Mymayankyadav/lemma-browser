// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import org.json.JSONObject;
import org.lemma.browser.core.ProfileManager;
import org.lemma.browser.shell.pagetools.NarrationCommands;
import org.lemma.browser.shell.pagetools.NarrationNotification;
import org.lemma.browser.shell.pagetools.ReaderRequest;
import org.lemma.browser.shell.pagetools.ReaderStyle;
import org.lemma.browser.shell.pagetools.ReaderWindow;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import kotlin.Unit;

/** The real viewer owns the Gecko session. Only the already-posted port listener is controlled. */
public final class BB107ReaderWindowTest extends InstrumentationTestCase {
    private static final String VIEWER = "about:blank";

    private static final class Peer extends WebExtension.Port {
        private WebExtension.PortDelegate receiver;
        private int styles, closeRequests, localDisconnects;

        Peer(WebExtension extension, GeckoSession session) throws ReflectiveOperationException {
            // The pinned Port test constructor has no sender. Supply the exact viewer identity
            // so the real message delegate performs all its normal acceptance checks.
            var constructor = WebExtension.MessageSender.class.getDeclaredConstructor(
                    WebExtension.class, GeckoSession.class, String.class, int.class, boolean.class);
            constructor.setAccessible(true);
            var identity = constructor.newInstance(extension, session, VIEWER,
                    WebExtension.MessageSender.ENV_TYPE_EXTENSION, true);
            var field = WebExtension.Port.class.getDeclaredField("sender");
            field.setAccessible(true);
            field.set(this, identity);
        }

        @Override public void setDelegate(WebExtension.PortDelegate delegate) { receiver = delegate; }
        @Override public void disconnect() { localDisconnects++; }
        @Override public void postMessage(JSONObject message) {
            if ("style".equals(message.optString("type"))) styles++;
            if ("close-port".equals(message.optString("action"))) closeRequests++;
        }
    }

    public void testQueuedPeerDisconnectPrecedesReaderSessionClose() throws Exception {
        var instrumentation = getInstrumentation();
        var intent = new Intent(instrumentation.getTargetContext(), B31PageToolsHostActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        var activity = instrumentation.startActivitySync(intent);
        try {
            var runtime = onMain(() -> personalRuntime(activity));
            var installed = new CompletableFuture<WebExtension>();
            onMain(() -> runtime.getWebExtensionController().ensureBuiltIn(
                    "resource://android/assets/extensions/lemma-reader/", "reader@lemma.invalid")
                    .accept(installed::complete, installed::completeExceptionally));
            var extension = installed.get(15, TimeUnit.SECONDS);
            var turns = onMain(() -> queueThenClose(activity, runtime, extension));
            for (var turn : turns) turn.get(5, TimeUnit.SECONDS);
        } finally {
            instrumentation.runOnMainSync(activity::finishAndRemoveTask);
        }
    }

    private static List<FutureTask<Void>> queueThenClose(Activity activity, GeckoRuntime runtime,
                                                         WebExtension extension) throws Exception {
        var request = new ReaderRequest(extension, VIEWER, () -> true);
        var silent = new NarrationNotification() {
            @Override public void started(NarrationCommands commands, String title) {}
            @Override public void paused(NarrationCommands commands, String title) {}
            @Override public void clear(NarrationCommands commands) {}
        };
        int[] dismissals = { 0 };
        var window = new ReaderWindow(activity, false, runtime, request, "https://reader.invalid/",
                "Fixture", new ReaderStyle(), null, false, silent, () -> {
                    dismissals[0]++;
                    return Unit.INSTANCE;
                });
        try {
            // A blank document leaves peer delivery under the fixture's control.
            window.show();
            var field = ReaderWindow.class.getDeclaredField("session");
            field.setAccessible(true);
            var session = (GeckoSession) field.get(window);
            assertTrue("Reader failed to open", session.isOpen());
            var peer = new Peer(extension, session);
            var viewer = session.getWebExtensionController().getMessageDelegate(extension, "lemmaReaderView");
            assertNotNull(viewer);
            viewer.onConnect(peer);
            assertNotNull("Viewer did not accept its document port", peer.receiver);
            assertEquals(1, peer.styles);
            var main = new Handler(Looper.getMainLooper());
            var afterReturn = new FutureTask<Void>(() -> {
                assertFalse("Reader must close after Gecko returns", session.isOpen());
                var article = ReaderWindow.class.getDeclaredField("article");
                article.setAccessible(true);
                assertNull("Late message reached a closed Reader", article.get(window));
                assertEquals(1, dismissals[0]);
                assertEquals(1, peer.closeRequests);
                assertEquals(0, peer.localDisconnects);
                return null;
            });
            var posted = new FutureTask<Void>(() -> {
                // Gecko resolves the current delegate at delivery, then shuts down its
                // dispatcher after onDisconnect returns, all in this one main-queue turn.
                assertTrue("Reader closed before delivery", session.isOpen());
                assertNotNull(peer.receiver);
                peer.receiver.onPortMessage(new JSONObject().put("type", "article").put("text", "late"), peer);
                peer.receiver.onDisconnect(peer);
                assertTrue("Reader closed on Gecko's callback stack", session.isOpen());
                assertTrue(main.post(afterReturn));
                return null;
            });
            assertTrue(main.post(posted));
            window.close();
            assertTrue("Reader closed ahead of its queued disconnect", session.isOpen());
            return Arrays.asList(posted, afterReturn);
        } finally {
            // Exercise a second close in the same UI turn before the listener runs.
            window.close();
        }
    }

    private static GeckoRuntime personalRuntime(Activity activity) throws Exception {
        try (var page = new ProfileManager(activity).openPersonal(activity, VIEWER, title -> Unit.INSTANCE)) {
            var getter = GeckoSession.class.getDeclaredMethod("getRuntime");
            getter.setAccessible(true);
            return (GeckoRuntime) getter.invoke(((GeckoView) page.getView()).getSession());
        }
    }

    private <T> T onMain(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        getInstrumentation().runOnMainSync(task);
        return task.get();
    }
}

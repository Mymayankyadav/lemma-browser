// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.os.Handler;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import androidx.core.os.HandlerCompat;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import kotlin.Unit;
import org.lemma.browser.core.BrowserPage;
import org.lemma.browser.core.PersonalRuntimeFixture;
import org.lemma.browser.core.ProfileManager;
import org.lemma.browser.shell.companion.CompanionBrowser;
import org.lemma.browser.shell.marks.B35PageToolsKt;
import org.mozilla.gecko.MultiMap;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtensionController;

@SuppressWarnings("deprecation")
public final class Bf6WindowCleanupTest extends GuardedBrowserFixtureTest {
    public void testCompanionDetachCancelsItsNextPoll() throws Throwable {
        MainActivity activity = getActivity();
        runTestOnUiThread(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            CompanionBrowser companion = (CompanionBrowser) content.getChildAt(0);
            Handler window = companion.getHandler();
            Handler owner = (Handler) field(companion, "handler");
            Runnable poll = (Runnable) field(companion, "poll");
            ViewGroup.LayoutParams layout = companion.getLayoutParams();

            for (int cycle = 0; cycle < 2; cycle++) {
                // Run one real tick and detach in the same UI turn, before its successor can fire.
                poll.run();
                assertTrue(HandlerCompat.hasCallbacks(owner, poll) || HandlerCompat.hasCallbacks(window, poll));
                content.removeView(companion);
                try {
                    assertFalse("Window retained the detached Companion poll", HandlerCompat.hasCallbacks(window, poll));
                    assertFalse("Companion retained a detached poll", HandlerCompat.hasCallbacks(owner, poll));
                } finally {
                    content.addView(companion, 0, layout);
                }
                assertTrue("Reattaching should restart polling", HandlerCompat.hasCallbacks(owner, poll));
            }
        });
    }

    public void testRetiredMarksStopObservingTheOriginalWindow() throws Throwable {
        MainActivity activity = getActivity();
        runTestOnUiThread(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            View viewport = new FrameLayout(activity);
            content.addView(viewport, new FrameLayout.LayoutParams(1, 1));
            ViewTreeObserver window = viewport.getViewTreeObserver();
            int[] draws = {0};
            AutoCloseable registration = B35PageToolsKt.observePageDraws(viewport, () -> {
                draws[0]++;
                return true;
            });
            try {
                window.dispatchOnPreDraw();
                assertEquals(1, draws[0]);
            } finally {
                content.removeView(viewport);
                try {
                    registration.close();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }
            assertTrue(window.isAlive());
            assertNotSame(window, viewport.getViewTreeObserver());
            window.dispatchOnPreDraw();
            assertEquals("Retired page still received a draw from its old window", 1, draws[0]);
        });
    }

    public void testClosedPersonalPagesReleasePendingGeckoPorts() throws Throwable {
        MainActivity activity = getActivity();
        WebExtensionController controller = onMain(() -> PersonalRuntimeFixture.INSTANCE.webExtensionController(activity));
        assertNotNull(onMain(() -> controller.ensureBuiltIn("resource://android/assets/lemma-page-map/",
                "page-map@lemma.invalid")).poll(10_000));
        List<BrowserPage> pages = new ArrayList<>();
        List<GeckoSession> sessions = new ArrayList<>();
        try {
            onMain(() -> {
                ProfileManager profiles = new ProfileManager(activity);
                ViewGroup content = activity.findViewById(android.R.id.content);
                for (int i = 0; i < 2; i++) {
                    BrowserPage page = profiles.openPersonal(activity, "http://127.0.0.1:8765/b9-links.html", title -> Unit.INSTANCE);
                    pages.add(page);
                    GeckoView view = (GeckoView) page.getView();
                    content.addView(view, new FrameLayout.LayoutParams(48, 48));
                    sessions.add(view.getSession());
                }
                return null;
            });
            Set<String> channels = Set.of("lemma.page_map", "lemma.companion");
            awaitPendingChannels(controller, sessions, channels);
            onMain(() -> {
                for (BrowserPage page : pages) page.close();
                for (GeckoSession session : sessions) assertFalse("Close must release the session synchronously", session.isOpen());
                return null;
            });
            awaitPendingChannels(controller, sessions, Set.of());
        } finally {
            onMain(() -> {
                for (BrowserPage page : pages) {
                    page.close();
                    View view = page.getView();
                    if (view.getParent() instanceof ViewGroup parent) parent.removeView(view);
                }
                return null;
            });
        }
    }

    public void testClosedPersonalPageLetsItsOwnerBeCollected() throws Throwable {
        // Gecko keeps a closed session reachable from native code. Before the fix every page's callbacks
        // stayed on it, so each finished MainActivity and its views lived until the process died.
        MainActivity activity = getActivity();
        WeakReference<Object> owner = onMain(() -> {
            Object pageOwner = new Object();
            BrowserPage page = new ProfileManager(activity).openPersonal(activity, "about:blank", title -> {
                pageOwner.hashCode();
                return Unit.INSTANCE;
            });
            ViewGroup content = activity.findViewById(android.R.id.content);
            View view = page.getView();
            content.addView(view, new FrameLayout.LayoutParams(48, 48));
            content.removeView(view);
            page.close();
            return new WeakReference<>(pageOwner);
        });
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        while (owner.get() != null && SystemClock.elapsedRealtime() < deadline) {
            Runtime.getRuntime().gc();
            System.runFinalization();
            SystemClock.sleep(100);
        }
        assertNull("A closed page kept its owner reachable through its Gecko session", owner.get());
    }

    private void awaitPendingChannels(WebExtensionController controller, List<GeckoSession> sessions,
            Set<String> expected) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        List<Set<String>> actual;
        do {
            actual = onMain(() -> {
                Map<?, ?> pending = ((MultiMap<?, ?>) field(controller, "mPendingMessages")).asMap();
                List<Set<String>> bySession = new ArrayList<>();
                for (GeckoSession session : sessions) {
                    Set<String> channels = new HashSet<>();
                    for (Map.Entry<?, ?> entry : pending.entrySet()) {
                        Object key = entry.getKey();
                        // Gecko 145 constructs this key as (native app, extension ID, session).
                        if (field(key, "session") == session && "page-map@lemma.invalid".equals(field(key, "nativeApp"))) {
                            assertFalse("Gecko retained an empty recipient", ((List<?>) entry.getValue()).isEmpty());
                            channels.add((String) field(key, "webExtensionId"));
                        }
                    }
                    bySession.add(channels);
                }
                return bySession;
            });
            if (actual.stream().allMatch(expected::equals)) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Expected " + expected + " for each Personal session, found " + actual);
    }

    private <T> T onMain(Callable<T> call) throws Exception {
        FutureTask<T> task = new FutureTask<>(call);
        getInstrumentation().runOnMainSync(task);
        return task.get();
    }

    private static Object field(Object owner, String name) {
        try {
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }
}

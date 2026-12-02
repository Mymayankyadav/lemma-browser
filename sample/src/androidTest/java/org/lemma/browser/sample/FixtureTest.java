/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Debug;
import android.os.Process;
import android.os.SystemClock;
import android.test.ActivityInstrumentationTestCase2;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.core.BrowserPage;
import org.lemma.browser.core.LookupPrototypeControl;
import org.lemma.browser.core.LookupPrototypeSession;
import org.lemma.browser.core.ProfileManager;

@SuppressWarnings("deprecation")
public class FixtureTest extends ActivityInstrumentationTestCase2<MainActivity> {
    private static final String COOKIES = "http://127.0.0.1:8765/b6/";

    public FixtureTest() {
        super(MainActivity.class);
    }

    public void testGuestReachesReadyFixtureAndGeckoLoadsTitle() throws Exception {
        URL ready = new URL("http://127.0.0.1:8765/ready");
        HttpURLConnection connection = (HttpURLConnection) ready.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try {
            assertEquals(200, connection.getResponseCode());
            try (BufferedReader input = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                assertEquals("lemma-fixture-ready", input.readLine());
                assertNull(input.readLine());
            }
        } finally {
            connection.disconnect();
        }

        MainActivity activity = getActivity();
        AtomicReference<String> title = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 180000;
        do {
            getInstrumentation().runOnMainSync(() -> title.set(activity.getTitle().toString()));
            if ("Lemma browser fixture".equals(title.get())) return;
            SystemClock.sleep(250);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals("Gecko did not load the catalogue", "Lemma browser fixture", title.get());
    }

    public void testB6ContextsKeepSeparateCookies() throws Exception {
        MainActivity activity = getActivity();
        ProfileManager profiles = new ProfileManager(activity, () -> true);
        PageOpener personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        PageOpener privatePage = (url, onTitle) ->
                show(activity, profiles.openPrivate(activity, url, onTitle));
        PageOpener alpha = (url, onTitle) -> profiles.getLookupSessions().open("ai:alpha", url, onTitle);
        PageOpener beta = (url, onTitle) -> profiles.getLookupSessions().open("ai:beta", url, onTitle);
        PageOpener unused = (url, onTitle) -> profiles.getLookupSessions().open("ai:unused", url, onTitle);

        // Keep the seed sessions alive while reading other jars, including Gecko's private jars.
        ArrayDeque<AutoCloseable> seeds = new ArrayDeque<>();
        long coldMs = 0;
        long beforeKiB = 0;
        long personalWithKiB = 0;
        int lookupWithKiB = 0;
        try {
            seeds.push(openAndExpect(personal, "seed-personal", "seeded-personal"));
            verifyCookie(privatePage, "none");
            assertEquals("Lookup started before a request", -1, lookupPid(activity));
            beforeKiB = Debug.getPss();
            long start = SystemClock.elapsedRealtime();
            // The selected page URL crosses into a fresh AI tab. The seeded personal cookie stays put.
            seeds.push(openAndExpect(alpha, "read", "none"));
            coldMs = SystemClock.elapsedRealtime() - start;
            int lookupPid = lookupPid(activity);
            assertTrue("Lookup did not get a separate PID", lookupPid > 0 && lookupPid != Process.myPid());
            personalWithKiB = Debug.getPss();
            lookupWithKiB = activity.getSystemService(ActivityManager.class)
                    .getProcessMemoryInfo(new int[]{lookupPid})[0].getTotalPss();
            seeds.push(openAndExpect(privatePage, "seed-private", "seeded-private"));
            seeds.push(openAndExpect(alpha, "seed-alpha", "seeded-alpha"));
            seeds.push(openAndExpect(beta, "seed-beta", "seeded-beta"));

            verifyCookie(personal, "personal");
            verifyCookie(privatePage, "private");
            verifyCookie(alpha, "alpha");
            verifyCookie(beta, "beta");
            verifyCookie(unused, "none");
            closeOnMain(openAndExpect(personal, "social", "social-allowed"));
            closeOnMain(openUrlAndExpect(alpha, "http://localhost:8765/b6/social-reachable", "social-reachable"));
            closeOnMain(openAndExpect(alpha, "social", "social-blocked"));
        } finally {
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            while (!seeds.isEmpty()) closeOnMain(seeds.pop());
        }
        awaitLookupExit(activity);
        verifyCookie(personal, "personal");
        assertTrue("Gecko did not populate the dedicated profile",
                new File(activity.getNoBackupFilesDir(), "lemma-b6-lookup/prefs.js").isFile());
        Log.i("LemmaB6", "cold_first_title_ms=" + coldMs + " personal_only_pss_kib=" + beforeKiB
                + " personal_with_lookup_pss_kib=" + personalWithKiB
                + " lookup_parent_pss_kib=" + lookupWithKiB + " personal_after_stop_pss_kib=" + Debug.getPss());
    }

    public void testB6LookupRejectsOtherProfiles() {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context, () -> true);
        getInstrumentation().runOnMainSync(() -> {
            for (String id : new String[]{"personal", "private", "ai:", "AI:alpha", "ai:../alpha", " ai:alpha"}) {
                try {
                    profiles.getLookupSessions().open(id, COOKIES + "read", title -> Unit.INSTANCE);
                    fail("Lookup accepted profile " + id);
                } catch (IllegalArgumentException expected) {
                    assertEquals("Expected an ai: profile ID", expected.getMessage());
                }
            }
        });
        assertEquals(-1, lookupPid(context));
    }

    public void testB6DisabledLookupDoesNotBind() {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context);
        AtomicReference<Exception> denied = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            try {
                profiles.getLookupSessions().open("ai:alpha", COOKIES + "read", title -> Unit.INSTANCE).close();
            } catch (IllegalStateException expected) {
                denied.set(expected);
            }
        });
        assertNotNull("Default-off gate allowed a lookup", denied.get());
        assertEquals("Lookup prototype is unavailable", denied.get().getMessage());
        assertEquals(-1, lookupPid(context));
    }

    public void testB6ControlAttachmentTakeBackAndStop() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        AtomicBoolean foregroundAndGuard = new AtomicBoolean(true);
        AtomicBoolean selectionConsent = new AtomicBoolean(false);
        ProfileManager profiles = new ProfileManager(context, foregroundAndGuard::get);
        LinkedBlockingQueue<String> titles = new LinkedBlockingQueue<>();
        AtomicReference<LookupPrototypeSession> selected = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> control = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> selected.set(profiles.getLookupSessions().open(
                "ai:selected", COOKIES + "seed-alpha", title -> {
                    titles.add(title);
                    return Unit.INSTANCE;
                })));
        LookupPrototypeSession session = selected.get();
        LookupPrototypeSession sibling = null;
        try {
            assertEquals("B6:seeded-alpha", titles.poll(75, TimeUnit.SECONDS));
            sibling = (LookupPrototypeSession) openAndExpect(
                    (url, onTitle) -> profiles.getLookupSessions().open("ai:sibling", url, onTitle), "read", "none");
            LookupPrototypeSession other = sibling;
            getInstrumentation().runOnMainSync(() -> control.set(
                    session.attachSyntheticControl(selectionConsent::get)));
            assertNull("An opened AI tab granted implicit control", control.get());
            selectionConsent.set(true);
            getInstrumentation().runOnMainSync(() -> control.set(
                    session.attachSyntheticControl(selectionConsent::get)));
            LookupPrototypeControl granted = control.get();
            assertNotNull(granted);
            AtomicReference<LookupPrototypeControl> competing = new AtomicReference<>();
            getInstrumentation().runOnMainSync(() -> competing.set(other.attachSyntheticControl(() -> true)));
            assertNull("An attachment already selected a different AI tab", competing.get());
            AtomicBoolean accepted = new AtomicBoolean(false);
            getInstrumentation().runOnMainSync(() -> accepted.set(granted.followSyntheticTarget()));
            assertTrue("Explicit attachment could not send the fixture action", accepted.get());
            assertEquals("B6:control-alpha", titles.poll(30, TimeUnit.SECONDS));

            closeOnMain(granted);
            getInstrumentation().runOnMainSync(() -> accepted.set(granted.followSyntheticTarget()));
            assertFalse("Take back left an active control handle", accepted.get());
            assertTrue("Take back should leave the selected tab alive", lookupPid(context) > 0);

            getInstrumentation().runOnMainSync(() -> control.set(session.attachSyntheticControl(selectionConsent::get)));
            assertNotNull("Could not attach to the selected AI tab again", control.get());
            foregroundAndGuard.set(false);
            getInstrumentation().runOnMainSync(() -> accepted.set(control.get().followSyntheticTarget()));
            assertFalse("Revoked foreground/guard permit still allowed control", accepted.get());
            awaitLookupExit(context);
            foregroundAndGuard.set(true);
            AtomicReference<Exception> reopen = new AtomicReference<>();
            getInstrumentation().runOnMainSync(() -> {
                try {
                    profiles.getLookupSessions().open("ai:new", COOKIES + "read", title -> Unit.INSTANCE).close();
                } catch (IllegalStateException expected) {
                    reopen.set(expected);
                }
            });
            assertNotNull("A revoked factory must require a new host grant", reopen.get());
            assertEquals(-1, lookupPid(context));
        } finally {
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            if (sibling != null) closeOnMain(sibling);
            closeOnMain(session);
        }
    }

    private static int lookupPid(Context context) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        var processes = manager.getRunningAppProcesses();
        if (processes != null) {
            for (ActivityManager.RunningAppProcessInfo process : processes) {
                if ((context.getPackageName() + ":lemma_lookup").equals(process.processName)) return process.pid;
            }
        }
        return -1;
    }

    private static void awaitLookupExit(Context context) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        while (lookupPid(context) != -1 && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100);
        }
        assertEquals("Lookup process survived Stop", -1, lookupPid(context));
    }

    private interface PageOpener {
        AutoCloseable open(String url, Function1<String, Unit> onTitle);
    }

    private static BrowserPage show(MainActivity activity, BrowserPage page) {
        activity.setContentView(page.getView());
        return page;
    }

    private void verifyCookie(PageOpener opener, String expected) throws Exception {
        closeOnMain(openAndExpect(opener, "read", expected));
    }

    private AutoCloseable openAndExpect(PageOpener opener, String path, String expected) throws Exception {
        return openUrlAndExpect(opener, COOKIES + path, expected);
    }

    private AutoCloseable openUrlAndExpect(PageOpener opener, String url, String expected) throws Exception {
        AtomicReference<AutoCloseable> page = new AtomicReference<>();
        AtomicReference<String> title = new AtomicReference<>();
        CountDownLatch received = new CountDownLatch(1);
        getInstrumentation().runOnMainSync(() -> page.set(opener.open(url, value -> {
            if (value.startsWith("B6:") && title.compareAndSet(null, value)) received.countDown();
            return Unit.INSTANCE;
        })));
        boolean matches = false;
        try {
            assertTrue("Timed out loading " + url, received.await(75, TimeUnit.SECONDS));
            assertEquals("B6:" + expected, title.get());
            matches = true;
            return page.get();
        } finally {
            if (!matches) closeOnMain(page.get());
        }
    }

    private void closeOnMain(AutoCloseable page) {
        getInstrumentation().runOnMainSync(() -> {
            try {
                page.close();
            } catch (Exception failure) {
                throw new AssertionError("Could not close the fixture session", failure);
            }
        });
    }
}

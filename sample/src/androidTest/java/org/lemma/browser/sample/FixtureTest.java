/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample;

import android.os.SystemClock;
import android.test.ActivityInstrumentationTestCase2;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.core.BrowserPage;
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
        ProfileManager profiles = new ProfileManager(activity);
        PageOpener personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        PageOpener privatePage = (url, onTitle) ->
                show(activity, profiles.openPrivate(activity, url, onTitle));
        PageOpener alpha = (url, onTitle) -> profiles.getLookupSessions().open("ai:alpha", url, onTitle);
        PageOpener beta = (url, onTitle) -> profiles.getLookupSessions().open("ai:beta", url, onTitle);
        PageOpener unused = (url, onTitle) -> profiles.getLookupSessions().open("ai:unused", url, onTitle);

        // Keep the seed sessions alive while reading other jars, including Gecko's private jars.
        ArrayDeque<AutoCloseable> seeds = new ArrayDeque<>();
        try {
            seeds.push(openAndExpect(personal, "seed-personal", "seeded-personal"));
            verifyCookie(privatePage, "none");
            verifyCookie(alpha, "none");
            seeds.push(openAndExpect(privatePage, "seed-private", "seeded-private"));
            seeds.push(openAndExpect(alpha, "seed-alpha", "seeded-alpha"));
            seeds.push(openAndExpect(beta, "seed-beta", "seeded-beta"));

            verifyCookie(personal, "personal");
            verifyCookie(privatePage, "private");
            verifyCookie(alpha, "alpha");
            verifyCookie(beta, "beta");
            verifyCookie(unused, "none");
        } finally {
            while (!seeds.isEmpty()) closeOnMain(seeds.pop());
        }
    }

    public void testB6LookupRejectsOtherProfiles() {
        ProfileManager profiles = new ProfileManager(getInstrumentation().getTargetContext());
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
        AtomicReference<AutoCloseable> page = new AtomicReference<>();
        AtomicReference<String> title = new AtomicReference<>();
        CountDownLatch received = new CountDownLatch(1);
        getInstrumentation().runOnMainSync(() -> page.set(opener.open(COOKIES + path, value -> {
            if (value.startsWith("B6:") && title.compareAndSet(null, value)) received.countDown();
            return Unit.INSTANCE;
        })));
        boolean matches = false;
        try {
            assertTrue("Timed out loading " + path, received.await(75, TimeUnit.SECONDS));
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

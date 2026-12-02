/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Debug;
import android.os.ParcelFileDescriptor;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.core.BrowserPage;
import org.lemma.browser.core.LookupPrototypeControl;
import org.lemma.browser.core.LookupPrototypeLifecycleFixture;
import org.lemma.browser.core.LookupPrototypeOpenResult;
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
        PageOpener<BrowserPage> personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        PageOpener<BrowserPage> privatePage = (url, onTitle) ->
                show(activity, profiles.openPrivate(activity, url, onTitle));
        var alpha = lookupOpener(profiles, "ai:alpha");
        var beta = lookupOpener(profiles, "ai:beta");
        var unused = lookupOpener(profiles, "ai:unused");

        // Keep the seed sessions alive while reading other jars, including Gecko's private jars.
        ArrayDeque<AutoCloseable> seeds = new ArrayDeque<>();
        long coldMs = 0;
        long warmMs = 0;
        long beforeKiB = 0;
        long personalWithKiB = 0;
        int lookupWithKiB = 0;
        int firstLookupPid = -1;
        String packageBefore = "unavailable";
        String packageWith = "unavailable";
        try {
            seeds.push(openAndExpect(personal, "seed-personal", "seeded-personal"));
            verifyCookie(privatePage, "none");
            assertEquals("Lookup started before a request", -1, lookupPid(activity));
            beforeKiB = Debug.getPss();
            packageBefore = packagePss(activity);
            long start = SystemClock.elapsedRealtime();
            // The selected page URL crosses into a fresh AI tab. The seeded personal cookie stays put.
            seeds.push(openAndExpect(alpha, "read", "none"));
            coldMs = SystemClock.elapsedRealtime() - start;
            firstLookupPid = lookupPid(activity);
            assertTrue("Lookup did not get a separate PID", firstLookupPid > 0 && firstLookupPid != Process.myPid());
            start = SystemClock.elapsedRealtime();
            verifyCookie(alpha, "none");
            warmMs = SystemClock.elapsedRealtime() - start;
            personalWithKiB = Debug.getPss();
            lookupWithKiB = lookupPss(activity, firstLookupPid);
            packageWith = packagePss(activity);
            seeds.push(openAndExpect(privatePage, "seed-private", "seeded-private"));
            seeds.push(openAndExpect(alpha, "seed-alpha", "seeded-alpha"));
            seeds.push(openAndExpect(beta, "seed-beta", "seeded-beta"));

            verifyCookie(personal, "personal");
            verifyCookie(privatePage, "private");
            verifyCookie(alpha, "alpha");
            verifyCookie(beta, "beta");
            verifyCookie(unused, "none");
            seeds.push(openAndExpect(personal, "social", "social-allowed"));
            closeOnMain(openUrlAndExpect(alpha, "http://localhost:8765/b6/social", "social-allowed"));
            closeOnMain(openAndExpect(alpha, "social", "social-blocked-by-gecko"));
            Log.i("LemmaB6", "tracking=personal_standard_allowed strict_first_party_allowed"
                    + " strict_third_party_BLOCKED_SOCIALTRACKING_CONTENT");
        } finally {
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            while (!seeds.isEmpty()) closeOnMain(seeds.pop());
            awaitLookupExit(activity);
        }
        verifyCookie(personal, "personal");
        long afterKiB = Debug.getPss();
        String packageAfter = packagePss(activity);
        File lookupStore = new File(activity.getNoBackupFilesDir(), "lemma-b6-lookup");
        assertTrue("Gecko did not populate the dedicated profile",
                new File(lookupStore, "prefs.js").isFile() || new File(lookupStore, "compatibility.ini").isFile());
        ProfileManager restarted = new ProfileManager(activity, () -> true);
        try {
            AutoCloseable fresh = openAndExpect(lookupOpener(restarted, "ai:alpha"), "read", "none");
            try {
                assertTrue("Expected a new lookup parent after Stop",
                        lookupPid(activity) > 0 && lookupPid(activity) != firstLookupPid);
                verifyCookie(personal, "personal");
            } finally {
                closeOnMain(fresh);
            }
        } finally {
            getInstrumentation().runOnMainSync(restarted::stopLookupPrototype);
            awaitLookupExit(activity);
        }
        Log.i("LemmaB6", "sdk=" + Build.VERSION.SDK_INT + " abi=" + Build.SUPPORTED_ABIS[0] + " build=debug"
                + " cold_first_title_ms=" + coldMs + " warm_first_title_ms=" + warmMs
                + " personal_only_pss_kib=" + beforeKiB
                + " personal_with_lookup_pss_kib=" + personalWithKiB
                + " lookup_parent_pss_kib=" + lookupWithKiB + " personal_after_stop_pss_kib=" + afterKiB
                + " package_before=" + packageBefore + " package_with=" + packageWith
                + " package_after=" + packageAfter);
    }

    public void testB6LookupRejectsOtherProfiles() {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context, () -> true);
        getInstrumentation().runOnMainSync(() -> {
            for (String id : new String[]{"personal", "private", "ai:", "AI:alpha", "ai:../alpha", " ai:alpha"}) {
                try {
                    profiles.getLookupSessions().open(id, COOKIES + "read", result -> {}, title -> Unit.INSTANCE);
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
                profiles.getLookupSessions().open(
                        "ai:alpha", COOKIES + "read", result -> {}, title -> Unit.INSTANCE).close();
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
        getInstrumentation().runOnMainSync(() -> selected.set(lookupOpener(profiles, "ai:selected").open(
                COOKIES + "seed-alpha", title -> {
                    titles.add(title);
                    return Unit.INSTANCE;
                })));
        LookupPrototypeSession session = selected.get();
        LookupPrototypeSession sibling = null;
        try {
            assertEquals("B6:seeded-alpha", titles.poll(75, TimeUnit.SECONDS));
            sibling = openAndExpect(lookupOpener(profiles, "ai:sibling"), "read", "none");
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
                    profiles.getLookupSessions().open(
                            "ai:new", COOKIES + "read", result -> {}, title -> Unit.INSTANCE).close();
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
            awaitLookupExit(context);
        }
    }

    public void testB6OpenRejectsAtCapacityAndReusesSlot() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context, () -> true);
        ArrayDeque<LookupPrototypeSession> tabs = new ArrayDeque<>();
        LinkedBlockingQueue<LookupPrototypeOpenResult> results = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<String> titles = new LinkedBlockingQueue<>();
        AtomicReference<LookupPrototypeControl> premature = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> afterRejection = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> recovered = new AtomicReference<>();
        AtomicReference<LookupPrototypeSession> candidate = new AtomicReference<>();
        AtomicBoolean followed = new AtomicBoolean();
        try {
            for (int i = 0; i < 6; i++) {
                tabs.push(openAndExpect(lookupOpener(profiles, "ai:slot-" + i), "read", "none"));
            }
            int openPid = lookupPid(context);
            assertTrue("The lookup process did not start", openPid > 0);
            getInstrumentation().runOnMainSync(() -> {
                LookupPrototypeSession pending = profiles.getLookupSessions().open(
                        "ai:recovery", COOKIES + "read", results::add, title -> {
                            titles.add(title);
                            return Unit.INSTANCE;
                        });
                candidate.set(pending);
                premature.set(pending.attachSyntheticControl(() -> true));
            });
            assertNull("A pending open granted control", premature.get());
            assertEquals(LookupPrototypeOpenResult.AT_CAPACITY, results.poll(35, TimeUnit.SECONDS));
            LookupPrototypeSession rejected = candidate.get();
            getInstrumentation().runOnMainSync(() -> afterRejection.set(rejected.attachSyntheticControl(() -> true)));
            assertNull("A rejected tab granted control", afterRejection.get());

            closeOnMain(tabs.pop());
            getInstrumentation().runOnMainSync(() -> candidate.set(profiles.getLookupSessions().open(
                    "ai:recovery", COOKIES + "read", results::add, title -> {
                        titles.add(title);
                        return Unit.INSTANCE;
                    })));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(35, TimeUnit.SECONDS));
            assertEquals("B6:none", titles.poll(30, TimeUnit.SECONDS));
            assertEquals("Recovery should reuse the running lookup process", openPid, lookupPid(context));
            getInstrumentation().runOnMainSync(() -> {
                LookupPrototypeControl control = candidate.get().attachSyntheticControl(() -> true);
                recovered.set(control);
                if (control != null) followed.set(control.followSyntheticTarget());
            });
            assertNotNull("The confirmed tab could not be attached", recovered.get());
            assertTrue("The confirmed tab did not accept the fixture action", followed.get());
            assertEquals("B6:control-none", titles.poll(30, TimeUnit.SECONDS));
            getInstrumentation().runOnMainSync(() -> profiles.getLookupSessions().open(
                    "ai:cancelled", COOKIES + "read", results::add, title -> {
                        titles.add(title);
                        return Unit.INSTANCE;
                    }).close());
            assertEquals(LookupPrototypeOpenResult.CANCELLED, results.poll(5, TimeUnit.SECONDS));
        } finally {
            // Stop before explicitly closing the remaining handles. A leaked rejection binding would keep the PID alive.
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            awaitLookupExit(context);
        }
        assertTrue("A tab delivered a duplicate terminal result", results.isEmpty());
        assertTrue("An unexpected fixture title was delivered", titles.isEmpty());
        Log.i("LemmaB6", "open_capacity=6 rejected=AT_CAPACITY recovered=OPENED same_process=true cancelled=CANCELLED");
    }

    public void testB6GeckoLifecycleRetiresTabAndReusesSlot() throws Exception {
        var fixture = new LookupPrototypeLifecycleFixture(getInstrumentation().getTargetContext());
        var profiles = new ProfileManager(fixture, () -> true);
        var results = new LinkedBlockingQueue<LookupPrototypeOpenResult>();
        var bindingCount = new AtomicReference<Integer>();
        try {
            var pending = openLifecycleFixture(profiles, "ai:pending", results);
            getInstrumentation().runOnMainSync(() -> {
                fixture.reportKill("ai:pending");
                fixture.reportCrash("ai:pending");
                fixture.reportPageStart("ai:pending");
            });
            assertEquals(LookupPrototypeOpenResult.UNAVAILABLE, results.poll(5, TimeUnit.SECONDS));
            var attachment = new AtomicReference<LookupPrototypeControl>();
            getInstrumentation().runOnMainSync(() -> {
                attachment.set(pending.attachSyntheticControl(() -> true));
                bindingCount.set(fixture.bindingCount());
            });
            assertNull("A retired pending tab granted control", attachment.get());
            assertEquals(0, bindingCount.get().intValue());
            assertTrue("Pending retirement delivered more than one terminal result", results.isEmpty());

            var selected = openLifecycleFixture(profiles, "ai:selected", results);
            getInstrumentation().runOnMainSync(() -> fixture.reportPageStart("ai:selected"));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            for (int i = 0; i < 5; i++) {
                String profile = "ai:held-" + i;
                openLifecycleFixture(profiles, profile, results);
                getInstrumentation().runOnMainSync(() -> fixture.reportPageStart(profile));
                assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            }
            openLifecycleFixture(profiles, "ai:overflow", results);
            assertEquals(LookupPrototypeOpenResult.AT_CAPACITY, results.poll(5, TimeUnit.SECONDS));

            getInstrumentation().runOnMainSync(() -> attachment.set(selected.attachSyntheticControl(() -> true)));
            var oldControl = attachment.get();
            assertNotNull(oldControl);
            getInstrumentation().runOnMainSync(() -> {
                fixture.reportCrash("ai:selected");
                fixture.reportKill("ai:selected");
            });
            getInstrumentation().waitForIdleSync();
            var oldFollow = new AtomicBoolean(true);
            getInstrumentation().runOnMainSync(() -> {
                oldFollow.set(oldControl.followSyntheticTarget());
                attachment.set(selected.attachSyntheticControl(() -> true));
                bindingCount.set(fixture.bindingCount());
            });
            assertFalse("A retired tab's attachment could still follow", oldFollow.get());
            assertNull("A retired confirmed tab granted control again", attachment.get());
            assertEquals(5, bindingCount.get().intValue());
            assertTrue("Confirmed retirement delivered a second open result", results.isEmpty());

            var replacement = openLifecycleFixture(profiles, "ai:replacement", results);
            getInstrumentation().runOnMainSync(() -> fixture.reportPageStart("ai:replacement"));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            getInstrumentation().runOnMainSync(() -> attachment.set(replacement.attachSyntheticControl(() -> true)));
            assertNotNull("The replacement could not take the freed attachment and slot", attachment.get());
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                profiles.stopLookupPrototype();
                bindingCount.set(fixture.bindingCount());
            });
        }
        assertEquals(0, bindingCount.get().intValue());
        assertTrue("Stop delivered another open result", results.isEmpty());
        Log.i("LemmaB6", "lifecycle_callbacks=pending_kill confirmed_crash duplicate_ignored slot_reused");
    }

    private LookupPrototypeSession openLifecycleFixture(ProfileManager profiles, String profile,
            LinkedBlockingQueue<LookupPrototypeOpenResult> results) {
        var session = new AtomicReference<LookupPrototypeSession>();
        getInstrumentation().runOnMainSync(() -> session.set(profiles.getLookupSessions().open(
                profile, COOKIES + "read", results::add, title -> Unit.INSTANCE)));
        getInstrumentation().waitForIdleSync();
        return session.get();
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

    private String packagePss(Context context) {
        Pattern heading = Pattern.compile("^\\*\\* MEMINFO in pid \\d+ \\[([^\\]]+)\\]");
        Pattern total = Pattern.compile("TOTAL PSS:\\s*(\\d+)");
        String packageName = context.getPackageName();
        long kib = 0;
        int measured = 0;
        boolean ownProcess = false;
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(getInstrumentation().getUiAutomation()
                        .executeShellCommand("dumpsys -t 4 meminfo " + packageName)), StandardCharsets.UTF_8))) {
            for (int i = 0; i < 2000; i++) {
                String line = input.readLine();
                if (line == null) break;
                Matcher process = heading.matcher(line);
                if (process.find()) {
                    String name = process.group(1);
                    ownProcess = name.equals(packageName) || name.startsWith(packageName + ":");
                }
                Matcher pss = total.matcher(line);
                if (ownProcess && pss.find()) {
                    kib += Long.parseLong(pss.group(1));
                    measured++;
                    ownProcess = false;
                }
            }
        } catch (Exception unavailable) {
            return "unavailable";
        }
        return measured == 0 ? "unavailable" : kib + "KiB/" + measured + "processes";
    }

    private static int lookupPss(Context context, int pid) {
        try {
            var info = context.getSystemService(ActivityManager.class).getProcessMemoryInfo(new int[]{pid});
            return info.length == 0 ? -1 : info[0].getTotalPss();
        } catch (SecurityException unavailable) {
            return -1;
        }
    }

    private static void awaitLookupExit(Context context) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        while (lookupPid(context) != -1 && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100);
        }
        assertEquals("Lookup process survived Stop", -1, lookupPid(context));
    }

    private interface PageOpener<T extends AutoCloseable> {
        T open(String url, Function1<String, Unit> onTitle);
    }

    private static PageOpener<LookupPrototypeSession> lookupOpener(ProfileManager profiles, String profile) {
        return (url, onTitle) -> profiles.getLookupSessions().open(profile, url, result -> {
            if (result != LookupPrototypeOpenResult.OPENED) onTitle.invoke("B6:open-" + result);
        }, onTitle);
    }

    private static BrowserPage show(MainActivity activity, BrowserPage page) {
        activity.setContentView(page.getView());
        return page;
    }

    private void verifyCookie(PageOpener<?> opener, String expected) throws Exception {
        closeOnMain(openAndExpect(opener, "read", expected));
    }

    private <T extends AutoCloseable> T openAndExpect(PageOpener<T> opener, String path, String expected)
            throws Exception {
        return openUrlAndExpect(opener, COOKIES + path, expected);
    }

    private <T extends AutoCloseable> T openUrlAndExpect(PageOpener<T> opener, String url, String expected)
            throws Exception {
        AtomicReference<T> page = new AtomicReference<>();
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

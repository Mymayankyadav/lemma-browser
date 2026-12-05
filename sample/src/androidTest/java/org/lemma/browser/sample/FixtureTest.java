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
import java.util.concurrent.atomic.AtomicReference;

@SuppressWarnings("deprecation")
public class FixtureTest extends ActivityInstrumentationTestCase2<MainActivity> {
    public FixtureTest() {
        super(MainActivity.class);
    }

    public void testB1PassiveLifecycleFixture() {
        B1LifecycleFixture.run(getActivity(), getInstrumentation());
    }

    public void testB1LockedScreenObservationRequiresDisplayOff() {
        B1RegressionFixtures.checkLockedScreenObservation();
    }

    public void testB1LockedWindowDeadlinesAndProgress() {
        B1LockWindowFixtures.checkObservation();
    }

    public void testB1OwnTaskRefusalAndStop() {
        B1RegressionFixtures.checkTaskOutcomes(getInstrumentation());
    }

    public void testB1VanishedOwnedTaskLookupAndReturn() {
        B1RegressionFixtures.checkVanishedTask(getInstrumentation());
    }

    public void testB1StopClosesAnIncompleteLoopbackRequest() {
        B1RegressionFixtures.checkIncompleteRequest();
    }

    public void testB3OwnedViewInput() {
        B3InputFixture.run(getActivity(), getInstrumentation());
    }

    public void testB3OwnerProbeOnLoopback() {
        B3OwnerProbe.verifyFixture(getActivity(), getInstrumentation());
    }

    public void testBf2TrustedStepsAndOwnerPause() {
        Bf2DriveFixture.run(getActivity(), getInstrumentation());
    }

    public void testBf2HeldGeckoRequestApprovals() {
        Bf2HeldRequestFixture.run(getActivity(), getInstrumentation());
    }

    public void testBf2WarmPaperApprovalScreenshotAndTalkBack() {
        Bf2ApprovalFixture.screenshot(getActivity(), getInstrumentation(), false);
    }

    public void testBf2WarmGraphiteApprovalScreenshotAndTalkBack() {
        Bf2ApprovalFixture.screenshot(getActivity(), getInstrumentation(), true);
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
}

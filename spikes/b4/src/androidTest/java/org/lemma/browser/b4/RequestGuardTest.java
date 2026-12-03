// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import android.os.SystemClock;
import android.test.ActivityInstrumentationTestCase2;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.json.JSONObject;

@SuppressWarnings("deprecation")
public final class RequestGuardTest extends ActivityInstrumentationTestCase2<GuardActivity> {
    public RequestGuardTest() {
        super(GuardActivity.class);
    }

    public void testOwnedFixtureRequestsAndNavigation() throws Exception {
        GuardActivity activity = getActivity();
        await(activity::ready, "built-in background registration", 60_000);
        JSONObject before = stats();
        int page = before.getInt("page");
        int worker = before.getInt("worker");
        int protectedCount = before.getInt("protected");

        open(activity, "page");
        GuardActivity.Pending first = request(activity);
        assertEquals("page", first.target);
        assertEquals(NavigationPolicy.FIXTURE_ORIGIN, first.origin);
        assertEquals("tab", first.source);
        SystemClock.sleep(40);
        assertEquals("HTTP origin must not see the pending write", page, stats().getInt("page"));
        long releasedAt = SystemClock.elapsedRealtime();
        assertTrue(onUi(() -> activity.decide(first.id, true)));
        title(activity, "b4:page:accepted");
        long receivedAtPage = SystemClock.elapsedRealtime();
        assertEquals(page + 1, stats().getInt("page"));
        Log.i("LemmaB4Fixture", "hold-to-approval-ms=" + (releasedAt - first.receivedAt)
                + " approval-to-page-ms=" + (receivedAtPage - releasedAt)
                + " native-request-to-page-ms=" + (receivedAtPage - first.receivedAt));

        open(activity, "refuse");
        GuardActivity.Pending refused = request(activity);
        assertTrue(onUi(() -> activity.decide(refused.id, false)));
        title(activity, "b4:refuse:refused");
        assertEquals(page + 1, stats().getInt("page"));

        open(activity, "expire");
        GuardActivity.Pending expired = request(activity);
        title(activity, "b4:expire:refused");
        assertFalse(onUi(() -> activity.decide(expired.id, true)));
        Log.i("LemmaB4Fixture", "timeout-to-refused-page-ms=" + (SystemClock.elapsedRealtime() - expired.receivedAt));
        assertEquals(page + 1, stats().getInt("page"));

        int requests = onUi(activity::receivedCount);
        for (String scenario : new String[] {"protected", "protected-host"}) {
            open(activity, scenario);
            title(activity, "b4:" + scenario + ":refused");
            assertEquals(requests, (int) onUi(activity::receivedCount));
            assertEquals(protectedCount, stats().getInt("protected"));
        }

        open(activity, "worker");
        GuardActivity.Pending fromWorker = request(activity);
        assertEquals("worker-fixture", fromWorker.target);
        assertEquals(NavigationPolicy.FIXTURE_ORIGIN, fromWorker.origin);
        assertTrue("tab".equals(fromWorker.source) || "origin-only".equals(fromWorker.source));
        assertEquals(worker, stats().getInt("worker"));
        assertTrue(onUi(() -> activity.decide(fromWorker.id, true)));
        title(activity, "b4:worker:accepted");
        assertEquals(worker + 1, stats().getInt("worker"));
        Log.i("LemmaB4Fixture", "worker source=" + fromWorker.source + " origin=" + fromWorker.origin);

        for (String scheme : new String[] {"upi", "intent"}) {
            open(activity, scheme);
            await(() -> scheme.equals(activity.lastDeniedScheme()), scheme + " navigation denial", 5_000);
        }
    }

    private void open(GuardActivity activity, String scenario) {
        getInstrumentation().runOnMainSync(() -> activity.openFixture(scenario));
    }

    private GuardActivity.Pending request(GuardActivity activity) {
        await(() -> activity.pending() != null, "native decision request", 8_000);
        GuardActivity.Pending pending = onUi(activity::pending);
        assertNotNull(pending);
        return pending;
    }

    private void title(GuardActivity activity, String expected) {
        await(() -> expected.contentEquals(activity.getTitle()), expected, 8_000);
    }

    private void await(Supplier<Boolean> condition, String description, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        do {
            if (onUi(condition)) return;
            SystemClock.sleep(15);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Timed out waiting for " + description);
    }

    private <T> T onUi(Supplier<T> operation) {
        AtomicReference<T> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> result.set(operation.get()));
        return result.get();
    }

    private JSONObject stats() throws Exception {
        HttpURLConnection connection = (HttpURLConnection)
                new URL(NavigationPolicy.FIXTURE_ORIGIN + "/stats").openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(2_000);
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[256];
            for (int size; (size = input.read(buffer)) != -1; ) data.write(buffer, 0, size);
            return new JSONObject(data.toString("UTF-8"));
        } finally {
            connection.disconnect();
        }
    }
}

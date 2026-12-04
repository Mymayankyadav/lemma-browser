// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import android.content.Intent;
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
        awaitStartPage(activity, 60_000);
        JSONObject before = stats();
        int page = before.getInt("page");
        int worker = before.getInt("worker");
        assertNoProtectedReceipts(before);

        open(activity, "page");
        GuardActivity.Pending first = request(activity);
        assertEquals("POST", first.method);
        assertEquals("page", first.target);
        assertEquals(NavigationPolicy.FIXTURE_ORIGIN, first.origin);
        assertEquals(first.origin, first.tabOrigin);
        assertEquals("tab", first.source);
        SystemClock.sleep(40);
        assertEquals("HTTP origin must not see the pending write", page, stats().getInt("page"));
        assertFalse(onUi(() -> activity.decide("wrong-id", true)));
        assertTrue(onUi(() -> activity.decide(first.id, true)));
        title(activity, "b4:page:accepted");
        long receivedAtPage = SystemClock.elapsedRealtime();
        assertEquals(page + 1, stats().getInt("page"));
        await(() -> first.bridgeRoundTripMs >= 0, "matching native message round-trip measurement", 8_000);
        int bridgeRoundTripMs = onUi(() -> first.bridgeRoundTripMs);
        assertTrue("The held POST must record a positive round-trip", bridgeRoundTripMs > 0);
        long approvedAt = onUi(() -> first.approvedAt);
        Log.i("LemmaB4Fixture", "native-bridge-round-trip-ms=" + bridgeRoundTripMs
                + " hold-to-approval-ms=" + (approvedAt - first.receivedAt)
                + " approval-to-page-ms=" + (receivedAtPage - approvedAt)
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

        assertProtectedDestinations(activity);

        open(activity, "worker");
        GuardActivity.Pending fromWorker = request(activity);
        assertEquals("POST", fromWorker.method);
        assertEquals("worker-fixture", fromWorker.target);
        assertEquals(NavigationPolicy.FIXTURE_ORIGIN, fromWorker.origin);
        assertEquals(fromWorker.origin, fromWorker.tabOrigin);
        assertEquals("service-worker", fromWorker.source);
        assertEquals(worker, stats().getInt("worker"));
        assertTrue(onUi(() -> activity.decide(fromWorker.id, true)));
        title(activity, "b4:worker:accepted");
        assertEquals(worker + 1, stats().getInt("worker"));
        Log.i("LemmaB4Fixture", "worker source=" + fromWorker.source + " initiating-origin="
                + fromWorker.origin + " tab-origin=" + fromWorker.tabOrigin);

        int requests = onUi(activity::receivedCount);
        open(activity, "worker-unattributed");
        title(activity, "b4:worker-unattributed:refused");
        assertEquals(1, (int) onUi(activity::unattributedWorkerBlocks));
        assertEquals(requests, (int) onUi(activity::receivedCount));
        assertEquals(worker + 1, stats().getInt("worker"));
        Log.i("LemmaB4Fixture", "worker-unattributed=native-denied-without-receipt");

        for (String scheme : new String[] {"upi", "intent"}) {
            open(activity, scheme);
            title(activity, "b4:" + scheme + ":ready");
            await(() -> scheme.equals(activity.lastDeniedScheme()), scheme + " navigation denial", 5_000);
            assertEquals("/fixture/" + scheme, onUi(activity::committedFixturePath));
            Log.i("LemmaB4Fixture", scheme + "=delegate-denied");
        }
    }

    public void testWarmReopenKeepsOwnedFixtureGuarded() throws Exception {
        GuardActivity first = getActivity();
        awaitStartPage(first, 60_000);
        JSONObject counts = stats();
        int page = counts.getInt("page");
        int worker = counts.getInt("worker");

        open(first, "worker");
        GuardActivity.Pending retiring = request(first);
        assertEquals("service-worker", retiring.source);
        String retiringGeneration = onUi(first::readyGeneration);
        assertTrue("Navigation must revoke the pending worker before the next page opens", onUi(() -> {
            if (first.pending() != retiring) return false;
            first.openFixture("refuse");
            return !first.ready() && first.pending() == null && !first.decide(retiring.id, true);
        }));

        GuardActivity.Pending closing = request(first);
        assertEquals("page", closing.target);
        String firstGeneration = onUi(first::readyGeneration);
        assertFalse(retiringGeneration.equals(firstGeneration));
        assertFalse(onUi(() -> first.decide(retiring.id, true)));
        assertTrue("The fixture must close with the replacement request pending", onUi(() -> {
            boolean wasPending = first.pending() == closing;
            first.finish();
            return wasPending;
        }));
        await(first::closed, "first fixture host destruction", 8_000);
        assertFalse(onUi(first::ready));
        assertFalse(onUi(() -> first.decide(closing.id, true)));
        JSONObject afterClose = stats();
        assertEquals(page, afterClose.getInt("page"));
        assertEquals(worker, afterClose.getInt("worker"));
        Log.i("LemmaB4Fixture", "navigation=revoked-worker-without-receipt");

        Intent launch = new Intent(getInstrumentation().getTargetContext(), GuardActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        GuardActivity reopened = (GuardActivity) getInstrumentation().startActivitySync(launch);
        try {
            assertNotSame(first, reopened);
            awaitStartPage(reopened, 8_000);
            assertFalse(firstGeneration.equals(onUi(reopened::readyGeneration)));
            open(reopened, "refuse");
            GuardActivity.Pending write = request(reopened);
            assertEquals(page, stats().getInt("page"));
            assertTrue(onUi(() -> reopened.decide(write.id, false)));
            title(reopened, "b4:refuse:refused");
            JSONObject after = stats();
            assertEquals("Warm reopen must not release a refused write", page, after.getInt("page"));
            assertEquals("The retired document's worker must have no receipt", worker, after.getInt("worker"));
            assertNoProtectedReceipts(after);
            Log.i("LemmaB4Fixture", "warm-reopen=refused-without-receipt");
        } finally {
            getInstrumentation().runOnMainSync(reopened::finish);
            await(reopened::closed, "reopened fixture host destruction", 8_000);
        }
    }

    private void assertProtectedDestinations(GuardActivity activity) throws Exception {
        int requests = onUi(activity::receivedCount);
        open(activity, "protected");
        title(activity, "b4:protected:refused");
        await(() -> activity.protectedPathBlocks() == 1, "protected path request-listener denial", 8_000);
        assertEquals(requests, (int) onUi(activity::receivedCount));
        assertNoProtectedReceipts(stats());
        Log.i("LemmaB4Fixture", "protected=listener-denied-without-receipt");

        open(activity, "protected-host");
        title(activity, "b4:protected-host:refused");
        await(() -> activity.protectedCheckoutBlocks() == 1 && activity.protectedPaymentsBlocks() == 1,
                "checkout and payments gateway request-listener denials", 8_000);
        assertEquals(requests, (int) onUi(activity::receivedCount));
        assertNoProtectedReceipts(stats());
        Log.i("LemmaB4Fixture", "protected-host=checkout-and-payments-denied-without-receipt");
    }

    private static void assertNoProtectedReceipts(JSONObject stats) throws Exception {
        assertEquals("Protected path received a write", 0, stats.getInt("protectedPath"));
        assertEquals("Protected host received a write", 0, stats.getInt("protectedHost"));
    }

    private void open(GuardActivity activity, String scenario) {
        getInstrumentation().runOnMainSync(() -> activity.openFixture(scenario));
    }

    private GuardActivity.Pending request(GuardActivity activity) {
        AtomicReference<GuardActivity.Pending> observed = new AtomicReference<>();
        await(() -> {
            GuardActivity.Pending pending = activity.pending();
            observed.set(pending);
            return pending != null;
        }, "native decision request", 8_000);
        return observed.get();
    }

    private void title(GuardActivity activity, String expected) {
        await(() -> expected.contentEquals(activity.getTitle()), expected, 8_000);
    }

    private void awaitStartPage(GuardActivity activity, long timeout) {
        await(() -> activity.ready() && "/".equals(activity.committedFixturePath())
                        && "b4:start:ready".contentEquals(activity.getTitle()),
                "background acknowledgement and committed start page", timeout);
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

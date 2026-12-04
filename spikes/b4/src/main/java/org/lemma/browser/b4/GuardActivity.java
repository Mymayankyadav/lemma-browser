// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.net.URI;
import java.util.List;
import org.json.JSONObject;
import org.mozilla.gecko.util.GeckoBundle;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;

/** Owned fixture host. It has no intent filter or external navigation delegate. */
public final class GuardActivity extends Activity {
    private static final int DECISION_MS = 600;
    private static final URI START_PAGE = URI.create(NavigationPolicy.FIXTURE_ORIGIN + "/");

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GeckoSession session;
    private GeckoView view;
    private GuardBridge bridge;
    private String readyGeneration;
    private URI requestedPage = START_PAGE;
    private URI committedPage;
    private Pending pending;
    private Pending awaitingTiming;
    private String lastDeniedScheme;
    private int receivedCount;
    private int protectedCheckoutBlocks;
    private int protectedPaymentsBlocks;
    private int protectedPathBlocks;
    private int unattributedWorkerBlocks;
    private boolean closed;

    static final class Pending {
        final String id;
        final String origin;
        final String tabOrigin;
        final String method;
        final String target;
        final String source;
        final long receivedAt = SystemClock.elapsedRealtime();
        final GeckoResult<Object> answer = new GeckoResult<>();
        long approvedAt;
        int bridgeRoundTripMs = -1;

        Pending(String id, String origin, String tabOrigin, String method, String target, String source) {
            this.id = id;
            this.origin = origin;
            this.tabOrigin = tabOrigin;
            this.method = method;
            this.target = target;
            this.source = source;
        }
    }

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        view = new GeckoView(this);
        setContentView(view);

        bridge = GuardBridge.forRuntime(GeckoRuntime.getDefault(getApplicationContext()));
        bridge.attach(this);
    }

    GeckoResult<Object> receive(JSONObject message) {
        if (!ready()) return GeckoResult.fromValue(null);
        Object type = message.opt("type");
        if ("fixture-blocked".equals(type) && message.length() == 3) {
            if ("protected-checkout-host".equals(message.opt("reason"))) protectedCheckoutBlocks++;
            if ("protected-payments-host".equals(message.opt("reason"))) protectedPaymentsBlocks++;
            if ("protected-path".equals(message.opt("reason"))) protectedPathBlocks++;
            return GeckoResult.fromValue(null);
        }
        if ("fixture-timing".equals(type) && message.length() == 4) {
            recordRoundTrip(message);
            return GeckoResult.fromValue(null);
        }

        Object id = message.opt("id");
        Object method = message.opt("method");
        Object target = message.opt("target");
        Object source = message.opt("source");
        Object origin = message.opt("origin");
        boolean worker = "worker-fixture".equals(target);
        if (pending != null || message.length() != 7
                || !"request".equals(type)
                || !(id instanceof String requestId) || !requestId.matches("[0-9]{1,12}")
                || !NavigationPolicy.FIXTURE_ORIGIN.equals(origin)
                || !isWrite(method) || !("page".equals(target) || worker)
                || !(worker ? "service-worker" : "tab").equals(source)) {
            return GeckoResult.fromValue(null);
        }

        // Gecko's committed document ties the initiating origin to the sole live fixture tab.
        String tabOrigin = NavigationPolicy.writeTabOrigin(committedPage, worker);
        if (tabOrigin == null || !tabOrigin.equals(origin)) {
            if (worker) unattributedWorkerBlocks++;
            return GeckoResult.fromValue(null);
        }
        Pending request = new Pending(requestId, (String) origin, tabOrigin, (String) method,
                (String) target, (String) source);
        pending = request;
        receivedCount++;
        handler.postDelayed(() -> finish(request, false), DECISION_MS);
        return request.answer;
    }

    private void recordRoundTrip(JSONObject message) {
        Pending request = awaitingTiming;
        if (request == null || !request.id.equals(message.opt("id"))
                || !(message.opt("elapsedMs") instanceof Number measured)) return;
        int millis = measured.intValue();
        if (millis < 0 || millis >= DECISION_MS || measured.doubleValue() != millis) return;
        request.bridgeRoundTripMs = millis;
        awaitingTiming = null;
    }

    private static boolean isWrite(Object method) {
        return "POST".equals(method) || "PUT".equals(method)
                || "PATCH".equals(method) || "DELETE".equals(method);
    }

    void loadFixture(GeckoRuntime runtime, String generation) {
        if (closed || generation.equals(readyGeneration)) return;
        if (session == null) openFixtureSession(runtime);
        if (session == null || !session.isOpen()) {
            retireSession(session);
            return;
        }
        readyGeneration = generation;
        session.loadUri(requestedPage.toString());
    }

    private void openFixtureSession(GeckoRuntime runtime) {
        session = new GeckoSession();
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
                if (session != GuardActivity.this.session || !ready()) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (request.isDirectNavigation && request.target != TARGET_WINDOW_NEW
                        && requestedPage.toString().equals(request.uri)) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                }
                int end = request.uri == null ? -1 : request.uri.indexOf(':');
                if (end > 0) lastDeniedScheme = request.uri.substring(0, end);
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }

            @Override
            public void onLocationChange(GeckoSession session, String url,
                    List<GeckoSession.PermissionDelegate.ContentPermission> permissions,
                    Boolean hasUserGesture) {
                if (session != GuardActivity.this.session || !ready()) return;
                URI next = NavigationPolicy.fixturePage(url);
                if (requestedPage.equals(next)) {
                    committedPage = next;
                } else if (committedPage != null) {
                    retireSession(session);
                }
            }

            @Override
            public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession session, LoadRequest request) {
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }
        });
        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(GeckoSession session, String title) {
                if (session == GuardActivity.this.session && title != null) setTitle(title);
            }

            @Override
            public void onCrash(GeckoSession session) {
                retireSession(session);
            }

            @Override
            public void onKill(GeckoSession session) {
                retireSession(session);
            }
        });
        session.open(runtime);
        view.setSession(session);
    }

    // Package-private only, used by the bridge and instrumentation on the owned fixture session.
    boolean ready() { return !closed && readyGeneration != null && session != null && session.isOpen(); }
    String readyGeneration() { return readyGeneration; }
    int protectedCheckoutBlocks() { return protectedCheckoutBlocks; }
    int protectedPaymentsBlocks() { return protectedPaymentsBlocks; }
    int protectedPathBlocks() { return protectedPathBlocks; }
    int unattributedWorkerBlocks() { return unattributedWorkerBlocks; }
    boolean closed() { return closed; }
    Pending pending() { return pending; }
    int receivedCount() { return receivedCount; }
    String lastDeniedScheme() { return lastDeniedScheme; }
    String committedFixturePath() { return committedPage == null ? null : committedPage.getRawPath(); }

    void openFixture(String scenario) {
        URI page = NavigationPolicy.fixturePage(NavigationPolicy.FIXTURE_ORIGIN + "/fixture/" + scenario);
        if (page == null) throw new IllegalArgumentException("Unknown fixture");
        bridge.navigate(this, page);
    }

    void prepareFixture(URI page) {
        readyGeneration = null;
        clearTab();
        requestedPage = page;
        lastDeniedScheme = null;
    }

    boolean decide(String id, boolean allow) {
        if (pending == null || !pending.id.equals(id)) return false;
        return finish(pending, allow);
    }

    private boolean finish(Pending request, boolean allow) {
        if (pending != request) return false;
        pending = null;
        long decidedAt = SystemClock.elapsedRealtime();
        boolean authorized = allow && ready() && decidedAt - request.receivedAt < DECISION_MS;
        if (authorized) {
            request.approvedAt = decidedAt;
            awaitingTiming = request;
        }
        // The Gecko callback converts GeckoBundle to a JavaScript object.
        GeckoBundle reply = new GeckoBundle(3);
        reply.putString("type", "decision");
        reply.putString("id", request.id);
        reply.putBoolean("allow", authorized);
        request.answer.complete(reply);
        return !allow || authorized;
    }

    private void retireSession(GeckoSession source) {
        if (session != source) return;
        bridge.detach(this);
        closeFixtureSession();
    }

    void closeFixtureSession() {
        prepareFixture(START_PAGE);
        if (session != null) {
            GeckoSession current = session;
            session = null;
            view.releaseSession();
            if (current.isOpen()) current.close();
        }
    }

    private void clearTab() {
        committedPage = null;
        awaitingTiming = null;
        if (pending != null) finish(pending, false);
    }

    @Override
    protected void onDestroy() {
        closed = true;
        bridge.detach(this);
        closeFixtureSession();
        super.onDestroy();
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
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

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GeckoSession session;
    private GeckoView view;
    private GuardBridge bridge;
    private String readyGeneration;
    private Pending pending;
    private String lastDeniedScheme;
    private int receivedCount;
    private int protectedHostBlocks;
    private int protectedPathBlocks;
    private boolean closed;

    static final class Pending {
        final String id;
        final String origin;
        final String target;
        final String source;
        final long receivedAt = SystemClock.elapsedRealtime();
        final GeckoResult<Object> answer = new GeckoResult<>();

        Pending(String id, String origin, String target, String source) {
            this.id = id;
            this.origin = origin;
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
        if ("fixture-blocked".equals(message.opt("type")) && message.length() == 3) {
            if ("protected-host".equals(message.opt("reason"))) protectedHostBlocks++;
            if ("protected-path".equals(message.opt("reason"))) protectedPathBlocks++;
            return GeckoResult.fromValue(null);
        }

        Object id = message.opt("id");
        Object method = message.opt("method");
        Object target = message.opt("target");
        Object source = message.opt("source");
        if (pending != null || message.length() != 7
                || !"request".equals(message.opt("type"))
                || !(id instanceof String requestId) || !requestId.matches("[0-9]{1,12}")
                || !NavigationPolicy.FIXTURE_ORIGIN.equals(message.opt("origin"))
                || !isWrite(method) || !("page".equals(target) || "worker-fixture".equals(target))
                || !("tab".equals(source) || "origin-only".equals(source))) {
            return GeckoResult.fromValue(null);
        }

        Pending request = new Pending(requestId, NavigationPolicy.FIXTURE_ORIGIN,
                (String) target, (String) source);
        pending = request;
        receivedCount++;
        handler.postDelayed(() -> finish(request, false), DECISION_MS);
        return request.answer;
    }

    private static boolean isWrite(Object method) {
        return "POST".equals(method) || "PUT".equals(method)
                || "PATCH".equals(method) || "DELETE".equals(method);
    }

    void openFixtureSession(GeckoRuntime runtime, String generation) {
        if (closed || session != null) return;
        session = new GeckoSession();
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
                if (session != GuardActivity.this.session || closed) return GeckoResult.fromValue(AllowOrDeny.DENY);
                if (NavigationPolicy.allows(request.uri)) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                }
                int end = request.uri.indexOf(':');
                if (end > 0) lastDeniedScheme = request.uri.substring(0, end);
                return GeckoResult.fromValue(AllowOrDeny.DENY);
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
        });
        session.open(runtime);
        view.setSession(session);
        readyGeneration = generation;
        session.loadUri(NavigationPolicy.FIXTURE_ORIGIN + "/");
    }

    // Package-private only, used by the instrumentation on its owned fixture session.
    boolean ready() { return readyGeneration != null; }
    String readyGeneration() { return readyGeneration; }
    int protectedHostBlocks() { return protectedHostBlocks; }
    int protectedPathBlocks() { return protectedPathBlocks; }
    boolean closed() { return closed; }
    Pending pending() { return pending; }
    int receivedCount() { return receivedCount; }
    String lastDeniedScheme() { return lastDeniedScheme; }

    void openFixture(String scenario) {
        String url = NavigationPolicy.FIXTURE_ORIGIN + "/fixture/" + scenario;
        if (!ready() || !NavigationPolicy.allows(url)) throw new IllegalStateException("Fixture unavailable");
        if (pending != null) finish(pending, false);
        session.loadUri(url);
    }

    boolean decide(String id, boolean allow) {
        if (pending == null || !pending.id.equals(id)) return false;
        return finish(pending, allow);
    }

    private boolean finish(Pending request, boolean allow) {
        if (pending != request) return false;
        pending = null;
        boolean authorized = allow && ready() && SystemClock.elapsedRealtime() - request.receivedAt < DECISION_MS;
        // The Gecko callback converts GeckoBundle to a JavaScript object.
        GeckoBundle reply = new GeckoBundle(3);
        reply.putString("type", "decision");
        reply.putString("id", request.id);
        reply.putBoolean("allow", authorized);
        request.answer.complete(reply);
        return !allow || authorized;
    }

    void closeFixtureSession() {
        readyGeneration = null;
        if (pending != null) finish(pending, false);
        if (session != null) {
            GeckoSession current = session;
            session = null;
            view.releaseSession();
            current.close();
        }
    }

    @Override
    protected void onDestroy() {
        closed = true;
        bridge.detach(this);
        closeFixtureSession();
        super.onDestroy();
    }
}

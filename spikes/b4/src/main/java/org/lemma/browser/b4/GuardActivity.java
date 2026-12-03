// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebExtension;

/** Owned fixture host. It has no intent filter or external navigation delegate. */
public final class GuardActivity extends Activity {
    private static final String EXTENSION_ID = "b4-guard@lemma.invalid";
    private static final String NATIVE_APP = "lemmaB4";
    private static final int DECISION_MS = 600;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private GeckoSession session;
    private GeckoView view;
    private WebExtension extension;
    private Pending pending;
    private String lastDeniedScheme;
    private int receivedCount;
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

        GeckoRuntime runtime = GeckoRuntime.getDefault(getApplicationContext());
        runtime.getWebExtensionController()
                .ensureBuiltIn("resource://android/assets/b4-guard/", EXTENSION_ID)
                .accept(installed -> {
                    if (closed) return;
                    extension = installed;
                    installed.setMessageDelegate(new WebExtension.MessageDelegate() {
                        @Override
                        public GeckoResult<Object> onMessage(String nativeApp, Object raw,
                                                             WebExtension.MessageSender sender) {
                            return receive(runtime, nativeApp, raw, sender);
                        }
                    }, NATIVE_APP);
                }, error -> {
                    if (!closed) setTitle("b4:extension-unavailable");
                });
    }

    private GeckoResult<Object> receive(GeckoRuntime runtime, String nativeApp, Object raw,
                                        WebExtension.MessageSender sender) {
        if (closed || !NATIVE_APP.equals(nativeApp) || !EXTENSION_ID.equals(sender.webExtension.id)
                || sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION
                || sender.session != null || !(raw instanceof JSONObject message)) {
            return GeckoResult.fromValue(null);
        }

        if ("ready".equals(message.opt("type")) && message.length() == 1) {
            if (session == null) openFixtureSession(runtime);
            return GeckoResult.fromValue(null);
        }

        Object id = message.opt("id");
        Object method = message.opt("method");
        Object target = message.opt("target");
        Object source = message.opt("source");
        if (session == null || pending != null || message.length() != 6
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

    private void openFixtureSession(GeckoRuntime runtime) {
        session = new GeckoSession();
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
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
                if (title != null) setTitle(title);
            }
        });
        session.open(runtime);
        view.setSession(session);
        session.loadUri(NavigationPolicy.FIXTURE_ORIGIN + "/");
    }

    // Package-private only, used by the instrumentation on its owned fixture session.
    boolean ready() { return session != null; }
    Pending pending() { return pending; }
    int receivedCount() { return receivedCount; }
    String lastDeniedScheme() { return lastDeniedScheme; }

    void openFixture(String scenario) {
        String url = NavigationPolicy.FIXTURE_ORIGIN + "/fixture/" + scenario;
        if (session == null || !NavigationPolicy.allows(url)) throw new IllegalStateException("Fixture unavailable");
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
        boolean authorized = allow && !closed && SystemClock.elapsedRealtime() - request.receivedAt < DECISION_MS;
        try {
            request.answer.complete(new JSONObject().put("type", "decision")
                    .put("id", request.id).put("allow", authorized));
        } catch (JSONException error) {
            request.answer.complete(null);
            return false;
        }
        return !allow || authorized;
    }

    @Override
    protected void onDestroy() {
        closed = true;
        if (pending != null) finish(pending, false);
        if (extension != null) extension.setMessageDelegate(null, NATIVE_APP);
        if (session != null) {
            view.releaseSession();
            session.close();
        }
        super.onDestroy();
    }
}

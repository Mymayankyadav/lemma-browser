// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b26;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.lemma.browser.core.BrowserPage;
import org.lemma.browser.core.ProfileManager;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;

/** Debug-only host for one fixed synthetic origin. Human taps start credential requests. */
public final class PasskeyActivity extends Activity {
    static final String TAG = "LemmaB26";
    static final String TEST_PAGE = "org.lemma.browser.b26.testPage";
    static final String SET_ORIGIN = "android.permission.CREDENTIAL_MANAGER_SET_ORIGIN";
    static final String QUERY_CANDIDATES = "android.permission.CREDENTIAL_MANAGER_QUERY_CANDIDATE_CREDENTIALS";
    static final int FIDO_RESULT = 2602;
    private static final int GECKO_RESULT = 2601;

    private static GeckoRuntime probeRuntime;

    private final String host = BuildConfig.FLAVOR;
    private volatile String pageResult = "";
    private TextView status;
    private BrowserPage browserPage;
    private GeckoView view;
    private GeckoSession session;
    private GeckoResult<Intent> geckoIntent;
    private NativeProbes probes;

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        boolean testPage = getIntent().getBooleanExtra(TEST_PAGE, false);
        String url = BuildConfig.FIXTURE_ORIGIN + (testPage ? "/instrumentation" : "/gecko-" + host);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setText("B26 " + host + " loading");
        layout.addView(status);
        final View page;
        if (host.equals("stock")) {
            browserPage = new ProfileManager(this).openPersonal(this, url, title -> {
                reportPageTitle(title);
                return kotlin.Unit.INSTANCE;
            });
            page = browserPage.getView();
        } else {
            probes = new NativeProbes(this, this::showStatus);
            if (!testPage) {
                addProbeRow(layout, "Credential Manager", "credential-manager");
                addProbeRow(layout, "Play services FIDO2", "fido2");
            }
            page = openProbePage(url);
        }
        layout.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        Log.i(TAG, "host=" + host + " sdk=" + Build.VERSION.SDK_INT
                + " credential-service=" + getPackageManager().hasSystemFeature(PackageManager.FEATURE_CREDENTIALS)
                + " set-origin=" + granted(SET_ORIGIN) + " query-candidates=" + granted(QUERY_CANDIDATES));
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void addProbeRow(LinearLayout layout, String label, String route) {
        LinearLayout row = new LinearLayout(this);
        for (String operation : new String[]{"create", "get"}) {
            Button button = new Button(this);
            button.setAllCaps(false);
            button.setText(label + " " + operation);
            button.setOnClickListener(v -> {
                if (pageResult.equals("B26 ready") || pageResult.startsWith("B26 create ")
                        || pageResult.startsWith("B26 get ")) {
                    if (geckoIntent == null && !pageResult.endsWith(" started")) probes.run(route, operation);
                }
            });
            row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        layout.addView(row);
    }

    private View openProbePage(String url) {
        if (probeRuntime == null) {
            probeRuntime = GeckoRuntime.create(getApplicationContext(), new GeckoRuntimeSettings.Builder()
                    .remoteDebuggingEnabled(false).consoleOutput(false).debugLogging(false).build());
            probeRuntime.notifyTelemetryPrefChanged(false);
        }
        probeRuntime.setActivityDelegate(this::launchGeckoIntent);
        session = new GeckoSession();
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession source, LoadRequest request) {
                boolean ownPage = url.equals(request.uri) && request.target != TARGET_WINDOW_NEW;
                return GeckoResult.fromValue(ownPage ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
            }

            @Override
            public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession source, LoadRequest request) {
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }
        });
        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(GeckoSession source, String title) {
                reportPageTitle(title);
            }
        });
        session.open(probeRuntime);
        view = new GeckoView(this);
        view.setSession(session);
        session.loadUri(url);
        return view;
    }

    private GeckoResult<Intent> launchGeckoIntent(PendingIntent intent) {
        if (geckoIntent != null || probes.busy() || !isGoogleIntent(intent)) {
            Log.i(TAG, "probe gecko fido2-ui refused");
            return GeckoResult.fromException(new IllegalStateException("Unexpected credential UI"));
        }
        geckoIntent = new GeckoResult<>();
        GeckoResult<Intent> pending = geckoIntent;
        try {
            startIntentSenderForResult(intent.getIntentSender(), GECKO_RESULT, null, 0, 0, 0);
            Log.i(TAG, "probe gecko fido2-ui launched");
        } catch (IntentSender.SendIntentException | SecurityException error) {
            geckoIntent = null;
            pending.completeExceptionally(error);
            Log.i(TAG, "probe gecko fido2-ui launch-failed");
        }
        return pending;
    }

    static boolean isGoogleIntent(PendingIntent intent) {
        return intent != null && "com.google.android.gms".equals(intent.getCreatorPackage());
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FIDO_RESULT && probes != null) {
            probes.onFidoResult(resultCode, data);
        } else if (requestCode == GECKO_RESULT && geckoIntent != null) {
            GeckoResult<Intent> pending = geckoIntent;
            geckoIntent = null;
            if (resultCode == RESULT_OK && data != null) pending.complete(data);
            else pending.completeExceptionally(new IllegalStateException("Credential UI canceled"));
        }
    }

    private void reportPageTitle(String title) {
        // The fixture reports finite status tokens. Avoid logging page content or provider text.
        if (title == null || !title.matches("B26 (ready|WebAuthn unavailable|"
                + "(create|get) (started|verified|failed [a-zA-Z-]{1,32})|"
                + "foreign RP create [a-zA-Z-]{1,32} get [a-zA-Z-]{1,32})")) return;
        pageResult = title;
        showStatus(host + " gecko " + title.substring(4));
    }

    private void showStatus(String message) {
        status.setText(message);
        Log.i(TAG, message);
    }

    String pageResult() {
        return pageResult;
    }

    @Override
    protected void onDestroy() {
        if (probes != null) probes.close();
        if (session != null) probeRuntime.setActivityDelegate(null);
        if (geckoIntent != null) {
            geckoIntent.completeExceptionally(new IllegalStateException("Fixture closed"));
            geckoIntent = null;
        }
        if (view != null) view.releaseSession();
        if (session != null && session.isOpen()) session.close();
        if (browserPage != null) browserPage.close();
        super.onDestroy();
    }
}

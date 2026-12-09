// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features;

import android.content.Context;
import android.os.SystemClock;
import android.util.TypedValue;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.lemma.browser.core.BrowserProfile;
import org.lemma.browser.core.BrowserRuntime;
import org.lemma.browser.shell.R;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebResponse;

/** Authenticates the exact personal Gecko response without requesting the URL again. */
final class DownloadRequestObserver {
    private static final String ID = "download-requests@lemma.invalid";
    private static final String APP = "lemma.download_requests";
    private static final String HEADER = "x-lemma-verified-download-get";
    private static final long PROOF_LIFETIME_MS = 15_000;
    private static final int MAX_PROOFS = 128;
    // The browser, extension message delegate and response callback all run on the UI thread.
    private static final Map<String, Proof> proofs = new LinkedHashMap<>();
    private static boolean started;

    private DownloadRequestObserver() {}

    static void install(Context context) {
        if (started) return;
        // resource://android resolves to the APK root. Keep the packaged files in Scope
        // and reference their resource IDs so a release build retains them.
        String manifest = rawPath(context, R.raw.manifest);
        String script = rawPath(context, R.raw.lemma_download_request);
        if (!manifest.endsWith("/manifest.json")) return;
        String folder = manifest.substring(0, manifest.length() - "manifest.json".length());
        if (!script.equals(folder + "lemma_download_request.js")) return;
        started = true;
        BrowserRuntime.INSTANCE.engine(context, BrowserProfile.Companion.getPersonal())
            .getWebExtensionController().ensureBuiltIn("resource://android/" + folder, ID)
            .accept(extension -> {
                if (extension != null && ID.equals(extension.id)) {
                    extension.setMessageDelegate(new WebExtension.MessageDelegate() {
                        @Override public GeckoResult<Object> onMessage(
                                String app, Object message, WebExtension.MessageSender sender) {
                            if (!APP.equals(app) || sender.session != null ||
                                    sender.environmentType != WebExtension.MessageSender.ENV_TYPE_EXTENSION ||
                                    !(message instanceof String url)) return null;
                            return GeckoResult.fromValue(issue(url));
                        }
                    }, APP);
                }
            }, error -> started = false);
    }

    static boolean confirmsGet(WebResponse response) {
        String key = response.headers.get(HEADER);
        if (key == null) return false;
        Proof proof = proofs.remove(key);
        return proof != null && SystemClock.elapsedRealtime() <= proof.expiresAt
            && proof.address.equals(DownloadStoreKt.downloadAddress(response.uri));
    }

    private static String issue(String url) {
        String address = DownloadStoreKt.downloadAddress(url);
        if (address == null) return null;
        if (proofs.size() == MAX_PROOFS) proofs.remove(proofs.keySet().iterator().next());
        String token = UUID.randomUUID().toString();
        proofs.put(token, new Proof(address, SystemClock.elapsedRealtime() + PROOF_LIFETIME_MS));
        return token;
    }

    private static String rawPath(Context context, int resource) {
        TypedValue value = new TypedValue();
        context.getResources().getValue(resource, value, true);
        return value.string.toString();
    }

    private static final class Proof {
        final String address;
        final long expiresAt;

        Proof(String address, long expiresAt) {
            this.address = address;
            this.expiresAt = expiresAt;
        }
    }
}

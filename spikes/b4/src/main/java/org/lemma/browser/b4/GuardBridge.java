// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import java.net.URI;
import org.json.JSONException;
import org.json.JSONObject;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.WebExtension;

/** Process-scoped fixture bridge. Only the current host may open or approve a fixture session. */
final class GuardBridge implements WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private static final String EXTENSION_ID = "b4-guard@lemma.invalid";
    private static final String NATIVE_APP = "lemmaB4";
    private static GuardBridge instance;

    private final GeckoRuntime runtime;
    private GuardActivity active;
    private WebExtension.Port port;
    private boolean listenerRegistered;
    private boolean installed;
    private boolean installing;
    private long nextGeneration;
    private String generation;

    private GuardBridge(GeckoRuntime runtime) {
        this.runtime = runtime;
    }

    static GuardBridge forRuntime(GeckoRuntime runtime) {
        if (instance == null) instance = new GuardBridge(runtime);
        if (instance.runtime != runtime) throw new IllegalStateException("Unexpected fixture runtime");
        return instance;
    }

    void attach(GuardActivity activity) {
        if (active == activity) return;
        retire();
        if (active != null) active.closeFixtureSession();
        active = activity;
        if (!installed && !installing) {
            installing = true;
            runtime.getWebExtensionController()
                    .ensureBuiltIn("resource://android/assets/b4-guard/", EXTENSION_ID)
                    .accept(extension -> activity.runOnUiThread(() -> {
                        installing = false;
                        if (!EXTENSION_ID.equals(extension.id)) return;
                        installed = true;
                        extension.setMessageDelegate(this, NATIVE_APP);
                    }), error -> activity.runOnUiThread(() -> {
                        installing = false;
                        if (active != null) active.setTitle("b4:extension-unavailable");
                    }));
        }
        probe();
    }

    void navigate(GuardActivity activity, URI page) {
        if (active != activity || !activity.ready() || !activity.readyGeneration().equals(generation)) {
            throw new IllegalStateException("Fixture unavailable");
        }
        activity.prepareFixture(page);
        retire();
        // The new page starts only after the extension has retired the previous generation.
        probe();
    }

    void detach(GuardActivity activity) {
        if (active != activity) return;
        active = null;
        retire();
    }

    private static boolean trusted(WebExtension.MessageSender sender) {
        return EXTENSION_ID.equals(sender.webExtension.id)
                && sender.environmentType == WebExtension.MessageSender.ENV_TYPE_EXTENSION
                && sender.session == null;
    }

    @Override
    public void onConnect(WebExtension.Port candidate) {
        if (!NATIVE_APP.equals(candidate.name) || !trusted(candidate.sender)) {
            candidate.disconnect();
            return;
        }
        if (port == candidate) return;
        if (port != null) {
            onDisconnect(port);
        }
        port = candidate;
        port.setDelegate(this);
    }

    private void probe() {
        if (active == null || port == null || !listenerRegistered || generation != null) return;
        generation = Long.toString(++nextGeneration);
        send("probe", generation);
    }

    private void retire() {
        String previous = generation;
        generation = null;
        if (port != null && previous != null) send("retire", previous);
    }

    private void send(String type, String value) {
        WebExtension.Port activePort = port;
        try {
            activePort.postMessage(new JSONObject().put("type", type).put("generation", value));
        } catch (JSONException | RuntimeException failure) {
            onDisconnect(activePort);
        }
    }

    @Override
    public void onPortMessage(Object raw, WebExtension.Port candidate) {
        if (candidate != port || !(raw instanceof JSONObject message)) return;
        if ("listener-registered".equals(message.opt("type")) && message.length() == 1) {
            listenerRegistered = true;
            probe();
        } else if ("ready".equals(message.opt("type")) && message.length() == 2
                && generation != null && generation.equals(message.opt("generation")) && active != null) {
            active.loadFixture(runtime, generation);
        }
    }

    @Override
    public void onDisconnect(WebExtension.Port candidate) {
        if (candidate != port) return;
        port = null;
        listenerRegistered = false;
        generation = null;
        if (active != null) active.closeFixtureSession();
    }

    @Override
    public GeckoResult<Object> onMessage(String nativeApp, Object raw, WebExtension.MessageSender sender) {
        if (!NATIVE_APP.equals(nativeApp) || !trusted(sender) || !(raw instanceof JSONObject message)
                || active == null || !active.ready() || generation == null
                || !generation.equals(active.readyGeneration()) || !generation.equals(message.opt("generation"))) {
            return GeckoResult.fromValue(null);
        }
        return active.receive(message);
    }
}

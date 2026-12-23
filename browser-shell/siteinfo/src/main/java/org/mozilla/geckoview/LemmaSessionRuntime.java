// SPDX-License-Identifier: MPL-2.0
package org.mozilla.geckoview;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.mozilla.gecko.EventDispatcher;
import org.mozilla.gecko.util.GeckoBundle;

/**
 * Access to the existing owned runtime and permission creation in pinned GeckoView 145.
 * The public StorageController can update a ContentPermission only after Gecko returns one.
 */
public final class LemmaSessionRuntime {
    private LemmaSessionRuntime() {}

    public static GeckoRuntime forSession(GeckoSession session) {
        return session.getRuntime();
    }

    public static String sessionId(GeckoSession session) {
        return session.getId();
    }

    /** Only an explicit ALLOW is a durable owner exception; HTTPS-First has other capabilities. */
    public static boolean isExplicitHttpsOnlyException(String permission, int capability) {
        return "https-only-load-insecure".equals(permission) && capability == 1;
    }

    public enum Permission {
        LOCATION("geolocation"),
        AUTOPLAY_AUDIBLE("autoplay-media-audible"),
        AUTOPLAY_INAUDIBLE("autoplay-media-inaudible"),
        PROTECTED_CONTENT("media-key-system-access"),
        STORAGE("persistent-storage"),
        NOTICES("desktop-notification"),
        TRACKING("trackingprotection");

        private final String engineName;

        Permission(String engineName) {
            this.engineName = engineName;
        }
    }

    public static void setSitePermission(
            GeckoSession session, String origin, Permission permission, int value) {
        if (value < 0 || value > 3) throw new IllegalArgumentException("Invalid permission value");
        if (permission == Permission.TRACKING && session.getSettings().getUsePrivateMode()) return;
        setPermissionForOrigin(session, origin, permission.engineName, value);
    }

    public static void setHttpsOnlyException(GeckoSession session, String origin, boolean allowed) {
        if (session.getSettings().getUsePrivateMode()) return;
        if (!"http".equals(URI.create(origin).getScheme())) return;
        setPermissionForOrigin(session, origin, "https-only-load-insecure", allowed ? 1 : 0);
    }

    public static GeckoResult<List<String>> getHttpsOnlyExceptions(GeckoSession session) {
        GeckoSessionSettings settings = session.getSettings();
        if (settings.getUsePrivateMode()) return GeckoResult.fromValue(Collections.emptyList());
        String contextId = StorageController.createSafeSessionContextId(settings.getContextId());
        return EventDispatcher.getInstance().queryBundle("GeckoView:GetAllPermissions", null)
                .map(result -> {
                    List<String> origins = new ArrayList<>();
                    GeckoBundle[] records = result == null ? null : result.getBundleArray("permissions");
                    if (records == null) return origins;
                    for (GeckoBundle record : records) {
                        if (!record.getBoolean("privateMode")
                                && java.util.Objects.equals(contextId, record.getString("contextId"))
                                && isExplicitHttpsOnlyException(record.getString("perm"), record.getInt("value"))) {
                            String origin = record.getString("uri");
                            if (origin != null) origins.add(origin);
                        }
                    }
                    return origins;
                });
    }

    public static String storageContextId(GeckoSession session) {
        return StorageController.createSafeSessionContextId(session.getSettings().getContextId());
    }

    private static void setPermissionForOrigin(
            GeckoSession session, String origin, String engineName, int value) {
        URI uri = URI.create(origin);
        if ((!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getRawUserInfo() != null || !uri.getRawPath().isEmpty()
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Expected an HTTP or HTTPS origin");
        }
        // GeckoViewStorageController.sys.mjs uses these attributes to construct the origin principal.
        GeckoSessionSettings settings = session.getSettings();
        GeckoBundle data = new GeckoBundle(5);
        data.putString("uri", origin);
        data.putString("contextId", StorageController.createSafeSessionContextId(settings.getContextId()));
        data.putInt("privateId", settings.getUsePrivateMode() ? 1 : 0);
        data.putString("perm", engineName);
        data.putInt("newValue", value);
        EventDispatcher.getInstance().dispatch("GeckoView:SetPermissionByURI", data);
    }
}

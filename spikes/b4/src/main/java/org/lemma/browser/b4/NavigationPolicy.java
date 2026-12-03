// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import java.net.URI;
import java.net.URISyntaxException;

final class NavigationPolicy {
    static final String FIXTURE_ORIGIN = "http://127.0.0.1:8766";

    private NavigationPolicy() {}

    static boolean allows(String destination) {
        if (destination == null) return false;
        try {
            URI uri = new URI(destination);
            if (!"http".equals(uri.getScheme()) || !"127.0.0.1:8766".equals(uri.getRawAuthority())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
            return switch (uri.getRawPath()) {
                case "/", "/fixture/page", "/fixture/refuse", "/fixture/expire",
                     "/fixture/worker", "/fixture/protected", "/fixture/protected-host",
                     "/fixture/upi", "/fixture/intent" -> true;
                default -> false;
            };
        } catch (URISyntaxException error) {
            return false;
        }
    }
}

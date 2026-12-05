// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import java.net.URI;
import java.net.URISyntaxException;

final class NavigationPolicy {
    static final String FIXTURE_ORIGIN = "http://127.0.0.1:8766";

    private NavigationPolicy() {}

    static boolean allows(String destination) {
        return fixturePage(destination) != null;
    }

    static URI fixturePage(String destination) {
        if (destination == null) return null;
        try {
            URI uri = new URI(destination);
            if (!"http".equals(uri.getScheme()) || !"127.0.0.1:8766".equals(uri.getRawAuthority())
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
            return switch (uri.getRawPath()) {
                case "/", "/fixture/page", "/fixture/refuse", "/fixture/expire",
                     "/fixture/worker", "/fixture/worker-unattributed", "/fixture/protected",
                     "/fixture/protected-host", "/fixture/upi", "/fixture/intent" -> uri;
                default -> null;
            };
        } catch (URISyntaxException error) {
            return null;
        }
    }

    static String writeTabOrigin(URI tabPage, boolean worker) {
        if (tabPage == null) return null;
        boolean matchesFixture = switch (tabPage.getRawPath()) {
            case "/fixture/worker" -> worker;
            case "/fixture/page", "/fixture/refuse", "/fixture/expire" -> !worker;
            default -> false;
        };
        return matchesFixture ? tabPage.getScheme() + "://" + tabPage.getRawAuthority() : null;
    }
}

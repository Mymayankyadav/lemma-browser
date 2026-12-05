// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

import java.util.Objects;

public final class NavigationPolicyCheck {
    public static void main(String[] args) {
        String origin = NavigationPolicy.FIXTURE_ORIGIN;
        for (String allowed : new String[] {"/", "/fixture/page", "/fixture/refuse",
                "/fixture/expire", "/fixture/worker", "/fixture/worker-unattributed", "/fixture/protected",
                "/fixture/protected-host", "/fixture/upi", "/fixture/intent"}) {
            check(origin + allowed, true);
        }
        for (String denied : new String[] {origin + "/protected-payment", origin + "/fixture/page?extra=1",
                "upi:b4-denied-fixture", "intent:b4-denied-fixture", "http://localhost:8766/fixture/page",
                "http://checkout-gateway.localhost:8766/fixture/page",
                "http://payments-gateway.localhost:8766/fixture/page",
                "http://127.0.0.1:8767/fixture/page", "http://fixture@127.0.0.1:8766/fixture/page",
                "not a URI", null}) {
            check(denied, false);
        }
        checkWriteTab(origin + "/fixture/worker", true, origin);
        checkWriteTab(origin + "/fixture/worker", false, null);
        checkWriteTab(origin + "/fixture/worker-unattributed", true, null);
        checkWriteTab(origin + "/fixture/page", true, null);
        checkWriteTab(origin + "/fixture/page", false, origin);
        checkWriteTab(null, true, null);
        System.out.println("PASS B4 native policy: 10 fixture routes, 11 denied URLs, and 6 tab-origin cases");
    }

    private static void check(String destination, boolean expected) {
        if (NavigationPolicy.allows(destination) != expected) {
            throw new AssertionError("Unexpected navigation decision for fixture " + destination);
        }
    }

    private static void checkWriteTab(String page, boolean worker, String expected) {
        String actual = NavigationPolicy.writeTabOrigin(NavigationPolicy.fixturePage(page), worker);
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Unexpected write attribution for fixture " + page);
        }
    }
}

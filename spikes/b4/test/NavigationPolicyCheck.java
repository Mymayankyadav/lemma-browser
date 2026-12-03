// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b4;

public final class NavigationPolicyCheck {
    public static void main(String[] args) {
        String origin = NavigationPolicy.FIXTURE_ORIGIN;
        for (String allowed : new String[] {"/", "/fixture/page", "/fixture/refuse",
                "/fixture/expire", "/fixture/worker", "/fixture/protected", "/fixture/protected-host",
                "/fixture/upi", "/fixture/intent"}) {
            check(origin + allowed, true);
        }
        for (String denied : new String[] {origin + "/protected-payment", origin + "/fixture/page?extra=1",
                "upi:b4-denied-fixture", "intent:b4-denied-fixture", "http://localhost:8766/fixture/page",
                "http://127.0.0.1:8767/fixture/page", "http://fixture@127.0.0.1:8766/fixture/page",
                "not a URI", null}) {
            check(denied, false);
        }
        System.out.println("PASS B4 native URL policy: 9 owned fixture routes and 9 denials");
    }

    private static void check(String destination, boolean expected) {
        if (NavigationPolicy.allows(destination) != expected) {
            throw new AssertionError("Unexpected navigation decision for fixture " + destination);
        }
    }
}

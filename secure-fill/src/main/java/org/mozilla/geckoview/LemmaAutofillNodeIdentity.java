// SPDX-License-Identifier: MPL-2.0
package org.mozilla.geckoview;

/** Shares Gecko's field identity with the browser's renderer proof. */
public final class LemmaAutofillNodeIdentity {
    private LemmaAutofillNodeIdentity() {}

    public static String uuid(Autofill.Node node) {
        return node.getUuid();
    }
}

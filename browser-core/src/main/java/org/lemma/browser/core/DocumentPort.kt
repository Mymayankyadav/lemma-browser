// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.mozilla.geckoview.WebExtension

private object RetiredDocument : WebExtension.PortDelegate

/**
 * Release the owner of a live, delegated document port. Its peer closes it on pagehide, document
 * destruction or an explicit close request. In GeckoView 145 a disconnect can already be posted
 * to the UI thread. It reads the current delegate and then shuts down the named dispatcher even
 * if Port.disconnect() already did so. Keep a non-null receiver with no reference to the owner.
 */
fun WebExtension.Port.retireWithDocument() {
    setDelegate(RetiredDocument)
}

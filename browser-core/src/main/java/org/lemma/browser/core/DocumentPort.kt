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

/**
 * A session that is closing must also wait for Gecko's dispatcher shutdown. Refuse messages as
 * above, but notify its drain on the actual disconnect. The drain must post the acknowledgement
 * because Gecko performs that shutdown only after onDisconnect returns.
 */
fun WebExtension.Port.retireWithDocument(disconnecting: (WebExtension.Port) -> Unit) {
    setDelegate(object : WebExtension.PortDelegate {
        override fun onDisconnect(port: WebExtension.Port) = disconnecting(port)
    })
}

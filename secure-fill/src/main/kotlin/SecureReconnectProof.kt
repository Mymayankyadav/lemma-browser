// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

/** A replacement port must independently identify the original isolated document. */
internal class SecureReconnectProof(private val originalPort: Any, private val documentKey: String) {
    fun authenticates(activePort: Any?, from: Any, reportedKey: String): Boolean =
        from === activePort && from !== originalPort && identifiesDocument(reportedKey)

    fun identifiesDocument(reportedKey: String): Boolean = reportedKey == documentKey
}

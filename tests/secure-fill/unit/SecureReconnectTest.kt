// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.securefill.SecureReconnectChecks

class SecureReconnectTest {
    @Test fun onlyTheActiveReplacementOfTheOriginalDocumentMayRecover() =
        SecureReconnectChecks.authenticateOnlyTheReplacementOfTheOriginalDocument()
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.agent.CaptureRetryChecks

class CaptureRetryTest {
    @Test fun withdrawnCapturePlanRequiresFreshProof() = CaptureRetryChecks.awaitsFreshProofAfterWithdrawal()
    @Test fun malformedCaptureRepliesAndTransportFailuresAreNotRetried() = CaptureRetryChecks.refusesMalformedRepliesAndFailedTransport()
    @Test fun captureRetryRequiresAnUnchangedDocumentAndRemainingAttempts() = CaptureRetryChecks.stopsWhenTheBudgetOrCurrentDocumentIsLost()
    @Test fun captureEndInvalidationSharesTheCaptureRetryBudget() = CaptureRetryChecks.sharesTheBudgetWithCaptureEndInvalidation()
}

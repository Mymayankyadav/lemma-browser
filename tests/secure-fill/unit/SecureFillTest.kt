// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.securefill.SecureFillChecks

class SecureFillTest {
    @Test fun codeRequiresAnExactApprovalAndIsUsedOnce() = SecureFillChecks.codeChecks()
    @Test fun passwordFillReceivesOnlyTheApprovedVirtualField() = SecureFillChecks.passwordChecks()
    @Test fun rejectsMismatchedRulesSessionsSignaturesAndTargets() = SecureFillChecks.rejectionChecks()
    @Test fun expiryStopAndNetworkChecksPreventFurtherInput() = SecureFillChecks.deadlinesAndGuardChecks()
    @Test fun replacedDocumentsStayPrivateUntilANewSeat() = SecureFillChecks.navigationChecks()
    @Test fun failedPreparationReturnsDriveToTheOwner() = SecureFillChecks.preparationHandoffChecks()
    @Test fun checksNetworkAfterInterruptedOrUncertainNativeDelivery() = SecureFillChecks.interruptedDeliveryChecks()
    @Test fun onlyAVerifiedHostPromptMayTemporarilyTakeFocus() = SecureFillChecks.lifecycleChecks()
}

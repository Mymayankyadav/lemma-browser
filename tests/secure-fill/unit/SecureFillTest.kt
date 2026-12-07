// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.securefill.SecureFillChecks
import org.lemma.browser.securefill.SecureRendererTracker
import org.junit.Assert.*

class SecureFillTest {
    @Test fun codeRequiresAnExactApprovalAndIsUsedOnce() = SecureFillChecks.codeChecks()
    @Test fun passwordFillReceivesOnlyTheApprovedVirtualField() = SecureFillChecks.passwordChecks()
    @Test fun rejectsMismatchedRulesSessionsSignaturesAndTargets() = SecureFillChecks.rejectionChecks()
    @Test fun expiryStopAndNetworkChecksPreventFurtherInput() = SecureFillChecks.deadlinesAndGuardChecks()
    @Test fun replacedDocumentsStayPrivateUntilANewSeat() = SecureFillChecks.navigationChecks()
    @Test fun failedPreparationReturnsDriveToTheOwner() = SecureFillChecks.preparationHandoffChecks()
    @Test fun checksNetworkAfterInterruptedOrUncertainNativeDelivery() = SecureFillChecks.interruptedDeliveryChecks()
    @Test fun onlyAVerifiedHostPromptMayTemporarilyTakeFocus() = SecureFillChecks.lifecycleChecks()

    @Test fun exactProcessReceiptRetiresTheOldDeliveryAfterNavigation() {
        val tracker = SecureRendererTracker()
        val oldProcess = "a1111111-b222-4333-a444-b55555555555"
        val newProcess = "c1111111-b222-4333-a444-b55555555555"
        var oldSettled = false
        var newSettled = false
        assertNotNull(tracker.watch(oldProcess) { oldSettled = true })
        // A replacement document has its own delivery; no public-port pointer is used.
        assertNotNull(tracker.watch(newProcess) { newSettled = true })
        tracker.onExit(newProcess)
        assertTrue(newSettled)
        assertFalse(oldSettled)
        tracker.onExit(oldProcess)
        assertTrue(oldSettled)
        assertNull(tracker.watch(oldProcess) { error("A dead process was reused") })
    }

    @Test fun aDeathReceiptBeforeDeliveryAdmissionPreventsSending() {
        val tracker = SecureRendererTracker()
        val token = "d1111111-b222-4333-a444-b55555555555"
        tracker.onExit(token)
        assertNull(tracker.watch(token) { error("Late admission after process death") })
        assertNull(tracker.watch("unbound") { error("Invalid renderer token") })
    }

    @Test fun ordinaryReceiptUnsubscribesAndProcessExitRetiresEveryOutstandingTab() {
        val tracker = SecureRendererTracker()
        val token = "e1111111-b222-4333-a444-b55555555555"
        var completed = 0
        checkNotNull(tracker.watch(token) { error("Already settled edit") }).close()
        assertNotNull(tracker.watch(token) { completed++ })
        assertNotNull(tracker.watch(token) { completed++ })
        tracker.onExit("f1111111-b222-4333-a444-b55555555555")
        assertEquals(0, completed)
        tracker.onExit(token)
        tracker.onExit(token)
        assertEquals(2, completed)
    }
}

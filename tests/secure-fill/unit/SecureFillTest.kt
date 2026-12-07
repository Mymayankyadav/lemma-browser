// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.junit.Test
import org.lemma.browser.securefill.SecureFillChecks
import org.lemma.browser.securefill.SecureRendererTracker
import org.lemma.browser.securefill.SecureRendererDeaths
import org.lemma.browser.securefill.SecureCodeReceipt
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
    @Test fun secureFillPreservesPaymentAndOtherPrivilegedClassifications() = SecureFillChecks.fixedClassificationChecks()
    @Test fun verifiedPasswordAuthenticationMayCoverTheActivityButCannotBypassDepartureOrExpiry() =
        SecureFillChecks.passwordAuthenticationChecks()
    @Test fun paymentPolicyDecoratorsPreserveOptInAndMayStillDenySecureFill() = SecureFillChecks.decoratedPolicyChecks()
    @Test fun focusLossRevokesPaymentTapsBeforeTheLegacySeatCallback() = SecureFillChecks.paymentFocusRevocationChecks()
    @Test fun onlyTheExactActiveFinalDigitReceiptCanSurviveALocationChange() {
        val source = Any()
        val other = Any()
        val final = SecureCodeReceipt(source, finalDigit = true)
        assertTrue(final.acknowledges(source, source, true, true))
        assertFalse(final.acknowledges(other, source, true, true))
        assertFalse(final.acknowledges(source, other, true, true))
        assertFalse(final.acknowledges(null, source, true, true))
        assertFalse(final.acknowledges(source, source, false, true))
        assertFalse(final.acknowledges(source, source, true, "true"))
        assertFalse(SecureCodeReceipt(source, finalDigit = false).acknowledges(source, source, true, true))
    }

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

    @Test fun ipcShutdownWaitsForPositiveOsDeathAndRejectsLateAdmission() {
        val tracker = SecureRendererTracker()
        val token = "a2222222-b222-4333-a444-b55555555555"
        val tasks = ArrayDeque<() -> Unit>()
        var gone = false
        var settled = false
        var probes = 0
        val deaths = SecureRendererDeaths(tracker, { pid ->
            assertEquals(941, pid)
            probes++
            gone
        }, tasks::addLast)
        assertNotNull(tracker.watch(token) { settled = true })
        deaths.onShutdown(token, 941)
        assertFalse(settled)
        assertNull(tracker.watch(token) { error("IPC-retiring renderer accepted a new edit") })
        tasks.removeFirst().invoke()
        assertFalse(settled)
        assertEquals(2, probes)
        gone = true
        tasks.removeFirst().invoke()
        assertTrue(settled)
        assertTrue(tasks.isEmpty())
    }

    @Test fun exactDocumentRetirementStopsOsProbesWithoutTreatingShutdownAsDeath() {
        val tracker = SecureRendererTracker()
        val token = "b2222222-b222-4333-a444-b55555555555"
        val tasks = ArrayDeque<() -> Unit>()
        var probes = 0
        val watch = checkNotNull(tracker.watch(token) { error("Shutdown alone retired an edit") })
        val deaths = SecureRendererDeaths(tracker, { probes++; false }, tasks::addLast)
        deaths.onShutdown(token, 942)
        watch.close()
        tasks.removeFirst().invoke()
        assertEquals(1, probes)
        assertTrue(tasks.isEmpty())
        assertNull(tracker.watch(token) { error("Retired capability was reused") })
    }
}

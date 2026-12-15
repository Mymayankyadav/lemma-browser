// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

class B50DecisionCardTest {
    private val now = Instant.parse("2026-12-14T00:00:00Z")
    private val task = DriveTaskRef("fixture-task")
    private val request = DecisionRequest(task, DecisionRef("fixture-decision"), 1, "a".repeat(64),
        DecisionTier.TAP_ONCE, "Send file?", "t1", TabProfileKind.PRIVATE, 4, "https://fixture.invalid",
        "photo", "photo.png", 2, null, now.plusSeconds(60), "Sends the file to this site", true,
        fileRef = "fixture-file", sessionRef = "session-1")
    private val scope = DriveEventScope(task, 1, true, "t1", TabProfileKind.PRIVATE, "session-1")
    private val event = DriveTaskEvent.Decision(scope, request)
    private val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 4, "https://fixture.invalid", "photo", mapOf("fixture-file" to 2))
    private val snapshot = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning,
        sessionRef = "session-1", liveTabs = listOf(tab), events = listOf(event))
    private val receipt = DriveTaskEvent.Receipt(scope.copy(sequence = 2), request.ref, 1, request.digest,
        ReceiptState.CONFIRMED, "photo.png", 2, request.site, "fixture-receipt")

    @Test fun staleBindingNeverClaimsAndOnePressOnly() {
        val gate = DecisionPresses()
        for (wrong in listOf(tab.copy(version = 5), tab.copy(profile = TabProfileKind.PERSONAL),
            tab.copy(site = "https://other.invalid"), tab.copy(field = "other"),
            tab.copy(fileVersions = mapOf("fixture-file" to 3)), tab.copy(ref = "t2"))) {
            assertFalse(gate.claim(request, snapshot.copy(liveTabs = listOf(wrong)), now))
            assertEquals(DecisionPresentation.CHANGED,
                DecisionBinding.presentation(request, snapshot.copy(liveTabs = listOf(wrong)), null, false, now))
        }
        assertFalse(gate.claim(request, snapshot.copy(sessionRef = "session-2"), now))
        assertFalse(gate.claim(request, snapshot, request.endsAt))
        assertTrue(gate.claim(request, snapshot, now))
        assertFalse(gate.claim(request, snapshot, now))
    }

    @Test fun onlyMatchingSiteReceiptConfirms() {
        fun state(receipt: DriveTaskEvent.Receipt?, pressed: Boolean = false) =
            DecisionBinding.presentation(request, snapshot, receipt, pressed, now)
        assertEquals(DecisionPresentation.WAITING, state(null))
        assertEquals(DecisionPresentation.AWAITING_RECEIPT, state(null, true))
        assertEquals(DecisionPresentation.CONFIRMED, state(receipt))
        assertEquals(DecisionPresentation.AWAITING_RECEIPT, state(receipt.copy(digest = "b".repeat(64)), true))
        assertEquals(DecisionPresentation.AWAITING_RECEIPT, state(receipt.copy(fileVersion = 3), true))
        assertEquals(DecisionPresentation.FAILED, state(receipt.copy(state = ReceiptState.FAILED)))
        assertEquals(DecisionPresentation.UNCERTAIN, state(receipt.copy(state = ReceiptState.UNCERTAIN)))
    }

    @Test fun replacedCancelledExpiredAndYesMessageDoNotDecide() {
        val gate = DecisionPresses()
        val yes = DriveTaskEvent.Message(scope.copy(sequence = 3), null, "yes")
        val withYes = snapshot.copy(events = listOf(event, yes))
        assertFalse(gate.pressed(request))
        assertEquals(DecisionPresentation.WAITING, DecisionBinding.presentation(request, withYes, null, false, now))
        val newer = request.copy(revision = 2, digest = "b".repeat(64))
        val replaced = snapshot.copy(events = listOf(event, DriveTaskEvent.Decision(scope.copy(sequence = 4), newer)))
        assertEquals(DecisionPresentation.REPLACED, DecisionBinding.presentation(request, replaced, null, false, now))
        assertFalse(gate.claim(request, replaced, now))
        assertEquals(DecisionPresentation.CANCELLED,
            DecisionBinding.presentation(request.copy(state = DecisionState.CANCELLED), snapshot, null, false, now))
        assertEquals(DecisionPresentation.EXPIRED, DecisionBinding.presentation(request, snapshot, null, false, request.endsAt))
        assertFalse(gate.claim(request, snapshot.copy(events = listOf(event, receipt)), now))
    }
}

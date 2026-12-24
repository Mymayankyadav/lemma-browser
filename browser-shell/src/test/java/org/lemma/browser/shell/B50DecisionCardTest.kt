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

    @Test fun replacementReviewRequiresTheExactLiveRevisionEvenWhenNumbersSkip() {
        val old = request.copy(state = DecisionState.REPLACED)
        val next = request.copy(revision = 5, digest = "b".repeat(64))
        val current = event.copy(scope = scope.copy(sequence = 2), request = next)
        val prior = event.copy(request = old)
        val view = snapshot.copy(events = listOf(prior, current))
        assertEquals(next, DecisionBinding.replacement(old, view, now))
        assertNull(DecisionBinding.replacement(old, snapshot.copy(events = listOf(prior)), now))
        assertNull(DecisionBinding.replacement(old, view.copy(events = view.events + current), now))
        assertNull(DecisionBinding.replacement(old, view.copy(sessionRef = "changed"), now))
        assertNull(DecisionBinding.replacement(old, view.copy(liveTabs = emptyList()), now))
        assertNull(DecisionBinding.replacement(old, view, next.endsAt))
        val advertised = old.copy(replacementRevision = 2)
        assertNull(DecisionBinding.replacement(advertised,
            view.copy(events = listOf(event.copy(request = advertised), current)), now))
        for (wrong in listOf(current.copy(request = next.copy(digest = old.digest)),
            current.copy(scope = current.scope.copy(expiresAt = now)),
            current.copy(scope = current.scope.copy(tabRef = "other")),
            current.copy(scope = current.scope.copy(generation = 9L)))) {
            assertNull(DecisionBinding.replacement(old, view.copy(events = listOf(prior, wrong)), now))
        }
        val received = receipt.copy(scope = scope.copy(sequence = 3), revision = 5, digest = next.digest)
        assertNull(DecisionBinding.replacement(old, view.copy(events = view.events + received), now))
    }

    @Test fun onlyTheFinalLivePersonalHandOverReservesTheLastPart() {
        val step = org.lemma.browser.approvals.DriveStepProgress(5, 5, "Application", "Review")
        val page = tab.copy(profile = TabProfileKind.PERSONAL)
        val handover = DriveTaskEvent.HandOver(scope.copy(transient = false, profile = page.profile,
            tabVersion = page.version), listOf("One item"), "Ready")
        val live = snapshot.copy(liveTabs = listOf(page), events = listOf(handover))
        assertEquals(5, HandOverCard.lastPart(live, handover, step))
        assertNull(HandOverCard.lastPart(live, handover, null))
        assertNull(HandOverCard.lastPart(live, handover, step.copy(step = 4)))
        assertNull(HandOverCard.lastPart(live.copy(sessionRef = "new"), handover, step))
        assertNull(HandOverCard.lastPart(live.copy(liveTabs = listOf(tab)), handover, step))
        assertNull(HandOverCard.lastPart(live.copy(liveTabs = listOf(page.copy(version = 5))), handover, step))
        assertNull(HandOverCard.lastPart(live.copy(events = listOf(handover, receipt)), handover, step))
        assertNull(HandOverCard.lastPart(live.copy(events = listOf(handover, handover)), handover, step))
    }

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

    @Test fun emptyBindingsCannotAuthorizeEvenWhenTheLiveValuesMatch() {
        assertFalse(DecisionBinding.matches(request.copy(ref = DecisionRef(" ")), snapshot, now))
        assertFalse(DecisionBinding.matches(request.copy(sessionRef = ""), snapshot.copy(sessionRef = ""), now))
        assertFalse(DecisionBinding.matches(request.copy(tabVersion = 0), snapshot.copy(liveTabs = listOf(tab.copy(version = 0))), now))
        assertFalse(DecisionBinding.matches(request.copy(site = " "), snapshot.copy(liveTabs = listOf(tab.copy(site = " "))), now))
        assertFalse(DecisionBinding.matches(request.copy(fileRef = ""), snapshot.copy(
            liveTabs = listOf(tab.copy(fileVersions = mapOf("" to 2)))), now))
    }

    @Test fun hiddenReplacementsAndReceiptsNeverRestoreOldControls() {
        val replacement = event.copy(scope = scope.copy(sequence = 3, expiresAt = now),
            request = request.copy(revision = 2, digest = "b".repeat(64)))
        val expiredReceipt = receipt.copy(scope = receipt.scope.copy(expiresAt = now))
        for (hidden in listOf(replacement, expiredReceipt)) {
            val state = DriveTaskState()
            state.update(snapshot, now)
            assertNotNull(state.decisionSnapshot(event, snapshot, now))
            val live = snapshot.copy(events = listOf(event, hidden))
            // Check immediately at press, before the host's next render.
            assertNull(state.decisionSnapshot(event, live, now))
            assertEquals(listOf(event), state.update(live, now))
            state.discardEvents()
            state.update(snapshot, now)
            assertFalse(DecisionPresses().claim(request, state.decisionSnapshot(event, snapshot, now), now))
        }
    }

    @Test fun visibleReplacementsAndConfirmedReceiptsKeepTheirPresentation() {
        val state = DriveTaskState()
        val newer = event.copy(scope = scope.copy(sequence = 3), request = request.copy(revision = 2))
        val replaced = snapshot.copy(events = listOf(event, newer))
        state.update(replaced, now)
        val visible = state.decisionSnapshot(event, replaced, now)
        assertEquals(DecisionPresentation.REPLACED, DecisionBinding.presentation(request, visible, null, false, now))
        val confirmed = snapshot.copy(events = listOf(event, receipt))
        state.update(confirmed, now)
        assertNotNull(state.decisionSnapshot(event, confirmed, now))
        assertNull(state.decisionSnapshot(event, confirmed.copy(liveTabs = emptyList()), now))
    }

    @Test fun pressedWaitingDecisionStillTracksChangesExpiryAndReplacementWithoutRearming() {
        val gate = DecisionPresses()
        assertTrue(gate.claim(request, snapshot, now))
        fun checkState(expected: DecisionPresentation, live: DriveTaskSnapshot, at: Instant = now) {
            assertEquals(expected, DecisionBinding.presentation(request, live, null, gate.pressed(request), at))
            assertFalse(gate.claim(request, live, at))
        }
        checkState(DecisionPresentation.AWAITING_RECEIPT, snapshot)
        checkState(DecisionPresentation.CHANGED, snapshot.copy(liveTabs = listOf(tab.copy(version = 5))))
        checkState(DecisionPresentation.CHANGED, snapshot.copy(liveTabs = listOf(tab.copy(fileVersions = mapOf("fixture-file" to 3)))))
        val newer = event.copy(scope = scope.copy(sequence = 2), request = request.copy(revision = 2, digest = "b".repeat(64)))
        checkState(DecisionPresentation.REPLACED, snapshot.copy(events = listOf(event, newer)))
        checkState(DecisionPresentation.EXPIRED, snapshot, request.endsAt)
        checkState(DecisionPresentation.AWAITING_RECEIPT, snapshot)
        assertEquals(DecisionPresentation.CONFIRMED,
            DecisionBinding.presentation(request, snapshot, receipt, gate.pressed(request), request.endsAt))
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

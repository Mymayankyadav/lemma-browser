// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

class B50PeopleTest {
    private val now = Instant.parse("2026-12-14T00:00:00Z")
    private val task = DriveTaskRef("fixture-task")
    private val ari = DriveParticipant(ParticipantRef("worker-ari"), "Ari", ParticipantRole.WORKER, listOf("Photo only"), now.plusSeconds(60))
    private val sam = DriveParticipant(ParticipantRef("worker-sam"), "Sam", ParticipantRole.WORKER, listOf("Transcript only"), now.plusSeconds(60))

    @Test fun rolesResolveOnlyToUniqueActiveParticipantAndNeverChangeScope() {
        val participants = listOf(ari, sam)
        assertEquals(listOf(ari, sam), RolePicker.resolve("@Worker", participants, now))
        assertEquals(ari.ref, RolePicker.resolve("@ari", participants, now).single().ref)
        assertEquals(listOf("Photo only"), ari.scope)
        assertEquals(listOf("Transcript only"), sam.scope)
        assertTrue(RolePicker.resolve("Ari", listOf(ari.copy(active = false), sam), now).isEmpty())
        assertTrue(RolePicker.resolve("Ari", listOf(ari, ari), now).isEmpty())
        assertTrue(RolePicker.resolve("Ari", participants, now.plusSeconds(60)).isEmpty())
    }

    @Test fun onlyAnUnambiguousLiveMainOrWorkerCanReceiveAnAnswer() {
        for (role in ParticipantRole.entries) {
            val sender = ari.copy(role = role)
            val author = RolePicker.questionAuthor(sender.ref, listOf(sender, sam), now)
            if (role == ParticipantRole.MAIN || role == ParticipantRole.WORKER) assertEquals(sender, author)
            else assertNull(author)
        }
        assertNull(RolePicker.questionAuthor(ari.ref, listOf(ari, ari), now))
        assertNull(RolePicker.questionAuthor(ari.ref, listOf(ari.copy(active = false)), now))
        assertNull(RolePicker.questionAuthor(ari.ref, listOf(ari), now.plusSeconds(60)))
    }

    @Test fun privateEventsDisappearOnCloseEndAndStopAndCannotReplay() {
        val state = DriveTaskState()
        val personal = DriveTaskEvent.Message(DriveEventScope(task, 1), null, "Plan")
        val transient = DriveTaskEvent.Message(DriveEventScope(task, 2, true, "t1", TabProfileKind.PRIVATE, "session-1"), ari.ref, "Private question")
        val snapshot = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning, sessionRef = "session-1",
            liveTabs = listOf(DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")), events = listOf(personal, transient))
        assertEquals(listOf(personal, transient), state.update(snapshot, now))
        assertEquals(listOf(personal), state.update(snapshot.copy(liveTabs = emptyList()), now))
        assertEquals(listOf(personal), state.update(snapshot, now))
        assertEquals(listOf(personal), state.update(snapshot.copy(sessionRef = null, liveTabs = emptyList()), now))
        assertEquals(listOf(personal), state.update(snapshot.copy(sessionRef = "session-2"), now))
        state.clear()
        assertTrue(state.events.isEmpty())
    }

    @Test fun malformedPrivateScopeAndAmbiguousTabAreRefused() {
        val state = DriveTaskState()
        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")
        val event = DriveTaskEvent.Message(DriveEventScope(task, 2, false, "t1", TabProfileKind.PRIVATE, "s"), ari.ref, "Private")
        val snapshot = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning, sessionRef = "s",
            liveTabs = listOf(tab), events = listOf(event))
        assertTrue(state.update(snapshot, now).isEmpty())
        val good = event.copy(scope = event.scope.copy(transient = true))
        assertTrue(state.update(snapshot.copy(liveTabs = listOf(tab, tab), events = listOf(good)), now).isEmpty())
    }
}

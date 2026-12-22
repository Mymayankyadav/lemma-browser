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

    @Test fun tablessQuestionsStayInSessionlessPlanning() {
        val state = DriveTaskState()
        val question = DriveTaskEvent.Question(DriveEventScope(task, 1), "q", ari.ref, "Which one?",
            listOf("First"), true, false, now.plusSeconds(45))
        val planning = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning,
            participants = listOf(ari), events = listOf(question))
        state.update(planning, now)
        val route = checkNotNull(RolePicker.questionRoute(question, planning, state, now))
        assertEquals(listOf(ari.ref), route.recipients)
        assertNull(route.session)
        assertNull(route.tab)

        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")
        for (scope in listOf(question.scope, question.scope.copy(sessionRef = "session"),
            question.scope.copy(sessionRef = "session", generation = 7, tabVersion = 1))) {
            val tabless = question.copy(scope = scope)
            val active = planning.copy(sessionRef = "session", generation = 7, liveTabs = listOf(tab),
                events = listOf(tabless))
            state.update(active, now)
            assertNull(RolePicker.questionRoute(tabless, active, state, now))
        }
    }

    @Test fun authenticatedQuestionRoutesRequireCurrentScopeAuthorAndAppointment() {
        val state = DriveTaskState()
        val end = now.plusSeconds(45)
        val scope = DriveEventScope(task, 2, true, "t1", TabProfileKind.PRIVATE, "session", end, generation = 7, tabVersion = 5)
        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 5, "https://fixture.invalid")
        val question = DriveTaskEvent.Question(scope, "q", ari.ref, "Which one?", listOf("First"), true, false, end)
        val base = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning, sessionRef = "session",
            participants = listOf(ari), liveTabs = listOf(tab), events = listOf(question), generation = 7)
        state.update(base, now)
        fun route(event: DriveTaskEvent.Question, snapshot: DriveTaskSnapshot) =
            RolePicker.questionRoute(event, snapshot, state, now)
        for (role in listOf(ParticipantRole.MAIN, ParticipantRole.WORKER, ParticipantRole.WORKSPACE, ParticipantRole.REVIEWER)) {
            val sender = ari.copy(role = role)
            val live = base.copy(participants = listOf(sender))
            val bound = checkNotNull(route(question, live))
            assertEquals(listOf(ari.ref), bound.recipients)
            assertNull(route(question, live.copy(participants = listOf(sender, sender))))
            assertNull(route(question, live.copy(participants = listOf(sender.copy(active = false)))))
            assertNull(route(question, live.copy(participants = listOf(sender.copy(endsAt = now)))))
            assertNull(route(question, live.copy(sessionRef = "other")))
            assertNull(route(question, live.copy(task = DriveTaskRef("other"))))
            assertNull(route(question, live.copy(liveTabs = emptyList())))
            assertNotEquals(bound, route(question, live.copy(liveTabs = listOf(tab.copy(version = 6)))))
            assertNull(route(question, live.copy(liveTabs = listOf(tab.copy(version = 6)))))
            assertNull(route(question, live.copy(generation = 8)))
            assertNull(route(question, live.copy(generation = null)))
            for (unbound in listOf(scope.copy(tabVersion = null), scope.copy(generation = null),
                scope.copy(tabRef = null, profile = null, transient = false, tabVersion = null))) {
                val old = question.copy(scope = unbound)
                assertNull(route(old, live.copy(events = listOf(old))))
            }
            assertNull(route(question, live.copy(events = listOf(question,
                question.copy(scope = scope.copy(sequence = 3, expiresAt = now))))))
        }

        val author = ari.copy(role = ParticipantRole.SECURITY)
        val appointment = SecurityAppointment(NominationRef("nomination"), "Security", "Review", "Scope",
            listOf("Task"), listOf("Redacted"), end, false)
        val status = DriveTaskEvent.SecurityStatus(scope.copy(sequence = 1), author, appointment = appointment)
        val clarification = question.copy(choices = listOf("Yes", "No"), allowText = false,
            clarification = true, securityNomination = appointment.ref)
        fun security(event: DriveTaskEvent.Question = clarification, current: DriveTaskEvent.SecurityStatus = status,
                     sender: DriveParticipant = author) = route(event,
            base.copy(events = listOf(current, event), participants = listOf(sender)))
        assertEquals(emptyList<ParticipantRef>(), checkNotNull(security()).recipients)
        assertNull(security(question))
        assertNull(security(clarification.copy(securityNomination = null)))
        assertNull(security(clarification.copy(clarification = false)))
        assertNull(security(clarification.copy(allowText = true)))
        assertNull(security(clarification.copy(choices = listOf("Yes", "Maybe"))))
        assertNull(security(clarification.copy(endsAt = now)))
        assertNull(security(sender = ari))
        assertNull(security(current = status.copy(participant = sam)))
        assertNull(security(current = status.copy(appointment = null)))
        assertNull(security(current = status.copy(appointment = appointment.copy(waiting = true))))
        assertNull(security(current = status.copy(appointment = appointment.copy(endsAt = now))))
        assertNull(security(current = status.copy(appointment = appointment.copy(ref = NominationRef("new")))))
        assertNull(security(current = status.copy(scope = status.scope.copy(sessionRef = "expired"))))
        assertNull(security(current = status.copy(scope = status.scope.copy(expiresAt = now))))
        assertNull(security(current = status.copy(scope = status.scope.copy(generation = 6))))
        assertNull(security(current = status.copy(scope = status.scope.copy(tabVersion = 4))))
        assertNull(security(clarification.copy(scope = scope.copy(generation = null))))
        assertNull(security(clarification.copy(scope = scope.copy(tabVersion = null))))
    }

    @Test fun taskActionsCaptureOnlyTheRefAndTheHostCallback() {
        val scope = DriveEventScope(task, 1, true, "t1", TabProfileKind.PRIVATE, "session")
        val snapshot = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning, sessionRef = "session",
            liveTabs = listOf(DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")),
            events = listOf(DriveTaskEvent.Message(scope, ari.ref, "Private question")))
        val calls = mutableListOf<DriveTaskRef>()
        val host: (DriveTaskRef) -> Unit = { calls.add(it) }
        val action = snapshot.taskAction(host)
        // Inspect the actual closure directly. A GC timing check can miss a retained snapshot.
        val captures = action.javaClass.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .map { it.isAccessible = true; it.get(action) }
        assertEquals(2, captures.size)
        assertTrue(captures.any { it === task })
        assertTrue(captures.any { it === host })
        action()
        assertEquals(listOf(task), calls)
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

    @Test fun aSlotThatReturnsToPrivateAcceptsOnlyItsNewLife() {
        val end = now.plusSeconds(45)
        fun question(version: Int?) = DriveTaskEvent.Question(DriveEventScope(task, version?.toLong() ?: 9, true, "t1",
            TabProfileKind.PRIVATE, "session", end, generation = 7, tabVersion = version), "q$version", ari.ref, "Which one?",
            listOf("First"), true, false, end)
        val questions = listOf(1, 2, 3, null).map(::question)
        val (first, second, third) = questions
        fun live(profile: TabProfileKind, version: Int) = DriveTaskSnapshot(task, "Application",
            DriveTaskHeaderState.Planning, sessionRef = "session", participants = listOf(ari), generation = 7,
            liveTabs = listOf(DriveLiveTab("t1", profile, version, "https://fixture.invalid")), events = questions)
        fun routed(state: DriveTaskState, snapshot: DriveTaskSnapshot) = questions.filter {
            RolePicker.questionRoute(it, snapshot, state, now) != null
        }
        val state = DriveTaskState()
        val before = live(TabProfileKind.PRIVATE, 1)
        state.update(before, now)
        assertEquals(listOf(first), routed(state, before))
        val personal = live(TabProfileKind.PERSONAL, 2)
        assertTrue(state.update(personal, now).isEmpty())
        val again = live(TabProfileKind.PRIVATE, 3)
        assertEquals("Only the new life keeps its question", listOf(third), state.update(again, now))
        assertEquals(listOf(third), routed(state, again))
        // The Personal life between two Private ones may never reach the pane as its own snapshot.
        val skipped = DriveTaskState()
        skipped.update(before, now)
        skipped.update(before.copy(liveTabs = emptyList()), now)
        assertEquals(listOf(third), skipped.update(again, now))
        // A stale snapshot after a close cannot bring the old life back.
        assertTrue(skipped.update(before, now).isEmpty())
        assertTrue(routed(skipped, before).isEmpty())
        assertFalse(second in skipped.events)
    }

    @Test fun aNewPrivateLifeShowsItsOwnEventsWithoutAScopeVersion() {
        val end = now.plusSeconds(45)
        fun scope(sequence: Long) = DriveEventScope(task, sequence, true, "t1", TabProfileKind.PRIVATE, "session")
        fun decision(sequence: Long, version: Int) = DriveTaskEvent.Decision(scope(sequence), DecisionRequest(task,
            DecisionRef("d$sequence"), 1, "a".repeat(64), DecisionTier.TAP_ONCE, "Send file?", "t1", TabProfileKind.PRIVATE,
            version, "https://fixture.invalid", null, null, null, null, end, "Sends the file to this site", true, sessionRef = "session"))
        fun receipt(sequence: Long, of: DriveTaskEvent.Decision) = DriveTaskEvent.Receipt(scope(sequence), of.request.ref, 1,
            of.request.digest, ReceiptState.CONFIRMED, null, null, of.request.site, "receipt")
        fun life(from: Long, version: Int): List<DriveTaskEvent> {
            val decision = decision(from + 4, version)
            return listOf(DriveTaskEvent.Message(scope(from), ari.ref, "Private"),
                DriveTaskEvent.HandOver(scope(from + 1), listOf("Sign in"), "Your turn"),
                DriveTaskEvent.Report(scope(from + 2), ResearchReport("Main", "Claim", 1, 1)),
                DriveTaskEvent.Assessment(scope(from + 3), AssessmentKind.CONCERN, false, end), decision, receipt(from + 5, decision),
                // The host keeps one sequence for the Security status of every document.
                DriveTaskEvent.SecurityStatus(scope(50).copy(generation = 7, tabVersion = version)))
        }
        fun live(profile: TabProfileKind?, version: Int, events: List<DriveTaskEvent>) = DriveTaskSnapshot(task, "Application",
            DriveTaskHeaderState.Planning, sessionRef = "session", participants = listOf(ari), generation = 7, events = events,
            liveTabs = listOfNotNull(profile?.let { DriveLiveTab("t1", it, version, "https://fixture.invalid") }))
        val first = life(1, 1)
        val between = DriveTaskEvent.Message(scope(10), ari.ref, "Arrives after the tab left Private")
        val third = life(20, 3)
        val waiting = decision(26, 3)
        // The host may send these late, but they name the version or the decision of an earlier life.
        val late = decision(31, 1)
        val stale = listOf(decision(30, 2), late, receipt(32, late), receipt(33, first[4] as DriveTaskEvent.Decision))
        for (gap in listOf(TabProfileKind.PERSONAL, null)) {
            val state = DriveTaskState()
            assertEquals(first, state.update(live(TabProfileKind.PRIVATE, 1, first), now))
            assertTrue(state.update(live(gap, 2, first + between), now).isEmpty())
            val again = live(TabProfileKind.PRIVATE, 3, first.dropLast(1) + between + third + waiting + stale)
            val shown = (third + waiting).sortedBy { it.scope.sequence }
            assertEquals("After $gap", shown, state.update(again, now))
            assertTrue(shown.all { state.currentEvent(it, again, now) })
            assertTrue((first + between + stale).none { state.currentEvent(it, again, now) })
            assertTrue(DecisionPresses().claim(waiting.request, state.decisionSnapshot(waiting, again, now), now))
            assertNull(state.decisionSnapshot(late, again, now))
            // Navigation stays in the same life. A second close retires this life as well.
            val moved = again.copy(liveTabs = again.liveTabs.map { it.copy(version = 4) })
            assertEquals(shown, state.update(moved, now))
            state.update(live(gap, 5, moved.events), now)
            val fresh = DriveTaskEvent.Message(scope(40), ari.ref, "Fifth")
            assertEquals(listOf(fresh), state.update(live(TabProfileKind.PRIVATE, 6, moved.events + fresh), now))
        }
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

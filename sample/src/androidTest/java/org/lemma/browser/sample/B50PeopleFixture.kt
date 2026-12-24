// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

class B50PeopleFixture : GuardedBrowserFixtureTest() {
    fun testQuestionsWorkersAndRetiredControls() {
        instrumentation.runOnMainSync {
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(instrumentation.targetContext, width, font)
                val host = B50FixtureHost()
                var now = Instant.parse("2026-12-14T00:00:00Z")
                val ari = ParticipantRef("worker-ari")
                val scope = DriveEventScope(host.task, 1)
                val question = DriveTaskEvent.Question(scope, "q1", ari, "Which transcript?",
                    listOf("Current", "Previous"), true, true, now.plusSeconds(60))
                fun card(q: DriveTaskEvent.Question) = QuestionCard.view(context, q, "Ari", { now }, { true }) {
                    host.send(host.task, it, listOf(ari), q.ref)
                }
                val active = card(question)
                b50Layout(active, width)
                check("No reply leaves this field open." in b50Labels(active))
                check(b50Button(active, "Current").performClick())
                check(host.messages.isEmpty())
                val send = b50Button(active, "Send answer")
                check(send.performClick())
                send.performClick()
                check(host.messages == listOf(Triple("Current", listOf(ari), "q1")))
                check(b50Views(card(question.copy(state = QuestionState.REPLACED))).none { it is Button })
                now = question.endsAt
                check(b50Views(card(question)).none { it is Button })
                val invite = WorkerInvitation("photo", "Photo only", "Cropped photo", now.plusSeconds(60), "Synthetic prompt")
                val worker = WorkerCards.invitation(context, invite, { now }, { true })
                check("Access · No browser control" in b50Labels(worker))
                val join = ParticipantJoin(JoinRef("join"), "Photo", "Main Claude", listOf("Photo"), listOf("Crop"),
                    now.plusSeconds(60), true)
                val found = WorkerCards.join(context, join, { now }, { true }) { allow, done ->
                    host.confirmParticipant(join.ref, allow, done)
                }
                val unlock = b50Button(found, "Unlock to add")
                unlock.performClick()
                unlock.performClick()
                check(host.joins == listOf(join.ref to true))
                check(b50Views(WorkerCards.join(context, join.copy(waiting = false), { now }, { true }) { _, _ ->
                    error("Replaced join acted")
                }).none { it is Button })
            }
        }
    }

    fun testMountedQuestionsRouteToEachCurrentAuthor() {
        val test = instrumentation
        val host = B50FixtureHost()
        val end = Instant.now().plusSeconds(120)
        val participants = listOf(ParticipantRole.MAIN, ParticipantRole.WORKER, ParticipantRole.WORKSPACE,
            ParticipantRole.REVIEWER).map { role ->
            DriveParticipant(ParticipantRef("participant-${role.name}"), role.label, role, listOf("Task"), end)
        }
        val questions = participants.mapIndexed { i, participant ->
            DriveTaskEvent.Question(DriveEventScope(host.task, i + 1L), "q$i", participant.ref,
                "Question from ${participant.name}", listOf("Reply $i"), false, false, end)
        }
        val original = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.Planning,
            participants = participants, events = questions)
        var live = original
        b50WithTask(test, activity, host, { live }) { wrapper ->
            b50Await(test, "all four authenticated question authors") {
                val labels = b50Labels(wrapper)
                questions.all { it.question in labels && it.choices.single() in labels }
            }
            B34CompanionFixture.onUi(test) {
                for ((i, question) in questions.withIndex()) {
                    val button = b50Button(wrapper, question.choices.single())
                    val author = participants[i]
                    for (changed in listOf(author.copy(active = false), author.copy(endsAt = Instant.EPOCH),
                        author.copy(ref = ParticipantRef("replacement")))) {
                        live = original.copy(participants = participants - author + changed)
                        button.performClick()
                        check(host.messages.size == i)
                    }
                    live = original
                    check(button.performClick())
                    check(host.messages.size == i + 1)
                    check(host.messages.last() == Triple("Reply $i", listOf(question.from), question.ref))
                }
                check(host.decisions.isEmpty() && host.appointments.isEmpty() && host.cases.isEmpty())
            }
        }
    }

    fun testMountedSecurityClarificationRequiresTheSameLiveAppointment() {
        val test = instrumentation
        val host = B50FixtureHost()
        val end = Instant.now().plusSeconds(120)
        val author = DriveParticipant(ParticipantRef("security"), "Reviewer A", ParticipantRole.SECURITY,
            listOf("Redacted cases"), end)
        val other = author.copy(ref = ParticipantRef("other-security"))
        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")
        val scope = DriveEventScope(host.task, 1, true, tab.ref, tab.profile, "session", end,
            generation = 7, tabVersion = tab.version)
        val appointment = SecurityAppointment(NominationRef("appointment"), "Security", author.name, "Review",
            listOf("This task"), listOf("Redacted"), end, false)
        val status = DriveTaskEvent.SecurityStatus(scope, author, appointment = appointment)
        val question = DriveTaskEvent.Question(scope.copy(sequence = 2), "clarify", author.ref, "Is this the destination?",
            listOf("Yes", "No"), false, true, end, securityNomination = appointment.ref)
        val invalid = listOf(
            question.copy(from = other.ref),
            question.copy(securityNomination = null),
            question.copy(securityNomination = NominationRef("previous")),
            question.copy(clarification = false, securityNomination = null),
        ).mapIndexed { i, event ->
            event.copy(scope = scope.copy(sequence = i + 3L), ref = "invalid-$i", question = "Blocked question $i")
        }
        val message = DriveTaskEvent.Message(scope.copy(sequence = 9), author.ref, "Ordinary Security chat")
        val original = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedTabs(1, 1),
            sessionRef = scope.sessionRef, participants = listOf(author, other), liveTabs = listOf(tab),
            events = listOf(status, question, message) + invalid, generation = scope.generation)
        var live = original
        b50WithTask(test, activity, host, { live }) { wrapper ->
            b50Await(test, "one verified Security clarification in the task thread") {
                "Send answer" in b50Labels(wrapper)
            }
            B34CompanionFixture.onUi(test) {
                val labels = b50Labels(wrapper)
                check(question.question in labels && "Clarification · ${author.name}" in labels)
                check(invalid.none { it.question in labels } && message.text !in labels)
                check("Choose who receives your reply." in labels)
                check(b50Button(wrapper, "Yes").performClick())
                check(host.messages.isEmpty())
                val send = b50Button(wrapper, "Send answer")
                fun changedStatus(value: DriveTaskEvent.SecurityStatus) = original.copy(events = listOf(value, question))
                val replacement = appointment.copy(ref = NominationRef("replacement"))
                for (changed in listOf(
                    changedStatus(status.copy(appointment = replacement)),
                    changedStatus(status.copy(appointment = appointment.copy(endsAt = Instant.EPOCH))),
                    changedStatus(status.copy(participant = other)),
                    original.copy(participants = listOf(author.copy(active = false))),
                    original.copy(liveTabs = listOf(tab.copy(version = 2))),
                    original.copy(sessionRef = "changed"),
                    original.copy(events = listOf(question)),
                )) {
                    live = changed
                    send.performClick()
                    check(host.messages.isEmpty())
                }
                live = original
                check(send.performClick())
                send.performClick()
                check(host.messages.single() == Triple("Yes", emptyList<ParticipantRef>(), question.ref))
                check(host.joins.isEmpty() && host.appointments.isEmpty() && host.decisions.isEmpty() && host.cases.isEmpty())
                val owner = DriveTaskEvent.Message(scope.copy(sequence = 10), null, "Owner after revocation")
                live = original.copy(participants = listOf(other), events = original.events + owner)
            }
            b50Await(test, "retired Security messages cannot appear under the Owner's name") {
                val labels = b50Labels(wrapper)
                "Owner after revocation" in labels && message.text !in labels && question.question !in labels
            }
        }
    }

    fun testMountedQuestionsKeepTheirOriginalVersionAndGenerationAcrossRedraws() {
        val test = instrumentation
        val host = B50FixtureHost()
        val end = Instant.now().plusSeconds(120)
        val worker = DriveParticipant(ParticipantRef("worker"), "Ari", ParticipantRole.WORKER, listOf("File"), end)
        val security = DriveParticipant(ParticipantRef("security"), "Sam", ParticipantRole.SECURITY,
            listOf("Redacted cases"), end)
        val appointment = SecurityAppointment(NominationRef("appointment"), "Security", security.name, "Review",
            listOf("This task"), listOf("Redacted"), end, false)
        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 5, "https://fixture.invalid")
        fun snapshot(version: Int, generation: Long): DriveTaskSnapshot {
            val scope = DriveEventScope(host.task, 1, true, tab.ref, tab.profile, "session", end, generation, version)
            val id = "$version/$generation"
            val status = DriveTaskEvent.SecurityStatus(scope, security, appointment = appointment)
            val ordinary = DriveTaskEvent.Question(scope.copy(sequence = 2), "worker-$id", worker.ref,
                "File $id?", listOf("Reply $id"), false, false, end)
            val clarification = DriveTaskEvent.Question(scope.copy(sequence = 3), "security-$id", security.ref,
                "Destination $id?", listOf("Yes", "No"), false, true, end, securityNomination = appointment.ref)
            return DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedTabs(1, 1),
                sessionRef = scope.sessionRef, participants = listOf(worker, security),
                liveTabs = listOf(tab.copy(version = version)), events = listOf(status, ordinary, clarification),
                generation = generation)
        }
        var live = snapshot(5, 7)
        b50WithTask(test, activity, host, { live }) { wrapper ->
            fun mounted(id: String) = b50Await(test, "both current questions $id") {
                val labels = b50Labels(wrapper)
                "Reply $id" in labels && "Destination $id?" in labels && "Send answer" in labels
            }
            fun redraw(id: String, replacement: DriveTaskSnapshot) {
                mounted(id)
                val old = B34CompanionFixture.onUi(test) {
                    check(b50Button(wrapper, "Yes").performClick())
                    val buttons = listOf(b50Button(wrapper, "Reply $id"), b50Button(wrapper, "Send answer"))
                    // Retain all three original carriers while only the live binding changes.
                    live = replacement.copy(events = live.events)
                    buttons.forEach { it.performClick() }
                    check(host.messages.isEmpty())
                    buttons
                }
                b50Await(test, "original cards detached after $id") {
                    val labels = b50Labels(wrapper)
                    old.none { it.isAttachedToWindow } && "File $id?" !in labels && "Destination $id?" !in labels &&
                        "Reply $id" !in labels && "Send answer" !in labels && "Yes" !in labels
                }
                B34CompanionFixture.onUi(test) {
                    old.forEach { it.performClick() }
                    check(host.messages.isEmpty())
                    live = replacement
                }
            }
            redraw("5/7", snapshot(6, 7))
            redraw("6/7", snapshot(6, 8))
            mounted("6/8")
            B34CompanionFixture.onUi(test) {
                check(b50Button(wrapper, "Reply 6/8").performClick())
                check(b50Button(wrapper, "Yes").performClick())
                check(b50Button(wrapper, "Send answer").performClick())
                check(host.messages == listOf(Triple("Reply 6/8", listOf(worker.ref), "worker-6/8"),
                    Triple("Yes", emptyList<ParticipantRef>(), "security-6/8")))
                check(host.decisions.isEmpty() && host.appointments.isEmpty() && host.cases.isEmpty())
            }
        }
    }

    fun testParticipantsAndSecuritySheetsCloseBeforeTheirActionStarts() {
        val test = instrumentation
        val end = Instant.now().plusSeconds(120)
        val worker = DriveParticipant(ParticipantRef("worker"), "Ari", ParticipantRole.WORKER, listOf("File"), end)
        val security = DriveParticipant(ParticipantRef("security"), "Sam", ParticipantRole.SECURITY, listOf("Redacted cases"), end)
        val actions = mutableListOf<Pair<String, Boolean>>()
        val page = activity.window
        fun sheet(control: String) = WindowInspector.getGlobalWindowViews().singleOrNull { root ->
            root !== page.decorView && b50Views(root).any { it is Button && it.isShown && it.text.toString() == control }
        }
        val host = object : B50FixtureHost() {
            override fun revokeParticipant(participant: ParticipantRef) {
                actions += participant.value to (sheet("Revoke") == null)
            }
            override fun confirmAppointment(nomination: NominationRef, allow: Boolean, done: (DecisionOutcome) -> Unit) {
                actions += nomination.value to (sheet("Decline") == null)
                super.confirmAppointment(nomination, allow, done)
            }
        }
        val tab = DriveLiveTab("t1", TabProfileKind.PRIVATE, 1, "https://fixture.invalid")
        val scope = DriveEventScope(host.task, 1, true, tab.ref, tab.profile, "session", end, 7, tab.version)
        val appointment = SecurityAppointment(NominationRef("appointment"), "Security", security.name, "Review",
            listOf("This task"), listOf("Redacted"), end, true)
        val status = DriveTaskEvent.SecurityStatus(scope, security, appointment = appointment)
        val live = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedTabs(1, 1), sessionRef = "session",
            participants = listOf(worker, security), liveTabs = listOf(tab), events = listOf(status), generation = 7)
        b50WithTask(test, activity, host, { live }) { wrapper ->
            b50Await(test, "the task composer") { "Participants" in b50Labels(wrapper) }
            B34CompanionFixture.onUi(test) { check(b50Button(wrapper, "Participants").performClick()) }
            b50Await(test, "the Participants sheet in front") { sheet("Revoke")?.hasWindowFocus() == true }
            B34CompanionFixture.onUi(test) {
                val revoke = b50Views(checkNotNull(sheet("Revoke"))).filterIsInstance<Button>().first { it.text.toString() == "Revoke" }
                repeat(2) { revoke.performClick() }
                check(actions == listOf(worker.ref.value to true))
                check(b50Button(wrapper, "@").performClick())
            }
            fun picker() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::b50Views)
                .filterIsInstance<ListView>().singleOrNull { it.isShown && "Security · Review status" in b50Labels(it) }
            b50Await(test, "the role picker") { picker() != null }
            B34CompanionFixture.onUi(test) {
                val list = checkNotNull(picker())
                val row = (0 until list.childCount).single { "Security · Review status" in b50Labels(list.getChildAt(it)) }
                val position = list.firstVisiblePosition + row
                check(list.performItemClick(list.getChildAt(row), position, list.getItemIdAtPosition(position)))
            }
            b50Await(test, "the Security sheet in front") { sheet("Decline")?.hasWindowFocus() == true }
            B34CompanionFixture.onUi(test) {
                val decline = b50Button(checkNotNull(sheet("Decline")), "Decline")
                actions.clear()
                repeat(2) { decline.performClick() }
                check(actions == listOf(appointment.ref.value to true))
            }
        }
    }

    fun testMentionRoutesOnlyToTheSelectedWorkerWithoutChangingScope() {
        val test = instrumentation
        val ari = ParticipantRef("worker-ari")
        val main = ParticipantRef("main")
        val host = object : B50FixtureHost() {
            val participants = listOf(
                DriveParticipant(main, "Claude", ParticipantRole.MAIN, listOf("Task brief"), null),
                DriveParticipant(ari, "Ari", ParticipantRole.WORKER, listOf("Photo only"), null),
                DriveParticipant(ParticipantRef("worker-sam"), "Sam", ParticipantRole.WORKER, listOf("Transcript only"), null),
            )
            fun snapshot() = DriveTaskSnapshot(task, "Application", DriveTaskHeaderState.Planning, participants = participants)
            fun scopes() = snapshot().participants.associate { it.ref to it.scope.toList() }
            val scopesAtSend = mutableListOf<Map<ParticipantRef, List<String>>>()
            override fun send(task: DriveTaskRef, text: String, to: List<ParticipantRef>, answerTo: String?) {
                scopesAtSend += scopes()
                super.send(task, text, to.toList(), answerTo)
            }
        }
        val before = host.scopes()
        b50WithTask(test, activity, host, host::snapshot) { wrapper ->
            fun composer() = b50Views(wrapper).filterIsInstance<EditText>().single {
                it.isShown && it.hint?.toString() == "Message task"
            }
            fun send() = b50Views(wrapper).filterIsInstance<Button>().single {
                it.isShown && it.text.toString() == "Send"
            }
            fun picker() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::b50Views)
                .filterIsInstance<ListView>().singleOrNull { list ->
                    list.isShown && b50Labels(list).containsAll(listOf("Ari · Worker", "Sam · Worker"))
                }
            b50Await(test, "default recipient in the live task composer") {
                "Your reply goes to Main." in b50Labels(wrapper)
            }
            B34CompanionFixture.onUi(test) { composer().setText("Check the photo@") }
            b50Await(test, "two named workers in the role picker") { picker() != null }
            B34CompanionFixture.onUi(test) {
                val list = checkNotNull(picker())
                val row = (0 until list.childCount).single { "Ari · Worker" in b50Labels(list.getChildAt(it)) }
                val position = list.firstVisiblePosition + row
                check(list.performItemClick(list.getChildAt(row), position, list.getItemIdAtPosition(position)))
            }
            b50Await(test, "selected recipient and no remaining mention syntax") {
                picker() == null && "Your reply goes to Ari." in b50Labels(wrapper) && composer().text.toString() == "Check the photo"
            }
            B34CompanionFixture.onUi(test) {
                check(host.messages.isEmpty() && host.scopes() == before)
                check(send().isEnabled && send().performClick())
                check(host.messages.single() == Triple("Check the photo", listOf(ari), null))
                check(host.scopesAtSend.single() == before && host.scopes() == before)
                check(host.joins.isEmpty() && host.appointments.isEmpty() && host.cases.isEmpty() && host.decisions.isEmpty())
                check("Your reply goes to Main." in b50Labels(wrapper))
                composer().setText("Separate task reply")
                check(send().isEnabled && send().performClick())
                check(host.messages.size == 2 && host.messages.last() == Triple("Separate task reply", listOf(main), null))
                check(host.scopesAtSend.last() == before && host.scopes() == before)
            }
        }
    }
}

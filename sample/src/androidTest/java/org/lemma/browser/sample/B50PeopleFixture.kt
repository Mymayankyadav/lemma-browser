// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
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

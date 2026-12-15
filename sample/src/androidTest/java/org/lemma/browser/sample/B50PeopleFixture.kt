// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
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
}

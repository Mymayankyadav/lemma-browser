// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
import android.widget.TextView
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import java.time.Instant

class B50SecurityFixture : GuardedBrowserFixtureTest() {
    fun testMountedSecurityStatusCountsDownAndExpiresWithOneSnapshot() {
        val test = instrumentation
        val owner = activity
        val host = B50FixtureHost()
        // Start the deadline when the pane first reads the host. All later reads
        // return the same participants, events and tab bindings.
        val snapshot by lazy {
            val endsAt = Instant.now().plusSeconds(8)
            val participant = DriveParticipant(ParticipantRef("security"), "Security", ParticipantRole.SECURITY,
                listOf("Assessment only"), endsAt)
            val status = DriveTaskEvent.SecurityStatus(DriveEventScope(host.task, 1), participant = participant,
                appointment = SecurityAppointment(NominationRef("appointment"), "Provider", "Verified connection",
                    "Review scope", listOf("Redacted case"), listOf("Enumerated facts"), endsAt, false))
            DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.Planning,
                participants = listOf(participant), events = listOf(status))
        }
        b50WithTask(test, owner, host, { snapshot }) { wrapper ->
            fun seconds(text: String, prefix: String) =
                text.removePrefix(prefix).removeSuffix(" seconds left").toIntOrNull()
            b50Await(test, "live Security countdown") {
                b50Labels(wrapper).any { it.startsWith("Active · ") && seconds(it, "Active · ") != null }
            }
            val (mounted, initial) = B34CompanionFixture.onUi(test) {
                val label = b50Views(wrapper).filterIsInstance<TextView>().single { it.text.startsWith("Active · ") }
                label to checkNotNull(seconds(label.text.toString(), "Active · "))
            }
            b50Await(test, "less time on the same attached status") {
                val left = seconds(mounted.text.toString(), "Active · ")
                mounted.isAttachedToWindow && left != null && left in 1 until initial &&
                    b50Labels(wrapper).any { it.startsWith("Ends · ") && seconds(it, "Ends · ") == left }
            }
            b50Await(test, "inactive Security after expiry") {
                val labels = b50Labels(wrapper)
                "Not active" in labels && "Ends · Expired" in labels && labels.none { it.startsWith("Active · ") }
            }
            B34CompanionFixture.onUi(test) {
                check(host.appointments.isEmpty() && host.cases.isEmpty() && host.decisions.isEmpty())
            }
        }
    }

    fun testRedactedPreviewAndScreenLockAppointmentAtLargeText() {
        instrumentation.runOnMainSync {
            val now = Instant.parse("2026-12-14T00:00:00Z")
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(instrumentation.targetContext, width, font)
                val host = B50FixtureHost()
                val scope = DriveEventScope(host.task, 1)
                val status = DriveTaskEvent.SecurityStatus(scope,
                    invitation = SecurityInvitation("Synthetic prompt", now.plusSeconds(60)),
                    appointment = SecurityAppointment(NominationRef("nomination"), "Provider", "Verified connection",
                        "Review scope", listOf("Redacted case"), listOf("Enumerated facts"), now.plusSeconds(900), true))
                var claimed = false
                val card = SecurityCards.view(context, status, host, { now }, { true },
                    { if (claimed) false else { claimed = true; true } })
                b50Layout(card, width)
                check(b50Labels(card).containsAll(listOf("Optional · Assessment only", "Browser access · None",
                    "File access · None", "Can approve · No")))
                val unlock = b50Button(card, "Unlock to appoint")
                unlock.performClick()
                unlock.performClick()
                check(host.appointments == listOf(NominationRef("nomination") to true))
                val preview = SecurityCasePreview(CaseRef("redacted"), SecurityGoal.APPLICATION, SecurityOperation.UPLOAD,
                    listOf(SecurityObservation.SCOPE_UNCLEAR), SecurityDestination.EXPECTED_SITE, now.plusSeconds(60), true)
                val case = DriveTaskEvent.SecurityCase(scope.copy(sequence = 2), preview)
                claimed = false
                val ask = SecurityCards.view(context, case, host, { now }, { true },
                    { if (claimed) false else { claimed = true; true } })
                b50Layout(ask, width)
                check("No names, files or screenshots included." in b50Labels(ask))
                check(b50Labels(ask).none { it.contains("redacted") || it.contains("Synthetic prompt") })
                val send = b50Button(ask, "Send this case")
                send.performClick()
                send.performClick()
                check(host.cases == listOf(preview.ref) && host.decisions.isEmpty())
                val assessment = DriveTaskEvent.Assessment(scope.copy(sequence = 3), AssessmentKind.NO_OBJECTION,
                    true, now.plusSeconds(60), receivedAt = now)
                val noObjection = SecurityCards.view(context, assessment, host)
                check("No objection. The step still needs its own decision." in b50Labels(noObjection))
                check(b50Views(noObjection).none { it is Button })
                val late = SecurityCards.view(context, assessment.copy(receivedAt = assessment.endsAt), host)
                check("No answer from Security. Nothing ran." in b50Labels(late))
            }
        }
    }
}

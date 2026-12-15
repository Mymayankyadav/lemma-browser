// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
import org.lemma.browser.shell.companion.drive.*
import java.time.Instant

class B50SecurityFixture : GuardedBrowserFixtureTest() {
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

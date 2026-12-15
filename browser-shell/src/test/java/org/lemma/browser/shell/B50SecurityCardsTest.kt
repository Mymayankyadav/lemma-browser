// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.companion.drive.*
import java.time.Instant

class B50SecurityCardsTest {
    private val now = Instant.parse("2026-12-14T00:00:00Z")
    private val scope = DriveEventScope(DriveTaskRef("fixture-task"), 1)
    private val assessment = DriveTaskEvent.Assessment(scope, AssessmentKind.NO_OBJECTION,
        verified = true, endsAt = now.plusSeconds(120), receivedAt = now)

    @Test fun everyAssessmentUsesStructuredOwnerSafeCopy() {
        assertEquals("No objection. The step still needs its own decision.", SecurityCards.assessmentText(assessment))
        assertEquals(AssessmentFact.DESTINATION.question, SecurityCards.assessmentText(
            assessment.copy(kind = AssessmentKind.NEED_FACT, fact = AssessmentFact.DESTINATION)))
        assertEquals("Concern · Destination is unclear", SecurityCards.assessmentText(
            assessment.copy(kind = AssessmentKind.CONCERN, reason = AssessmentReason.DESTINATION_UNCLEAR)))
        assertEquals("Your turn. Nothing ran.", SecurityCards.assessmentText(assessment.copy(kind = AssessmentKind.OWNER_ONLY)))
        for (bad in listOf(assessment.copy(kind = AssessmentKind.MISSING), assessment.copy(kind = AssessmentKind.LATE),
            assessment.copy(kind = AssessmentKind.UNVERIFIED), assessment.copy(verified = false),
            assessment.copy(receivedAt = assessment.endsAt), assessment.copy(receivedAt = null),
            assessment.copy(kind = AssessmentKind.NEED_FACT), assessment.copy(kind = AssessmentKind.CONCERN))) {
            assertEquals("No answer from Security. Nothing ran.", SecurityCards.assessmentText(bad))
        }
    }

    @Test fun casePreviewOnlyContainsEnumeratedFields() {
        val secret = "secret name file https://fixture.invalid"
        val case = SecurityCasePreview(CaseRef(secret), SecurityGoal.APPLICATION, SecurityOperation.UPLOAD,
            listOf(SecurityObservation.SCOPE_UNCLEAR), SecurityDestination.EXPECTED_SITE, now.plusSeconds(120), true)
        val rows = SecurityPreview.fields(case)
        assertEquals(listOf("Goal", "Operation", "Observation", "Destination"), rows.map { it.first })
        assertEquals(listOf("Prepare application", "Upload", "Scope unclear", "Expected site"), rows.map { it.second })
        assertFalse(rows.toString().contains(secret))
    }
}

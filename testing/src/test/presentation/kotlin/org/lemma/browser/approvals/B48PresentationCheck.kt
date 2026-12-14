// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.approval.b48ActionLabel
import org.lemma.browser.agent.approval.isB48Point

object B48PresentationCheck {
    @JvmStatic fun main(args: Array<String>) {
        val shot = ScreenshotRef("s3")
        val point = ScreenPoint(12, 34)
        val end = ScreenPoint(80, 90)
        val steps = listOf(
            DriveStep.PointTap(shot, point) to "Tap on the page",
            DriveStep.PointDrag(shot, point, end) to "Drag on the page",
            DriveStep.PointScroll(shot, point, 0, 400) to "Scroll part of the page",
            DriveStep.Key(DriveKey.ENTER) to "Press Enter",
            DriveStep.TypeFocused("fixture text") to "Type in the focused field",
            DriveStep.Wait(800) to "Wait",
        )
        val audited = mutableListOf<DriveAuditEvent>()
        val log = DriveActivityLog { audited += it }
        for ((step, expected) in steps) {
            val summary = checkNotNull(B48StepSummary.from(step))
            check(summary.kind == step.kind)
            check(b48ActionLabel(summary.kind, summary.key) == expected)
            val event = DriveAuditEvent(step.kind, "t1", null, StepOutcome.APPLIED)
            log.record(event, summary.key)
            check(log.steps.last().label == expected && audited.last() === event)
            if (step.kind.isB48Point()) {
                check(summary.screenshot == shot && summary.point == point)
                check(summary.end == if (step is DriveStep.PointDrag) end else null)
            } else {
                check(summary.screenshot == null && summary.point == null && summary.end == null)
            }
        }
        for (key in DriveKey.entries) {
            val summary = checkNotNull(B48StepSummary.from(DriveStep.Key(key)))
            check(summary.key == key)
            check(b48ActionLabel(summary.kind, summary.key) == "Press ${key.wireName}")
        }
        check(DriveActivityEntry(StepKind.KEY, null, StepOutcome.BLOCKED).label == "Press key")
        check(b48ActionLabel(StepKind.CLICK) == null)
        check(B48StepSummary.from(DriveStep.Back) == null)
        check(runCatching {
            log.record(DriveAuditEvent(StepKind.CLICK, "t1", null, StepOutcome.APPLIED), DriveKey.ENTER)
        }.isFailure)
        check(audited.size == steps.size)
        println("B48 presentation checks passed")
    }
}

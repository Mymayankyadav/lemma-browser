// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.StepControl
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.TargetRect
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.approval.b48ActionLabel
import org.lemma.browser.agent.UnprovedNames
import org.lemma.browser.agent.approval.b48PressedButton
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
        // Enter follows the control it presses: the sheet names the button beside the field.
        val field = StepTarget(ElementRef("1-2-3:1", "e1"), "textbox", "Email", "email", false, null, "post", emptyList(),
            true, TargetRect(0f, 0f, 9f, 9f), reached = StepControl("button", "Subscribe"))
        check(b48PressedButton(StepKind.KEY, field) == "Subscribe")
        check(b48PressedButton(StepKind.KEY, field.copy(reached = StepControl("button", ""))) == "No name")
        check(b48PressedButton(StepKind.KEY, field.copy(reached = null)) == null)
        check(b48PressedButton(StepKind.POINT_DRAG, field) == null)
        // A name that is not proved is never on the sheet.
        val other = UnprovedNames(listOf("Subscribe"))
        val unconfirmed = "The name could not be confirmed"
        check(b48PressedButton(StepKind.KEY, field.copy(reached = StepControl("button", "", other))) == unconfirmed)
        check(b48PressedButton(StepKind.KEY, field.copy(reached = StepControl("button", "Go", other))) == "Go")
        for (kind in listOf(StepKind.KEY, StepKind.CLICK, StepKind.POINT_TAP)) {
            val button = field.copy(role = "button", name = "", reached = null, unproved = other)
            check(b48PressedButton(kind, button) == unconfirmed)
            check(b48PressedButton(kind, button.copy(unproved = UnprovedNames(emptyList(), cleared = false))) == unconfirmed)
            check(b48PressedButton(kind, button.copy(unproved = null)) == null)
            check(b48PressedButton(kind, button.copy(name = "Go")) == null)
        }
        check(DriveActivityEntry(StepKind.KEY, null, StepOutcome.BLOCKED).label == "Press key")
        check(b48ActionLabel(StepKind.CLICK) == null)
        check(B48StepSummary.from(DriveStep.Back) == null)
        check(runCatching {
            log.record(DriveAuditEvent(StepKind.CLICK, "t1", null, StepOutcome.APPLIED), DriveKey.ENTER)
        }.isFailure)
        check(audited.size == steps.size)

        // Part F Done 4: with the host's v12 look on, the ripple, the crop and the new labels use its tokens; with it
        // off (null), exactly the colours they had before, whichever palette the chrome is in.
        val v12 = B48V12Look(surface = 0xFFFFFFFF.toInt(), sunken = 0xFFF0EEE6.toInt(), accent = 0xFFA8476D.toInt(),
            text = 0xFF141413.toInt(), muted = 0xFF5E5D59.toInt())
        val v12Night = B48V12Look(surface = 0xFF30302E.toInt(), sunken = 0xFF1F1E1D.toInt(), accent = 0xFFD885A2.toInt(),
            text = 0xFFFAF9F5.toInt(), muted = 0xFFC2C0B6.toInt())
        val palettes = listOf(LemmaTokens.warmPaper, LemmaTokens.v8Palette(BrowserSurfaceTheme.DAY, false),
            LemmaTokens.v8Palette(BrowserSurfaceTheme.NIGHT, true))
        for (palette in palettes) {
            val off = B48SurfaceLook.resolve(palette, null)
            check(off == B48SurfaceColors(ring = palette.trustAi.toInt(), ringHalo = palette.surfaceRaised.toInt(),
                crosshair = palette.trustAi.toInt(), crosshairHalo = palette.surfaceRaised.toInt(),
                cropGround = palette.surfaceSunken.toInt(), text = palette.textPrimary.toInt(), muted = palette.textSecondary.toInt())) {
                "v12Look off keeps the existing colours: $off"
            }
            for (look in listOf(v12, v12Night)) {
                val on = B48SurfaceLook.resolve(palette, look)
                check(on == B48SurfaceColors(ring = look.accent, ringHalo = look.surface, crosshair = look.accent,
                    crosshairHalo = look.surface, cropGround = look.sunken, text = look.text, muted = look.muted)) {
                    "v12Look on uses the v12 tokens: $on"
                }
                check(on != off) { "the v12 colours must differ from the existing ones" }
            }
        }
        println("B48 presentation checks passed")
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.approvals.B48ApprovalVisual
import org.lemma.browser.approvals.B48V12Look
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.approvals.PointCrop
import org.lemma.browser.approvals.PointRipple

/** Device-only screenshot fixture of the production passive overlay and masked point crop.
 * Synthetic pixels only; no real site, credentials, or device data.
 */
object B48PointSurfaceScreenshotFixture {
    fun verify(context: Context, dark: Boolean) {
        val configuration = Configuration(context.resources.configuration).apply {
            densityDpi = 160
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val phone = context.createConfigurationContext(configuration)
        val palettes = if (dark) listOf(LemmaTokens.warmGraphite, LemmaTokens.v8WarmGraphite)
            else listOf(LemmaTokens.warmPaper, LemmaTokens.v8WarmPaper)
        for (palette in palettes) {
            verifyRipple(phone, palette)
            verifyCrop(phone, palette)
            verifyV12(phone, palette)
        }
    }

    /** Part F Done 4: with the host's v12 tokens the ripple and the crop draw them; the same views without them draw the palette's own. */
    private fun verifyV12(context: Context, palette: LemmaColors) {
        val look = B48V12Look(surface = 0xFFFFFFFF.toInt(), sunken = 0xFFF0EEE6.toInt(), accent = 0xFFA8476D.toInt(),
            text = 0xFF141413.toInt(), muted = 0xFF5E5D59.toInt())
        var time = 0L
        val ripple = PointRipple(context, nowMillis = { time }, animationsEnabled = { false })
        ripple.layout(0, 0, 240, 240)
        try {
            ripple.look = look
            ripple.show(120f, 120f, null, null, palette)
            time = 599L
            capture(ripple, 240, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(140, 120) == look.accent) { "the ring takes the v12 accent" }
                check(image.getPixel(142, 120) == look.surface) { "the halo takes the v12 surface" }
            }
            ripple.look = null
            capture(ripple, 240, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(140, 120) == palette.trustAi.toInt()) { "v12Look off keeps the existing ring" }
                check(image.getPixel(142, 120) == palette.surfaceRaised.toInt())
            }
        } finally {
            ripple.clear()
        }
        val pixels = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        pixels.eraseColor(0xff777777.toInt())
        val ref = ScreenshotRef("s1")
        val screenshot = DriveScreenshot(ref, "t1", byteArrayOf(), 240, 240, 0.5f, 1L, 1L, 0, 0, 480, 480, emptyList(), pixels)
        val visual = B48ApprovalVisual(Any(), checkNotNull(B48StepSummary.from(DriveStep.PointTap(ref, ScreenPoint(0, 0)))),
            screenshot, null)
        try {
            val on = checkNotNull(PointCrop.create(context, visual, palette, look))
            capture(on, PointCrop.SIZE_DP, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(80, 80) == look.accent) { "the crosshair takes the v12 accent" }
                check(image.getPixel(20, 20) == look.sunken) { "the padding takes the v12 sunken ground" }
            }
            val off = checkNotNull(PointCrop.create(context, visual, palette))
            capture(off, PointCrop.SIZE_DP, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(80, 80) == palette.trustAi.toInt()) { "v12Look off keeps the existing crosshair" }
                check(image.getPixel(20, 20) == palette.surfaceSunken.toInt())
            }
        } finally {
            pixels.recycle()
        }
    }

    private fun verifyRipple(context: Context, palette: LemmaColors) {
        var time = 0L
        val ripple = PointRipple(context, nowMillis = { time }, animationsEnabled = { false })
        ripple.layout(0, 0, 240, 240)
        try {
            ripple.show(120f, 120f, null, null, palette)
            time = 599L
            capture(ripple, 240, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(140, 120) == palette.trustAi.toInt())
                check(image.getPixel(120, 120) == palette.surfacePage.toInt())
                check(image.getPixel(142, 120) == palette.surfaceRaised.toInt())
            }
            time = 600L
            capture(ripple, 240, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(140, 120) == palette.surfacePage.toInt())
            }
            ripple.show(40f, 80f, 200f, 80f, palette)
            capture(ripple, 240, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(120, 80) == palette.trustAi.toInt())
                check(image.getPixel(120, 90) == palette.surfacePage.toInt())
            }
            check(!ripple.isClickable && !ripple.isFocusable)
            ripple.layout(0, 0, 200, 240)
            check(ripple.visibility == View.INVISIBLE)
        } finally {
            ripple.clear()
        }
    }

    private fun verifyCrop(context: Context, palette: LemmaColors) {
        val pixels = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val maskedPixel = 0xff777777.toInt()
        pixels.eraseColor(maskedPixel)
        val ref = ScreenshotRef("s1")
        val screenshot = DriveScreenshot(ref, "t1", byteArrayOf(), 240, 240, 0.5f,
            1L, 1L, 0, 0, 480, 480, emptyList(), pixels)
        fun visual(point: ScreenPoint, id: ScreenshotRef = ref) = B48ApprovalVisual(
            Any(), checkNotNull(B48StepSummary.from(DriveStep.PointTap(id, point))), screenshot, null,
        )
        try {
            val bound = visual(ScreenPoint(120, 120))
            check(bound.canPresent)
            check(!bound.invalidated().canPresent)
            check(PointCrop.create(context, bound.invalidated(), palette) == null)
            val crop = checkNotNull(PointCrop.create(context, bound, palette))
            capture(crop, PointCrop.SIZE_DP, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(80, 80) == palette.trustAi.toInt())
                check(image.getPixel(80, 90) == palette.trustAi.toInt())
                check(image.getPixel(95, 95) == maskedPixel)
            }
            val edge = checkNotNull(PointCrop.create(context, visual(ScreenPoint(0, 0)), palette))
            capture(edge, PointCrop.SIZE_DP, palette.surfacePage.toInt()) { image ->
                check(image.getPixel(80, 80) == palette.trustAi.toInt())
                check(image.getPixel(20, 20) == palette.surfaceSunken.toInt())
                check(image.getPixel(100, 100) == maskedPixel)
            }
            check(PointCrop.create(context, visual(ScreenPoint(120, 120), ScreenshotRef("s2")), palette) == null)
            check(PointCrop.create(context, visual(ScreenPoint(240, 0)), palette) == null)
        } finally {
            pixels.recycle()
        }
        check(PointCrop.create(context, visual(ScreenPoint(120, 120)), palette) == null)
    }

    private inline fun capture(view: View, size: Int, background: Int, verify: (Bitmap) -> Unit) {
        val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, size, size)
        val screenshot = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            screenshot.eraseColor(background)
            view.draw(Canvas(screenshot))
            verify(screenshot)
        } finally {
            screenshot.recycle()
        }
    }
}

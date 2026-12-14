// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef
import kotlin.math.abs

/** Screenshot binding checks are necessary but not sufficient to authorize native input. */
internal object PointTarget {
    data class Aim(val screenshot: ScreenshotRef, val points: List<ScreenPoint>)
    data class Binding(
        val tabId: String, val navigation: Long, val documentEpoch: Long,
        val scrollX: Int, val scrollY: Int, val viewWidth: Int, val viewHeight: Int,
    )

    fun aim(step: DriveStep): Aim? = when (step) {
        is DriveStep.PointTap -> if (step.count in 1..2) Aim(step.screenshot, listOf(step.at)) else null
        is DriveStep.PointDrag -> Aim(step.screenshot, listOf(step.from, step.to))
        is DriveStep.PointScroll -> if (step.dx in -4096..4096 && step.dy in -4096..4096 &&
            (step.dx != 0 || step.dy != 0)) Aim(step.screenshot, listOf(step.at)) else null
        else -> null
    }

    fun current(screenshots: DriveScreenshots, aim: Aim, binding: Binding): DriveScreenshot? {
        val image = screenshots.get(aim.screenshot) ?: return null
        if (screenshots.latest(binding.tabId) !== image || image.ref != aim.screenshot ||
            image.tabId != binding.tabId || image.navigation != binding.navigation ||
            image.documentEpoch != binding.documentEpoch || image.viewWidth != binding.viewWidth ||
            image.viewHeight != binding.viewHeight || abs(image.scrollX.toLong() - binding.scrollX) > 2 ||
            abs(image.scrollY.toLong() - binding.scrollY) > 2 || image.pixels.isRecycled ||
            !image.scale.isFinite() || image.scale <= 0f || image.scale > 1f ||
            aim.points.isEmpty() || !aim.points.all(image::contains)) return null
        return image
    }
}

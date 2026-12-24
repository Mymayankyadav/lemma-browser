// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import android.graphics.Bitmap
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
            abs(image.scrollY.toLong() - binding.scrollY) > 2 || !validImage(image) ||
            aim.points.isEmpty() || !aim.points.all(image::contains)) return null
        return image
    }

    private fun validImage(image: DriveScreenshot): Boolean =
        image.width in 1..1568 && image.height in 1..1568 &&
            image.width.toLong() * image.height <= 1_150_000 &&
            image.viewWidth > 0 && image.viewHeight > 0 &&
            image.scale.isFinite() && image.scale > 0f && image.scale <= 1f &&
            !image.pixels.isRecycled && image.pixels.width == image.width && image.pixels.height == image.height

    /**
     * Caller supplies an unmarked, freshly masked capture from Part A at the original scale.
     * A failed read or mismatched geometry is stale, never a successful check.
     */
    fun regionsMatch(image: DriveScreenshot, fresh: Bitmap, aim: Aim): Boolean {
        if (!validImage(image) || image.ref != aim.screenshot || fresh.isRecycled ||
            fresh.width != image.width || fresh.height != image.height ||
            aim.points.isEmpty() || !aim.points.all(image::contains)) return false
        return runCatching {
            val oldPixels = IntArray(image.width * image.height)
            val newPixels = IntArray(oldPixels.size)
            image.pixels.getPixels(oldPixels, 0, image.width, 0, 0, image.width, image.height)
            fresh.getPixels(newPixels, 0, image.width, 0, 0, image.width, image.height)
            aim.points.all { RegionCheck.fresh(oldPixels, newPixels, image.width, image.height, it) }
        }.getOrDefault(false)
    }
}

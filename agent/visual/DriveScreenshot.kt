// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import android.graphics.Bitmap
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScreenshotRef

/**
 * B48 · one screenshot Claude was shown (lemma-control specs/B48.md § Screenshots).
 *
 * Part A creates it; Part B aims point steps with it. Image pixels are what Claude sees: [scale] is image pixels per
 * GeckoView pixel, so a view pixel is `imagePixel / scale`. The binding fields say which page state it shows; a point
 * step is stale when any of them differs at dispatch.
 */
class DriveScreenshot(
    val ref: ScreenshotRef,
    val tabId: String,
    /** The masked, scaled JPEG sent to Claude. */
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val scale: Float,
    val navigation: Long,
    val documentEpoch: Long,
    val scrollX: Int,
    val scrollY: Int,
    val viewWidth: Int,
    val viewHeight: Int,
    val marks: List<ScreenshotMark>,
    /** The masked, scaled pixels the JPEG was encoded from, kept for Part B's region check. Recycled on eviction. */
    val pixels: Bitmap,
) {
    fun contains(point: ScreenPoint) = point.x < width && point.y < height
}

/** A numbered mark drawn on a mapped control; [ref] is its page-map ref (`e12`). */
data class ScreenshotMark(val number: Int, val ref: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Keeps the last [DriveScreenshots.KEPT] screenshots of a Drive seat. Part A implements it; Part B reads it. */
interface DriveScreenshots {
    fun latest(tabId: String): DriveScreenshot?
    fun get(ref: ScreenshotRef): DriveScreenshot?

    companion object {
        const val KEPT = 3
    }
}

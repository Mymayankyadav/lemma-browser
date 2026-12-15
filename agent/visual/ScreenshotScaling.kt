// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import kotlin.math.floor
import kotlin.math.sqrt

/** Limits apply to the actual integer dimensions, including very narrow images. */
object ScreenshotScaling {
    const val MAX_SIDE = 1568
    const val MAX_PIXELS = 1_150_000
    const val MAX_BYTES = 1_000_000

    fun scaleFor(width: Int, height: Int): Float {
        require(width > 0 && height > 0)
        val scale = minOf(
            1.0, MAX_SIDE.toDouble() / maxOf(width, height),
            sqrt(MAX_PIXELS.toDouble() / (width.toLong() * height)),
        ).toFloat()
        // Float rounding may otherwise put an integer dimension over a limit.
        var safe = scale
        while (dimension(width, safe) > MAX_SIDE || dimension(height, safe) > MAX_SIDE ||
            dimension(width, safe).toLong() * dimension(height, safe) > MAX_PIXELS) {
            safe = java.lang.Math.nextDown(safe)
        }
        return safe
    }

    fun dimension(original: Int, scale: Float): Int =
        floor(original.toDouble() * scale).toInt().coerceAtLeast(1)

    /**
     * Try the JPEG quality ladder at each size. The caller owns the image and
     * must encode exactly the dimensions implied by [scale].
     */
    fun encode(initialScale: Float, jpeg: (scale: Float, quality: Int) -> ByteArray?): Encoded? {
        require(initialScale > 0f && initialScale <= 1f)
        var scale = initialScale
        repeat(64) {
            for (quality in 75 downTo 45 step 10) {
                val bytes = jpeg(scale, quality) ?: return null
                if (bytes.isNotEmpty() && bytes.size <= MAX_BYTES) return Encoded(scale, bytes)
            }
            scale *= 0.8f
        }
        return null
    }

    data class Encoded(val scale: Float, val jpeg: ByteArray)
}

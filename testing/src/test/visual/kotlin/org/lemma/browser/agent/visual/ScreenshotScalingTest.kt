// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

object ScreenshotScalingTest {
    @JvmStatic
    fun main(args: Array<String>) {
        check(ScreenshotScaling.scaleFor(412, 780) == 1f)
        check(ScreenshotScaling.scaleFor(1, 1) == 1f)
        check(ScreenshotScaling.scaleFor(1568, 400) == 1f)
        for ((width, height) in listOf(4000 to 1000, 1000 to 4000, 1568 to 1568,
            2000 to 3000, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1)) {
            val scale = ScreenshotScaling.scaleFor(width, height)
            val w = ScreenshotScaling.dimension(width, scale)
            val h = ScreenshotScaling.dimension(height, scale)
            check(scale in 0f..1f && w in 1..width && h in 1..height)
            check(maxOf(w, h) <= 1568 && w.toLong() * h <= 1_150_000)
        }
        val qualities = mutableListOf<Pair<Float, Int>>()
        val result = ScreenshotScaling.encode(1f) { scale, quality ->
            qualities.add(scale to quality)
            ByteArray(if (scale < 1f) 1_000_000 else 1_000_001)
        }
        check(qualities == listOf(1f to 75, 1f to 65, 1f to 55, 1f to 45, 0.8f to 75))
        check(result?.scale == 0.8f && result.jpeg.size == 1_000_000)
        check(ScreenshotScaling.encode(1f) { _, _ -> null } == null)
    }
}

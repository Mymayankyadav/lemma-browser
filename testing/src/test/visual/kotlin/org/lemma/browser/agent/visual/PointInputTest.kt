// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

object PointInputTest {
    @JvmStatic
    fun main(args: Array<String>) {
        check(PointInput.map(ScreenPoint(100, 200), 0.5f) == PointInput.ViewPoint(200f, 400f))
        check(PointInput.map(ScreenPoint(0, 0), 1f) == PointInput.ViewPoint(0f, 0f))
        check(runCatching { PointInput.map(ScreenPoint(1, 1), 0f) }.isFailure)
        check(runCatching { PointInput.map(ScreenPoint(1, 1), Float.NaN) }.isFailure)
        val start = PointInput.ViewPoint(10f, 20f)
        val end = PointInput.ViewPoint(130f, 80f)
        val path = PointInput.dragPath(start, end)
        check(path.size == 12 && path.last() == end)
        path.forEachIndexed { index, point ->
            check(abs(point.x - (10f + (index + 1) * 10f)) < 0.001f)
            check(abs(point.y - (20f + (index + 1) * 5f)) < 0.001f)
        }
        check(PointInput.dragPath(end, start).last() == start)
        check(PointInput.scrollPath(start, end, 120f, 60f) == path)
        val clipped = PointInput.scrollPath(start, end, 360f, 180f)
        check(clipped.size == 12 && clipped.last() == end)
        check(clipped.zipWithNext().all { (a, b) -> b.x > a.x && b.y > a.y })
        check(end.x - clipped[10].x > end.x - path[10].x)
        val origin = PointInput.ViewPoint(480f, 900f)
        val full = PointInput.scrollEnd(origin, -80, 1800, 0.75f)
        check(abs(full.x - (480f + 80f / 0.75f)) < 0.001f)
        check(full.y == -1500f)
        check(PointInput.scrollPath(origin, full, -80f / 0.75f, 2400f).last() == full)
        check(runCatching { PointInput.scrollEnd(origin, 0, 4097, 1f) }.isFailure)
        nestedRowBoundary()
        longScroll()
        delayedScrollSamples()
    }

    private fun delayedScrollSamples() {
        // Simulate a busy UI thread after each point in turn, including the
        // final MOVE. The dispatch time can slip, the sampled speed must not.
        val down = 4_000L
        for (stallAfter in 0..12) {
            var now = down
            var last = PointInput.scrollEventTime(down, 300, 12, 0, now)
            check(last == down)
            for (index in 1..12) {
                now += 16L + if (index - 1 == stallAfter) 96L else 0L
                now += PointInput.moveDelay(300, 12, index - 1, now - down)
                val time = PointInput.scrollEventTime(down, 300, 12, index, now)
                check(time <= now && time - last == 25L) { "Sample $index at $time, previous $last" }
                last = time
            }
            if (stallAfter == 12) now += 96L
            val up = PointInput.scrollEventTime(down, 300, 12, 12, now)
            check(up == last && up == down + 300)
        }
        check(PointInput.scrollEventTime(down, 300, 12, 1, down + 24) == down + 24)
    }

    private fun nestedRowBoundary() {
        // A 1080 x 1790 surface, 2.625 device pixels per CSS pixel, two 50 CSS px
        // rows below the nested fixture's top border. The 40% point straddles
        // the row seam when Gecko converts a touch to a ScreenIntPoint.
        val scale = sqrt(1_150_000.0 / (1080 * 1790)).toFloat()
        val shot = ScreenPoint((1080 * scale).toInt() / 2, ((1790 * scale).toInt() * 0.4).toInt())
        val boundary = 1790 * 0.25 + (2 + 2 * 50) * 2.625
        check(shot.y / scale > boundary && floor(shot.y / scale) < boundary)
        val down = PointInput.map(shot, scale)
        check(down.y < boundary && down == PointInput.ViewPoint(floor(shot.x / scale), 715f)) {
            "Classified the next row instead of Gecko's DOWN: $down"
        }
        val end = PointInput.scrollEnd(down, 0, 700, scale)
        check(end.y == down.y - 700 / scale)
        val edge = PointInput.map(ScreenPoint((1080 * scale).toInt() - 1, (1790 * scale).toInt() - 1), scale)
        check(edge.x < 1080f && edge.y < 1790f && edge.x == floor(edge.x) && edge.y == floor(edge.y))
    }

    private fun longScroll() {
        // Dispatch takes part of the interval. It must not extend every subsequent move.
        var elapsed = 0L
        val moves = (0 until 12).map { delivered ->
            elapsed += 16
            elapsed += PointInput.moveDelay(300, 12, delivered, elapsed)
            elapsed
        }
        check(moves == (1..12).map { it * 25L }) { "Scroll timings: $moves" }
        check(PointInput.moveDelay(300, 12, 0, 40) > 0)
        check(PointInput.moveDelay(300, 12, 11, 310) > 0)

        val start = PointInput.ViewPoint(540f, 814f)
        val end = PointInput.scrollEnd(start, 0, 1800, 0.8f)
        val path = PointInput.scrollPath(start, end, 0f, 2250f, 1080, 1628)
        check(path.size == 12 && path.last() == end && end.y == -1436f)
        check(path.all { it.x == start.x } && path.zipWithNext().all { (a, b) -> b.y < a.y })
        val lastMove = path[10].y - end.y
        check(lastMove > (start.y - end.y) / path.size) { "Long scroll lost release speed: $lastMove" }
        val horizontal = PointInput.scrollPath(start, PointInput.ViewPoint(2340f, 814f), -1800f, 0f, 1080, 1628)
        check(horizontal.last().x - horizontal[10].x > 1800f / horizontal.size)
        val short = PointInput.scrollEnd(start, 0, 400, 0.8f)
        check(PointInput.scrollPath(start, short, 0f, 500f, 1080, 1628) == PointInput.dragPath(start, short))
    }
}

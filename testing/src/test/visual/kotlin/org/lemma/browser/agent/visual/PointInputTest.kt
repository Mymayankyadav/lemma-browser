// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint
import kotlin.math.abs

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
    }
}

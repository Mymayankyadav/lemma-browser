// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.visual

import org.lemma.browser.agent.ScreenPoint

object RegionCheckTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val width = 128
        val height = 128
        val point = ScreenPoint(64, 64)
        val original = IntArray(width * height) { 0xff000000.toInt() }
        val moved = original.copyOf()
        for (y in 48 until 80) for (x in 48 until 80) moved[y * width + x] = -1
        check(RegionCheck.difference(original, original.copyOf(), width, height, point) == 0.0)
        check(checkNotNull(RegionCheck.difference(original, moved, width, height, point)) > RegionCheck.LIMIT)
        check(!RegionCheck.fresh(original, moved, width, height, point))
        check(RegionCheck.fresh(original, moved, width, height, ScreenPoint(0, 0)))
        check(!RegionCheck.fresh(original, moved, width, height, ScreenPoint(width, 0)))
        check(!RegionCheck.fresh(original, moved.copyOf(1), width, height, point))
    }
}

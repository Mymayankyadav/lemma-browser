// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test

class ShotPlanTest {
    private fun page(y: Double, full: Double = 600.0, top: Double = 9.0, bottom: Double = 12.0) =
        ShotPosition(y, 120.0, full, top, bottom)

    private fun read(full: Double, top: Double = 9.0, bottom: Double = 12.0): IntArray {
        val plan = ShotPlan(page(0.0, full, top, bottom), 48, 240)
        val rows = IntArray(plan.total) { -1 }
        var at = 0.0
        do {
            val first = (at * 2).toInt()
            val strip = checkNotNull(plan.join(page(at, full, top, bottom), 48, 240))
            for (y in strip.begin until strip.end) {
                if (first > 0) assertTrue(y >= top * 2)
                if (strip.next != null) assertTrue(y < 240 - bottom * 2)
                val row = strip.destination + y - strip.begin
                assertEquals(-1, rows[row])
                rows[row] = y + first
            }
            at = minOf(full - 120, strip.next ?: break)
        } while (true)
        return rows
    }

    @Test fun fiveScreensKeepEveryLineAndOnlyFirstAndLastBars() {
        assertArrayEquals(IntArray(1200) { it }, read(600.0))
    }

    @Test fun shortAndClampedLastPieces() {
        assertArrayEquals(IntArray(240) { it }, read(120.0))
        assertArrayEquals(IntArray(797) { it }, read(398.5, 0.0, 0.0))
    }

    @Test fun limitIsInFilePixels() {
        assertArrayEquals(IntArray(20_000) { it }, read(50_000.0, 0.0, 0.0))
    }

    @Test fun changedGeometryOrAJumpNeverCompletes() {
        val plan = ShotPlan(page(0.0), 48, 240)
        assertNotNull(plan.join(page(0.0), 48, 240))
        assertNull(plan.join(page(0.0), 48, 240))
        assertNull(plan.join(page(120.0), 48, 240))
        assertNull(plan.join(page(96.0, 700.0), 48, 240))
        assertNull(plan.join(page(96.0), 49, 240))
        assertNull(plan.join(page(Double.NaN), 48, 240))
        assertFalse(page(0.0, top = 100.0, bottom = 18.0).valid())
    }

    @Test fun overlapDoesNotIncreaseTheCounter() {
        val plan = ShotPlan(page(0.0), 48, 240)
        val strip = checkNotNull(plan.join(page(0.0), 48, 240))
        val second = checkNotNull(plan.join(page(strip.next!!), 48, 240))
        assertEquals(2, second.count(listOf(1.0, 9.0, 27.0, 73.5, 111.0), 2.0))
    }
}

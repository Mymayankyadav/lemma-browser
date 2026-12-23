// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LineBarLayoutTest {
    @Test fun measuredControlsGiveWayInOrder() {
        fun fit(width: Int) = LineBarLayout.fit(width, 48, 6, 84, true, true, true, 48)
        assertFalse(fit(354).round)
        assertTrue(fit(353).round)
        assertTrue(fit(318).extra)
        assertFalse(fit(317).extra)
        assertEquals(48, fit(284).asideWidth)
    }

    @Test fun nothingSticksOut() {
        for (screen in listOf(320, 360, 393, 412, 600)) for (scale in listOf(1, 2)) {
            for (side in listOf(0, 48, 91)) for (action in listOf(0, 48, 61 * scale, 81 * scale)) {
                val width = screen - 24 - 12
                val fit = LineBarLayout.fit(width, 48, 6, action, true, true, true, side)
                val cells = mutableListOf(48, 48, 48)
                if (side != 0) {
                    assertTrue(fit.asideWidth >= 48)
                    cells += fit.asideWidth
                }
                if (fit.extra) cells += 48
                if (action > 0) cells += if (fit.round) 48 else action
                assertTrue("$screen $scale $cells", cells.sum() + 6 * (cells.size - 1) <= width)
            }
        }
    }
}

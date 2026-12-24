// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

import org.junit.Assert.*
import org.junit.Test

class LinePopupsTest {
    @Test fun aNewWindowCannotUseAnEarlierDisplayedApproval() {
        val group = LinePopups(1L)
        val changes = mutableListOf<Int>()
        val results = mutableListOf<Boolean>()
        group.changed = { changes.add(it) }
        repeat(3) { group.add({ true }) { results.add(it) } }
        group.finish(true, 2)
        group.finish(false)
        assertEquals(listOf(1, 2, 3), changes)
        assertEquals(listOf(true, true, false), results)
        assertNull(group.changed)
        assertEquals(0, group.count)
    }

    @Test fun eachWindowRechecksItsDocumentAndPolicyAtDecisionTime() {
        val group = LinePopups(4L)
        var current = true
        val results = mutableListOf<Boolean>()
        group.add({ current }) { results.add(it); current = false }
        group.add({ current }) { results.add(it) }
        group.finish(true)
        assertEquals(listOf(true, false), results)
    }

    @Test fun capacityAndDismissalAreDenials() {
        val group = LinePopups(3L)
        val results = mutableListOf<Boolean>()
        repeat(10) { group.add({ true }) { results.add(it) } }
        assertEquals(8, group.count)
        assertEquals(listOf(false, false), results)
        group.finish(false)
        group.add({ true }) { results.add(it) }
        assertEquals(List(11) { false }, results)
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineHistoryOwnershipTest {
    @Test fun privatePagesNeverReachHistoryDuringAProfileSwitch() {
        val visits = mutableListOf<String>()
        var openings = 0
        fun window(privateMode: Boolean) = personalHistory(privateMode) {
            openings++
            visits
        }
        window(false)?.add("personal.example")
        val privateWindow = window(true)
        assertNull(privateWindow)
        privateWindow?.add("private.example")
        assertEquals(listOf("personal.example"), window(false))
        assertEquals(2, openings)
    }
}

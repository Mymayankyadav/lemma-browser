// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test

class B60AskSlotTest {
    private fun ask(v12: Boolean = true, privateMode: Boolean = true, companion: Boolean = false, oneWindow: Boolean = true) =
        askVisibility(v12, privateMode, companion, oneWindow)

    @Test
    fun `both windows of one browser keep the place of the Ask button`() {
        assertEquals("the button has nothing to open, so it is neither drawn nor tapped", View.INVISIBLE, ask())
        assertEquals(View.VISIBLE, ask(companion = true))
        assertEquals(View.VISIBLE, ask(privateMode = false))
    }

    @Test
    fun `a Private window with its own task keeps its row`() {
        assertEquals(View.GONE, ask(oneWindow = false))
        assertEquals(View.VISIBLE, ask(companion = true, oneWindow = false))
        assertEquals("the earlier look opens a tab with it", View.VISIBLE, ask(v12 = false, oneWindow = false))
        assertEquals(View.VISIBLE, ask(v12 = false))
    }
}

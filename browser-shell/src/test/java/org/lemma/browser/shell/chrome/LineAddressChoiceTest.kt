// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R
import org.lemma.browser.shell.settings.ToolbarShortcut

class LineAddressChoiceTest {
    private val page = ToolbarState("https://unit.example", null, R.string.browser_connection_secure,
        false, false, 2, false, false, true, true, true, true, false, 100)

    @Test fun eachAddressChoiceUsesItsOwnSignAndAccessibleTitle() {
        val choices = listOf(
            Triple(ToolbarShortcut.SHARE, R.string.line_address_share, Signs.drawable.line_icon_share),
            Triple(ToolbarShortcut.LISTEN, R.string.line_address_listen, Signs.drawable.line_icon_ear),
            Triple(ToolbarShortcut.BOOKMARK, R.string.line_address_star, Signs.drawable.line_icon_star),
            Triple(ToolbarShortcut.DRAW_TO_ASK, R.string.line_address_draw, Signs.drawable.line_icon_pencil),
        )
        assertEquals(choices, LineAddressChoice.entries.map { Triple(it.shortcut, it.label, it.icon) })
        for (shortcut in ToolbarShortcut.entries) {
            val expected = choices.firstOrNull { it.first == shortcut }
            val actual = lineAddressChoice(shortcut, page, false, { true }, { true })
            assertEquals(expected, actual?.let { Triple(it.shortcut, it.label, it.icon) })
        }
    }

    @Test fun privateAndUnavailablePagesKeepTheirOwnControls() {
        val unexpected = { error("must not inspect a companion or page reader") }
        for (shortcut in ToolbarShortcut.entries) {
            assertNull(lineAddressChoice(shortcut, page, true, unexpected, unexpected))
            for (other in listOf(page.copy(address = null), page.copy(firstPage = true),
                page.copy(newPage = true), page.copy(failed = true))) {
                assertNull(lineAddressChoice(shortcut, other, false, unexpected, unexpected))
            }
        }
        assertNull(lineAddressChoice(ToolbarShortcut.SHARE, page.copy(canShare = false), false, unexpected, unexpected))
        assertNull(lineAddressChoice(ToolbarShortcut.BOOKMARK, page.copy(canBookmark = false), false, unexpected, unexpected))
        assertNull(lineAddressChoice(ToolbarShortcut.LISTEN, page, false, { false }, unexpected))
        assertNull(lineAddressChoice(ToolbarShortcut.DRAW_TO_ASK, page, false, unexpected, { false }))
    }
}

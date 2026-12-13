// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import kotlin.math.abs
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B43 · the v12 sheet primitives (assets-v12 spec section 9) and the error page (#82, #84). */
class V12SheetTest {
    @Test fun theSheetHeadIsTheSpecHead() {
        assertEquals(56, V12Sheet.HEAD)
        assertEquals(36, V12Sheet.GRABBER_WIDTH)
        assertEquals(4, V12Sheet.GRABBER_HEIGHT)
        assertEquals(6, V12Sheet.GRABBER_TOP)
        assertEquals(18f, V12Sheet.TITLE_SP)
        assertEquals("Close and every icon slot are 44 x 44", 44, V12Sheet.SLOT)
        assertEquals(24, V12Sheet.CORNER)
    }

    @Test fun rowsChipsAndButtonsKeepTargetsAndReadableType() {
        assertTrue("Rows are at least 48 high", V12Sheet.ROW >= 48 && V12Sheet.LIST_ROW >= V12Sheet.ROW)
        assertTrue("A chip is drawn 32 high inside a 44 target", V12Sheet.CHIP < V12Sheet.SLOT && (V12Sheet.SLOT - V12Sheet.CHIP) % 2 == 0)
        assertEquals(48, V12Sheet.BUTTON)
        assertEquals(48, V12Sheet.FIELD)
        assertEquals(16, V12Sheet.CHIP_ICON)
        assertEquals(22, V12Sheet.ROW_ICON)
        assertTrue("No sheet text is under 12", listOf(V12Sheet.HEADING_SP, V12Sheet.ROW_DETAIL_SP, V12Sheet.CHIP_SP,
            V12Sheet.ROW_TITLE_SP, V12Sheet.BUTTON_SP, V12_ERROR_MESSAGE_SP).all { it >= 12f })
    }

    @Test fun phoneSheetsRoundTheTopAndDialogsRoundAllFourCorners() {
        assertEquals(listOf(24, 24, 0, 0), V12Sheet.corners(wide = false))
        assertEquals(listOf(0, 0, 24, 24), V12Sheet.corners(wide = false, anchoredTop = true))
        assertEquals(listOf(16, 16, 16, 16), V12Sheet.corners(wide = true))
        assertFalse(V12Sheet.wide(700))
        assertTrue("Tablet and desktop get the dialog", V12Sheet.wide(820))
    }

    @Test fun theScrimIsTheV12Scrim() {
        assertEquals(0x141413, V12Sheet.DAY_SCRIM and 0xFFFFFF)
        assertEquals(0x000000, V12Sheet.NIGHT_SCRIM and 0xFFFFFF)
        assertTrue(abs(V12Sheet.dim(night = false) - 0.36f) < 0.005f)
        assertTrue(abs(V12Sheet.dim(night = true) - 0.52f) < 0.005f)
    }

    @Test fun chipsAndButtonsTakeTheTokensAndReadInBothModes() {
        for (palette in listOf(V12Tokens.day, V12Tokens.night)) {
            assertEquals(V12Fill(palette.accentSoft, palette.accentSoft, palette.accentInk), palette.chip(on = true))
            assertEquals(V12Fill(palette.surface, palette.border, palette.text), palette.chip(on = false))
            assertEquals(V12Fill(palette.accent, palette.accent, palette.onAccent), palette.button(V12ButtonKind.PRIMARY))
            assertEquals(palette.border, palette.button(V12ButtonKind.OUTLINED).stroke)
            for (colors in listOf(palette.chip(true), palette.chip(false), palette.button(V12ButtonKind.PRIMARY),
                palette.button(V12ButtonKind.OUTLINED))) {
                assertTrue("Contrast %06X on %06X".format(colors.text and 0xFFFFFF, colors.fill and 0xFFFFFF),
                    contrast(colors.text, colors.fill) >= 4.5)
            }
            assertTrue(contrast(palette.button(V12ButtonKind.QUIET).text, palette.surface) >= 4.5)
            for (status in listOf(palette.danger, palette.success, palette.info)) {
                assertTrue("Status ink %06X reads on the sheet".format(status and 0xFFFFFF), contrast(status, palette.surface) >= 4.5)
            }
            assertTrue("Headings are muted ink on the sheet", contrast(palette.muted, palette.surface) >= 4.5)
        }
    }

    @Test fun anErrorPageFocusBarNamesTheFailureNotTheLoadingTitle() {
        // #82: the tab keeps "Loading page" when its load fails; the focus bar shows the failure's title.
        assertEquals("You're offline", v12FocusTitle("You're offline", "Loading page"))
        assertEquals("Orchids", v12FocusTitle(null, "Orchids"))
        assertNull(v12FocusTitle(null, null))
    }

    @Test fun theFocusBarTitleFollowsTheFrames() {
        fun title(title: String?, terms: String? = null, host: String? = null, failed: Boolean = false) =
            v12FocusBarTitle(title, terms, host, failed, "Search results", "New tab")
        assertEquals("Search results", title("orchids for indirect light - Search", terms = "orchids for indirect light"))
        assertEquals("You're offline", title("You're offline", terms = "orchids", failed = true))
        assertEquals("Orchids for a north-facing window", title("Orchids for a north-facing window", host = "understory.garden"))
        assertEquals("understory.garden", title(" ", host = "understory.garden"))
        assertEquals("New tab", title(null))
    }

    @Test fun aPageThatNeverCommittedKeepsNoLoadingPageTitle() {
        // The Loading page placeholder (a download, a blocked hand-off) never reaches the v12 focus bar.
        fun title(title: String?, host: String?) =
            v12FocusBarTitle(title, null, host, false, "Search results", "New tab", placeholder = "Loading page")
        assertEquals("10.0.2.2:8765", title("Loading page", "10.0.2.2:8765"))
        assertEquals("New tab", title("Loading page", null))
        assertEquals("Walk handout", title("Walk handout", "10.0.2.2:8765"))
    }

    private fun contrast(first: Int, second: Int): Double {
        val (light, dark) = listOf(luminance(first), luminance(second)).sortedDescending()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}

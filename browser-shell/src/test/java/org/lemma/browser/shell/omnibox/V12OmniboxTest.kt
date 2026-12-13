// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.omnibox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Sheet
import org.junit.Test

/** B43 · BB83 (#83): the address sheet's v12 model (frame v9-b02-omnibox). */
class V12OmniboxTest {
    @Test fun theScopeChipsKeepTheirIdsInFrameOrderAndAllReadsAllOnWhenCurrent() {
        assertEquals(
            listOf(R.id.omnibox_scope_all, R.id.omnibox_scope_tabs, R.id.omnibox_scope_bookmarks, R.id.omnibox_scope_history,
                R.id.omnibox_scope_lemma, R.id.omnibox_scope_money, R.id.omnibox_scope_ask),
            V12Omnibox.chips.map { it.second },
        )
        assertEquals("All on", V12Omnibox.chipLabel(SuggestionScope.ALL, "All", current = true, allOn = "All on"))
        assertEquals("All", V12Omnibox.chipLabel(SuggestionScope.ALL, "All", current = false, allOn = "All on"))
        assertEquals("Tabs", V12Omnibox.chipLabel(SuggestionScope.TABS, "Tabs", current = true, allOn = "All on"))
    }

    @Test fun everyActionChipHasItsIconAndKeepsItsId() {
        assertEquals(
            listOf(R.id.omnibox_paste_and_go, R.id.omnibox_copy_link, R.id.omnibox_share, R.id.omnibox_edit_url,
                R.id.omnibox_voice, R.id.omnibox_search_image),
            V12Omnibox.actions.map { it.first },
        )
        assertEquals(listOf(V12Icon.COPY, V12Icon.LINK, V12Icon.SHARE, V12Icon.EDIT, V12Icon.MIC, V12Icon.CAMERA),
            V12Omnibox.actions.map { it.second })
    }

    @Test fun rowsTakeAnIconFromTheV12SetByWhatTheyDo() {
        assertEquals(V12Icon.SEARCH, V12Omnibox.icon(SuggestionGroup.WEB, SuggestionAction.Search("orchid food")))
        assertEquals(V12Icon.TABS, V12Omnibox.icon(SuggestionGroup.TABS, SuggestionAction.SwitchTab("t1", "https://a.example/")))
        assertEquals(V12Icon.HISTORY, V12Omnibox.icon(SuggestionGroup.LIBRARY, SuggestionAction.Navigate("https://orchids.org/care")))
        assertEquals(V12Icon.LIST, V12Omnibox.icon(SuggestionGroup.LEMMA, SuggestionAction.Navigate("https://lemma.example/")))
        assertEquals(V12Icon.ASK, V12Omnibox.icon(SuggestionGroup.ASK, SuggestionAction.Ask("why orchids")))
        assertEquals(V12Icon.COPY, V12Omnibox.icon(SuggestionGroup.CLIPBOARD, SuggestionAction.Navigate("https://copied.example/")))
        assertEquals(V12Icon.CAMERA, V12Omnibox.icon(SuggestionGroup.CLIPBOARD, SuggestionAction.SearchImage))
        assertEquals(V12Icon.HINT, V12Omnibox.icon(SuggestionGroup.ANSWERS, SuggestionAction.Navigate("https://answer.example/")))
    }

    @Test fun searchSuggestionsAndHistoryRowsCarryTheFillInArrow() {
        assertEquals("orchid food", V12Omnibox.fillIn(SuggestionGroup.WEB, SuggestionAction.Search("orchid food")))
        assertEquals("https://orchids.org/care",
            V12Omnibox.fillIn(SuggestionGroup.LIBRARY, SuggestionAction.Navigate("https://orchids.org/care")))
        assertNull(V12Omnibox.fillIn(SuggestionGroup.TABS, SuggestionAction.SwitchTab("t1", null)))
        assertNull(V12Omnibox.fillIn(SuggestionGroup.LEMMA, SuggestionAction.Navigate("https://lemma.example/")))
    }

    @Test fun theBoldPartIsTheCompletionOrTheMatch() {
        assertEquals(7 until 11, V12Omnibox.emphasis(SuggestionGroup.WEB, "orchid food", "orchid "))
        assertEquals(6 until 11, V12Omnibox.emphasis(SuggestionGroup.WEB, "orchid food", "orchid"))
        assertNull(V12Omnibox.emphasis(SuggestionGroup.WEB, "orchid", "orchid"))
        assertEquals(7 until 13, V12Omnibox.emphasis(SuggestionGroup.LEMMA, "Note · Orchid watering log", "orchid"))
        assertNull(V12Omnibox.emphasis(SuggestionGroup.LEMMA, "Plants to buy", "orchid"))
        assertNull(V12Omnibox.emphasis(SuggestionGroup.LIBRARY, "Anything", "  "))
    }

    @Test fun theFieldRowsAndChipsAreTheSpecSizes() {
        assertEquals("The pill field is 48 high", 48, V12Omnibox.FIELD)
        assertEquals("The omnibox icon is 18", 18, V12Omnibox.FIELD_ICON)
        assertEquals(2, V12Omnibox.FIELD_RING)
        assertEquals(16, V12Omnibox.FIELD_INSET)
        assertTrue("Rows are at least 48 high", V12Omnibox.ROW >= 48)
        assertTrue("Chips and Clear keep 44 targets", V12Sheet.SLOT >= 44)
        assertTrue(V12Omnibox.FIELD_SP >= 12f)
    }
}

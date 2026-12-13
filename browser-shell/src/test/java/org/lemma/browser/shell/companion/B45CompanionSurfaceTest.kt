// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.R

/** B45 · what the Ask sheet shows when there is nothing to ask about, and the choice surfaces of the Companion. */
class B45CompanionSurfaceTest {
    @Test fun aPageThatCanBeAskedAboutHasNoUnavailableState() {
        assertNull(askUnavailable(null))
    }

    @Test fun neverAskSitesAndOtherRefusalsAreDifferentStates() {
        assertEquals(AskUnavailable.NEVER_ASK, askUnavailable(CaptureRefusal.NEVER_ASK))
        for (refusal in listOf(CaptureRefusal.PRIVATE, CaptureRefusal.UNAVAILABLE, CaptureRefusal.LIMIT)) {
            assertEquals(refusal.name, AskUnavailable.PAGE, askUnavailable(refusal))
        }
    }

    @Test fun everyUnavailableStateHasItsOwnWordsAndNeverAnEmptySheet() {
        val page = AskUnavailable.PAGE.copy()
        val never = AskUnavailable.NEVER_ASK.copy()
        assertEquals(R.string.b45_unavailable_title, page.title)
        assertEquals(R.string.b45_unavailable_page, page.detail)
        assertEquals(R.string.companion_never, never.title)
        assertEquals(R.string.b45_unavailable_never, never.detail)
        assertNotEquals(page, never)
        // A state the panel could not name still explains itself.
        assertEquals(page, (null as AskUnavailable?).copy())
    }

    @Test fun theOverflowOfASheetOffersTheThreeHeightsAndASidePanelDoesNot() {
        assertEquals(listOf(OverflowAction.NEW_TOPIC, OverflowAction.PEEK, OverflowAction.HALF, OverflowAction.FULL, OverflowAction.HIDE),
            overflowActions(side = false))
        assertEquals(listOf(OverflowAction.NEW_TOPIC, OverflowAction.HIDE), overflowActions(side = true))
    }

    @Test fun addContextAndTheOverflowAreV12SheetsOnlyWithTheV12Look() {
        assertTrue(usesV12ChoiceSheet(true))
        assertFalse("The earlier look keeps its dialog", usesV12ChoiceSheet(false))
    }

    @Test fun everyAddContextKindHasALabelAndAnIcon() {
        for (chip in CompanionChip.values()) {
            assertTrue(chip.name, chip.label() != 0)
            chip.v12Icon()
        }
    }

    @Test fun theUnavailableAndFailureWordsAreShippedAndNeverBlank() {
        val xml = File("ask/src/main/res/values/b45_companion.xml").readText()
        for (name in listOf("b45_unavailable_title", "b45_unavailable_page", "b45_unavailable_never", "b45_keep_failed_title",
            "b45_keep_failed_detail", "b45_try_again", "b45_close")) {
            val body = Regex("""<string name="$name">(.*?)</string>""").find(xml)?.groupValues?.get(1)
            assertTrue("$name is missing or blank", !body.isNullOrBlank())
        }
    }
}

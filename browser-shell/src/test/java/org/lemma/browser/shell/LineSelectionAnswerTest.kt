// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.junit.Assert.*
import org.junit.Test

class LineSelectionAnswerTest {
    @Test fun upperMiddleAndLastLinesAreNeverCovered() {
        for (box in listOf(0..24, 412..470, 801..843)) {
            val slot = checkNotNull(answerSlot(844, box.first, box.last + 1, 180))
            assertTrue(slot.last < box.first || slot.first > box.last)
            assertTrue(slot.count() <= 844 * .4)
        }
        assertEquals(664, answerSlot(844, 600, 664, 180)?.first)
        assertEquals(0, answerSlot(844, 600, 665, 180)?.first)
    }

    @Test fun privateLinkIncludesOnlyItsOwnWordsAndAddress() {
        val target = "https://pages.example/notebook"
        assertEquals("Read this\n$target", privateLinkWords("Read this", target))
        assertNull(privateLinkWords("Read", "https://user:pass@pages.example/"))
        assertNull(privateLinkWords("Read", "javascript:alert(1)"))
        val registry = MenuRegistry()
        val context = MenuContext(MenuTarget.LINK, true, url = "https://private.example/", linkUrl = target)
        var personal = 0
        registry.host.askAbout = { personal++ }
        var ephemeral = 0
        registry.host.privateCompanionAsk = { ephemeral++ }
        assertFalse(registry.isAvailable(MenuIds.AskAboutLink, context))
        registry.host.privateCompanionCanAsk = { true }
        assertTrue(registry.perform(MenuIds.AskAboutLink, context))
        assertEquals(1, ephemeral)
        registry.host.privateCompanionCanAsk = { false }
        assertFalse(registry.perform(MenuIds.AskAboutLink, context))
        assertEquals(0, personal)
    }
}

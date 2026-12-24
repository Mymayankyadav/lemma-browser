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
        registry.host.privateLine = { true }
        registry.host.privateCompanionCanAsk = { true }
        assertTrue(registry.perform(MenuIds.AskAboutLink, context))
        assertEquals(1, ephemeral)
        registry.host.privateCompanionCanAsk = { false }
        assertFalse(registry.perform(MenuIds.AskAboutLink, context))
        assertEquals(0, personal)
    }

    @Test fun thePrivateLinkPopupNeverInvokesAPersistentAction() {
        val registry = MenuRegistry()
        val page = MenuContext(MenuTarget.LINK, true, url = "https://private.example/",
            linkUrl = "https://target.example/", linkText = "Read this")
        val invoked = mutableListOf<String>()
        val writes = mutableMapOf<String, Int>()
        val persistent = listOf(MenuIds.AddToReadingList, MenuIds.DownloadLink, MenuIds.OpenLinkPersonalTab)
        for (id in persistent) registry.register(id) { writes[id] = 1 }
        for (id in listOf(MenuIds.OpenLinkNewTab, MenuIds.CopyLink, MenuIds.CopyLinkText, MenuIds.ShareLink)) {
            registry.register(id) { invoked += id }
        }
        registry.host.privateLine = { true }
        registry.host.privateCompanionCanAsk = { true }
        registry.host.privateCompanionAsk = { invoked += MenuIds.AskAboutLink }
        val rows = registry.actions(page).map { it.id }
        assertEquals(listOf(MenuIds.OpenLinkNewTab, MenuIds.CopyLink, MenuIds.CopyLinkText,
            MenuIds.ShareLink, MenuIds.AskAboutLink), rows)
        for (id in rows) {
            assertTrue(registry.perform(id, page))
            assertTrue(writes.isEmpty())
        }
        assertEquals(rows, invoked)
        for (id in persistent) assertFalse(registry.perform(id, page))
        registry.host.privateLine = { false }
        assertTrue(registry.isAvailable(MenuIds.DownloadLink, page))
    }
}

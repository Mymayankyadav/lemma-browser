// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.junit.Assert.*
import org.junit.Test

class DocumentStyleTest {
    private val map = mutableMapOf<String, String>()
    private val one = "https://one.example/article"
    private val two = "https://two.example/section"
    private val choice = PageTextStyle(PageTone.PAPER, wider = true, zoom = 120)
    private fun opened() = DocumentStyle(false, { 110 }, map::get) { host, encoded ->
        if (encoded == null) map.remove(host) else map[host] = encoded
    }

    @Test fun anUnsavedChoiceEndsWithTheDocument() {
        val doc = opened()
        assertTrue(doc.choose(one, choice))
        assertEquals(choice, doc.at("$one#here"))
        assertTrue(map.isEmpty())
        doc.reset()
        assertEquals(PageTextStyle(zoom = 110), doc.at(one))
    }

    @Test fun rememberingOnlyAppliesToTheNamedHostAndTurningItOffKeepsTheOpenPage() {
        val doc = opened()
        val dark = choice.copy(tone = PageTone.DARK, always = true)
        assertTrue(doc.choose(one, dark))
        assertEquals(dark, opened().at("$one/elsewhere"))
        assertEquals(PageTextStyle(zoom = 110), opened().at(two))
        assertTrue(doc.choose(one, dark.copy(always = false)))
        assertTrue(map.isEmpty())
        assertEquals(PageTone.DARK, doc.at(one).tone)
        assertEquals(PageTone.ORIGINAL, opened().at(one).tone)
    }

    @Test fun privateDoesNotReadOrRecordSiteChoices() {
        val doc = DocumentStyle(true, { 100 }, { error("Private read") }, { _,_ -> error("Private write") })
        assertTrue(doc.choose(one, choice))
        assertFalse(doc.choose(one, choice.copy(always = true)))
        assertEquals(choice, doc.at(one))
        doc.reset()
        assertEquals(PageTextStyle(zoom = 100), doc.at(one))
    }

    @Test fun disableRevertsOnlyTheDocumentThatReceivedTheStyle() {
        val doc = opened()
        val peer = Any()
        val sent = mutableListOf<PageTone>()
        val update = { target: Any, style: PageTextStyle ->
            assertSame(peer, target)
            sent.add(style.tone)
        }
        doc.show(false, one, peer, update)
        doc.choose(one, choice)
        doc.show(true, one, peer, update)
        doc.show(true, one, peer, update)
        doc.show(false, one, peer, update)
        doc.show(false, one, peer, update)
        assertEquals(listOf(PageTone.PAPER, PageTone.ORIGINAL), sent)
    }

    @Test fun malformedStoredValuesFallBackWithoutApplyingAStyle() {
        for (value in listOf("A/true/110", "PAPER/yes/110", "DARK/true/999", "DARK/true/115", "")) {
            assertNull(PageTextStyle.saved(value))
        }
    }
}

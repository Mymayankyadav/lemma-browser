// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.marks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.SharedWatchTargets
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.WatchItemAnchor

class SharedWatchTargetsTest {
    private val title = ViewPageElement(PageBox(20.0, 20.0, 90.0, 60.0), "A result")
    private val page = ViewPageGeometry("doc", PageBox(0.0, 0.0, 400.0, 500.0),
        mapOf("pm:title" to title, "pm:other" to title), layoutId = "layout")
    private val card = ViewPageElement(PageBox(5.0, 5.0, 390.0, 170.0), title.text,
        watchItem = WatchItemAnchor("90876:1", "e8"))

    @Test fun bindsOnlyAnOwnerSharedIdToOneMatchingBf4Result() {
        val ids = mapOf("pm:title" to title.text)
        val bindings = requireNotNull(SharedWatchTargets.bind(page, ids, listOf(card)))
        val elements = bindings.onPage(page).elements
        assertEquals(title.copy(watchItem = card.watchItem), elements["pm:title"])
        assertEquals(title, elements["pm:other"])
        assertNull(SharedWatchTargets.bind(page, ids, listOf(card.copy(text = "Another result"))))
        assertNull(SharedWatchTargets.bind(page, ids, listOf(card, card.copy(watchItem = WatchItemAnchor("90876:1", "e9")))))
    }

    @Test fun validatesTheEntireAffectedCardEvenWhenItsTitleIsSafe() {
        val ids = mapOf("pm:title" to title.text)
        val bindings = requireNotNull(SharedWatchTargets.bind(page, ids, listOf(card)))
        val fieldOutsideTitle = PageBox(175.0, 100.0, 290.0, 125.0)
        for (current in listOf(page.copy(secureRegions = listOf(fieldOutsideTitle)),
            page.copy(protectedRegions = listOf(fieldOutsideTitle)), page.copy(documentId = "next"),
            page.copy(layoutId = "reflow"))) {
            assertNull(bindings.onPage(current).elements["pm:title"]?.watchItem)
        }
        assertNull(SharedWatchTargets.bind(page.copy(secureRegions = listOf(fieldOutsideTitle)), ids, listOf(card)))
    }

    @Test fun signedHeadingRebindsToTheVisibleResultAfterUndocking() {
        val signed = mapOf("pm:title" to title.text)
        val narrow = requireNotNull(SharedWatchTargets.bind(page, signed, listOf(card)))
        val expandedHeading = title.copy(bounds = PageBox(235.0, 20.0, 300.0, 60.0))
        val wide = page.copy(viewport = PageBox(0.0, 0.0, 920.0, 500.0), layoutId = "wide",
            elements = mapOf("pm:title" to expandedHeading))
        val currentCard = card.copy(bounds = PageBox(205.0, 5.0, 680.0, 170.0),
            watchItem = WatchItemAnchor("90876:2", "e21"))
        assertNull(narrow.onPage(wide).elements.getValue("pm:title").watchItem)
        val rebound = requireNotNull(SharedWatchTargets.bind(wide, signed, listOf(currentCard)))
        assertEquals(currentCard.watchItem, rebound.onPage(wide).elements.getValue("pm:title").watchItem)
        val replaced = wide.copy(elements = mapOf("pm:title" to expandedHeading.copy(text = "Replacement")))
        assertNull(SharedWatchTargets.bind(replaced, signed, listOf(currentCard.copy(text = "Replacement"))))
    }
}

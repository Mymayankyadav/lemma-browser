// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.newtab.*
import java.nio.file.Files

class LineReadingTest {
    @Test fun titleWordsAreComparedOnTheDevice() {
        fun row(title: String) = ReadingListEntry("https://sample.invalid/", title, 10L, null, null)
        val one = row("Graph paper")
        val two = row("Paper: notes")
        val other = row("Photograph")
        val all = listOf(one, two, other)
        assertEquals(listOf(one), stepPages(all, listOf("GRAPH")))
        assertEquals(listOf(one, two), stepPages(all, listOf("paper")))
        assertTrue(stepPages(all, listOf("missing", "sample")).isEmpty())
        assertTrue(stepPages(all, emptyList()).isEmpty())
    }

    @Test fun starAppearsAndLeavesWithoutChangingOtherPlaces() {
        val directory = Files.createTempDirectory("places").toFile()
        try {
            val store = NewTabShortcutStore(directory.resolve("saved"))
            val address = "https://sample.invalid/read"
            val on = BookmarkPlace(store, address)
            assertFalse(on.selected)
            on.selected = true
            assertTrue(on.save("A", address))
            assertEquals(address, store.load().saved.single().address)
            val stale = BookmarkPlace(store, address)
            val off = BookmarkPlace(store, address)
            assertTrue(off.selected)
            off.selected = false
            assertTrue(off.save("A", address))
            assertTrue(store.load().saved.isEmpty())
            assertFalse(stale.save("Stale", address))
            repeat(SHORTCUT_SLOT_COUNT) { index ->
                assertTrue(store.update { it.save(NewTabShortcut("Entry", "https://s$index.invalid/")) })
            }
            val full = BookmarkPlace(store, address)
            assertTrue(full.full)
            assertFalse(full.selected)
            full.selected = true
            assertFalse(full.save("No room", address))
            assertEquals(SHORTCUT_SLOT_COUNT, store.load().saved.size)
        } finally {
            directory.deleteRecursively()
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lemma.browser.shell.history.HistoryAddressVisits
import java.io.File

class NewTabShortcutsTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun mostVisitedCombinesPagesPerSiteAndUsesRecencyForTies() {
        val ranked = rankMostVisited(listOf(
            HistoryAddressVisits("https://orchids.test/", 4, 10),
            HistoryAddressVisits("https://www.ORCHIDS.test/care", 2, 50),
            HistoryAddressVisits("http://orchids.test:8080/supplies", 1, 60),
            HistoryAddressVisits("https://older.test/", 6, 100),
            HistoryAddressVisits("https://newer.test/", 6, 200),
            HistoryAddressVisits("file:///private/cache", 100, 100),
            HistoryAddressVisits("https://name:password@private.test/", 100, 100),
        ))
        assertEquals(listOf("orchids.test", "newer.test", "older.test"), ranked.map { it.site })
        assertEquals("https://orchids.test/", ranked.first().address)
    }

    @Test fun showsEightTilesWhenHistoryHasAtLeastEightSites() {
        val history = (1..10).map { fixtureShortcut(it) }
        val tiles = shortcutGrid(false, NewTabShortcutMode.MOST_VISITED, ShortcutState(), history)
        assertEquals(history.take(8), tiles)
        assertTrue(tiles.none { it == null })
    }

    @Test fun removedSiteStaysHiddenAcrossReopeningAndVisitingAnotherPageUntilAdded() {
        val file = File(temporaryFolder.root, "shortcuts")
        val original = requireNotNull(newShortcut("Orchids", "https://orchids.test/"))
        assertTrue(NewTabShortcutStore(file).update { it.remove(original) })
        val reopened = NewTabShortcutStore(file)
        val history = rankMostVisited(listOf(
            HistoryAddressVisits("http://www.orchids.test/care", 50, 1),
            HistoryAddressVisits("https://another.test/", 4, 1),
        ))
        assertEquals(setOf("orchids.test"), reopened.load().removedSites)
        assertEquals(listOf("another.test"), shortcutGrid(false, NewTabShortcutMode.MOST_VISITED,
            reopened.load(), history).filterNotNull().map { it.site })

        assertTrue(reopened.update { it.save(original) })
        val afterAdd = NewTabShortcutStore(file).load()
        assertTrue(afterAdd.removedSites.isEmpty())
        assertEquals(listOf("orchids.test", "another.test"), shortcutGrid(false, NewTabShortcutMode.MOST_VISITED,
            afterAdd, history).filterNotNull().map { it.site })
    }

    @Test fun pinAndEditPersistAndKeepPositionWhenHistoryChanges() {
        val file = File(temporaryFolder.root, "shortcuts")
        val store = NewTabShortcutStore(file)
        val original = fixtureShortcut(2)
        val pinned = original.copy(pinnedPosition = 5)
        val edited = requireNotNull(newShortcut("À lire", "reference.test/care")).copy(pinnedPosition = 5)
        assertTrue(store.update { it.save(pinned, original) })
        assertTrue(store.update { it.save(edited, pinned) })
        val reopened = NewTabShortcutStore(file).load()
        assertEquals(listOf(edited), reopened.saved)
        assertEquals(setOf(original.site), reopened.removedSites)

        val history = (1..10).map { fixtureShortcut(it) }
        assertEquals(edited, shortcutGrid(false, NewTabShortcutMode.MOST_VISITED, reopened, history)[5])
        val customOnly = shortcutGrid(false, NewTabShortcutMode.MY_SHORTCUTS, reopened, history)
        assertEquals(edited, customOnly[5])
        assertEquals(listOf(edited), customOnly.filterNotNull())
    }

    @Test fun rejectsDuplicateAddressAndPinCollisionWithoutWritingState() {
        val store = NewTabShortcutStore(File(temporaryFolder.root, "shortcuts"))
        val pinned = fixtureShortcut(1).copy(pinnedPosition = 2)
        assertTrue(store.update { it.save(pinned) })
        assertFalse(store.update { it.save(pinned.copy(name = "Duplicate", pinnedPosition = null)) })
        assertFalse(store.update { it.save(fixtureShortcut(2).copy(pinnedPosition = 2)) })
        assertEquals(listOf(pinned), store.load().saved)
    }

    @Test fun addAndEditUseStrictWebAddressValidation() {
        assertEquals(NewTabShortcut("Field guide", "https://orchids.test/path?q=1#part"),
            newShortcut("  Field guide  ", " orchids.test/path?q=1#part "))
        assertEquals("http://127.0.0.1:8765/", newShortcut("Local", "http://127.0.0.1:8765/")?.address)
        assertNull(newShortcut(" ", "orchids.test"))
        for (address in listOf("open a site", "file:///tmp/page", "javascript:alert(1)", "data:text/plain,orchid",
            "https://user:password@orchids.test/", "https://orchids.test:65536/", "https://orchids.test/%ZZ")) {
            assertNull(address, newShortcut("Invalid", address))
        }
    }

    @Test fun hideAndPrivateSuppressSavedAndHistoryTiles() {
        val state = ShortcutState(saved = listOf(fixtureShortcut(1).copy(pinnedPosition = 3)))
        val history = listOf(fixtureShortcut(2))
        assertTrue(shortcutGrid(false, NewTabShortcutMode.HIDE, state, history).isEmpty())
        NewTabShortcutMode.entries.forEach { mode ->
            assertTrue(shortcutGrid(true, mode, state, history).isEmpty())
        }
    }

    @Test fun newTabPreferenceKeysAndValuesAreStable() {
        assertEquals("lemma.browser.chrome", NewTabPreferences.FILE_NAME)
        assertEquals("new_tab_shortcuts", NewTabPreferences.SHORTCUTS_KEY)
        assertEquals(NewTabShortcutMode.MOST_VISITED, NewTabShortcutMode.fromPreference(null))
        assertEquals(NewTabShortcutMode.MOST_VISITED, NewTabShortcutMode.fromPreference("unknown"))
        assertEquals(NewTabShortcutMode.MY_SHORTCUTS, NewTabShortcutMode.fromPreference("my_shortcuts"))
        assertEquals(NewTabShortcutMode.HIDE, NewTabShortcutMode.fromPreference("hide"))
        for (mode in NewTabShortcutMode.entries) assertEquals(mode, NewTabShortcutMode.fromPreference(mode.preferenceValue))
    }

    private fun fixtureShortcut(number: Int) = NewTabShortcut("Site $number", "https://site$number.test/")
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PersonalTabStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun restartPreservesOrderSelectionAndSameAddressTabs() {
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START)
        val tray = ManualTabs(retainLastTab = true, save = store::save)
        tray.initialize()
        tray.remember(tray.snapshot.selected!!, BOOK)
        tray.open()
        tray.remember(tray.snapshot.selected!!, BOOK)
        assertEquals(tray.snapshot, PersonalTabStore(file, START).load())
        assertEquals(listOf(BOOK, BOOK), store.load()!!.tabs.map(ManualTab::address))
    }

    @Test fun unsupportedAddressAndSecretNeverEnterSnapshot() {
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START)
        val tray = ManualTabs(retainLastTab = true, save = store::save)
        tray.initialize()
        tray.remember(tray.snapshot.selected!!, "$BOOK?fixture=excluded")
        assertFalse(file.readText().contains("excluded"))
        assertNull(store.load()!!.tabs.single().address)
        assertNull(store.addressFor("$BOOK#ignored"))
        assertNull(store.addressFor("https://account:secret@example.test/book"))
        assertNull(store.addressFor("file:///book"))
        assertNull(store.addressFor(START))
        assertEquals("https://example.test/book", store.addressFor("https://example.test/book"))
    }

    @Test fun invalidVersionStartsCleanAndDuplicateIdsKeepFirstWithSelectionFallback() {
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START)
        file.writeText("future-version\t1\t$ONE\t1\n$ONE\t$BOOK\n")
        assertNull(store.load())
        file.writeText("lemma-tabs-v1\t3\t$ONE\t2\n$ONE\t$BOOK\n")
        assertNull(store.load())
        file.writeText("lemma-tabs-v1\t3\tinvalid\t4\n$ONE\t$BOOK\n$ONE\t\ninvalid\t$BOOK\n$TWO\t\n")
        assertEquals(TabSnapshot(3, listOf(ManualTab(ONE, BOOK), ManualTab(TWO)), ONE), store.load())
    }

    @Test fun staleWriterAndUncommittedTemporaryFileCannotReplaceSnapshot() {
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START)
        val tray = ManualTabs(retainLastTab = true, save = store::save)
        val stale = tray.snapshot
        tray.initialize()
        tray.open()
        val committed = tray.snapshot
        File(folder.root, "tabsInterrupted.pending").writeText("incomplete")
        assertThrows(IOException::class.java) { store.save(stale, stale.copy(revision = 1)) }
        assertEquals(committed, store.load())
    }

    @Test fun oldStartPageRowsAndNewNativeHomesRestoreDistinctly() {
        val file = File(folder.root, "tabs")
        file.writeText("lemma-tabs-v1\t3\t$ONE\t1\n$ONE\t\n")
        val store = PersonalTabStore(file, START)
        val restored = store.load()!!
        assertEquals(START, manualTabStartAddress(restored.tabs.single(), START))

        val tray = ManualTabs(restored, retainLastTab = true, save = store::save, newId = { TWO })
        tray.open(nativeHome = true)
        val reopened = PersonalTabStore(file, START).load()!!
        assertEquals(listOf(START, null), reopened.tabs.map { manualTabStartAddress(it, START) })
        assertEquals(NATIVE_NEW_TAB_ADDRESS, reopened.tabs.last().address)
        assertNull(reopened.tabs.last().host)
        assertEquals(TWO, reopened.selected)
    }

    @Test fun personalPersistenceKeepsGroupsAndProjectsOnlySafeAddressesIntoActiveAndRecentRows() {
        var saved: TabSnapshot? = null
        val persistence = object : PersonalTabStore.Persistence {
            override fun load() = saved
            override fun save(previous: TabSnapshot, next: TabSnapshot) {
                assertEquals(saved?.revision ?: 0L, previous.revision)
                saved = next
            }
            override fun close() = Unit
        }
        val file = File(folder.root, "tabs")
        val store = PersonalTabStore(file, START, persistence)
        val model = ManualTabs(retainLastTab = true, save = store::save, now = { DAY_MILLIS })
        model.initialize()
        val id = model.snapshot.tabs.single().id
        val legacy = file.readText()
        val group = model.createGroup("Fixture group", TabGroupColour.BLUE, listOf(id), "claude")
        model.remember(id, "$BOOK?token=excluded#marker")
        model.rememberTitle(id, "Callback token=excluded")
        assertEquals(legacy, file.readText())
        assertEquals(group, store.load()!!.groups.single())
        assertNull(store.load()!!.tabs.single().address)
        assertTrue(store.load()!!.tabs.single().title.isEmpty())
        assertEquals("$BOOK?token=excluded#marker", model.snapshot.tabs.single().address)

        model.closeGroup(group.id)
        val closed = store.load()!!.recentlyClosed.single()
        assertEquals(group, closed.groups.single())
        assertNull(closed.tabs.single().address)
        assertTrue(closed.tabs.single().title.isEmpty())
        assertFalse(file.readText().contains("excluded"))
    }

    private companion object {
        const val START = "http://127.0.0.1:8765/"
        const val BOOK = START + "book.html"
        const val ONE = "00000000-0000-0000-0000-000000000001"
        const val TWO = "00000000-0000-0000-0000-000000000002"
    }
}

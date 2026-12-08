// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
        assertEquals(TWO, reopened.selected)
    }

    private companion object {
        const val START = "http://127.0.0.1:8765/"
        const val BOOK = START + "book.html"
        const val ONE = "00000000-0000-0000-0000-000000000001"
        const val TWO = "00000000-0000-0000-0000-000000000002"
    }
}

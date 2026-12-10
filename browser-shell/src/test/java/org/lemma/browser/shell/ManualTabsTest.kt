// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ManualTabsTest {
    @Test fun standalonePagesInstallSitePolicyBeforeTheirOnlyExternalNavigation() {
        for (privateMode in listOf(true, false)) {
            for (start in listOf(BOOK, "about:blank")) {
                val loads = mutableListOf<String>()
                val profile = if (privateMode) "Private" else "Personal"
                val page = openManualTabPage(
                    privateMode, start,
                    openPrivate = { loads.add("Private loads $it"); "Private" },
                    openPersonal = { loads.add("Personal loads $it"); "Personal" },
                    configure = { loads.add("Configure $it") },
                    navigate = { owner, url -> loads.add("$owner loads $url") },
                )
                assertEquals(profile, page)
                val expected = mutableListOf("$profile loads about:blank", "Configure $profile")
                if (start == BOOK) expected.add("$profile loads $BOOK")
                assertEquals(expected, loads)
            }
        }
    }

    @Test fun adjacentOpenAndSameAddressHaveDistinctIds() {
        val tray = ManualTabs(retainLastTab = true, newId = (1..5).map(Int::toString).iterator()::next)
        tray.open()
        tray.select("1")
        tray.open()
        tray.remember("1", BOOK)
        tray.remember("3", BOOK)
        assertEquals(listOf("1", "3", "2"), tray.snapshot.tabs.map(ManualTab::id))
        assertEquals(listOf(BOOK, BOOK, null), tray.snapshot.tabs.map(ManualTab::address))
        assertEquals("3", tray.snapshot.selected)
        val before = tray.snapshot
        tray.select("3")
        assertEquals(before, tray.snapshot)
    }

    @Test fun selectedClosePicksRightThenLeftAndBackgroundCloseKeepsSelection() {
        val tray = ManualTabs(retainLastTab = true, newId = (1..5).map(Int::toString).iterator()::next)
        repeat(3) { tray.open() }
        tray.select("2")
        tray.close("2")
        assertEquals("3", tray.snapshot.selected)
        tray.close("1")
        assertEquals("3", tray.snapshot.selected)
        tray.select("4")
        tray.close("4")
        assertEquals("3", tray.snapshot.selected)
    }

    @Test fun lastPersonalTabResetsAndLastPrivateTabEmpties() {
        val personal = ManualTabs(retainLastTab = true)
        val old = personal.snapshot.selected!!
        personal.remember(old, BOOK)
        personal.close(old)
        assertNotEquals(old, personal.snapshot.selected)
        assertEquals(1, personal.snapshot.tabs.size)
        assertNull(personal.snapshot.tabs.single().address)

        val privateTray = ManualTabs(retainLastTab = false)
        privateTray.close(privateTray.snapshot.selected!!)
        assertEquals(emptyList<ManualTab>(), privateTray.snapshot.tabs)
        assertNull(privateTray.snapshot.selected)
    }

    @Test fun failedCloseKeepsPriorStateAndLateClosedLocationIsIgnored() {
        var fail = false
        val tray = ManualTabs(retainLastTab = true, save = { _, _ ->
            if (fail) throw IOException("synthetic disk unavailable")
        })
        tray.initialize()
        tray.open()
        val before = tray.snapshot
        val closedId = before.selected!!
        fail = true
        assertThrows(IOException::class.java) { tray.close(closedId) }
        assertEquals(before, tray.snapshot)
        fail = false
        tray.close(closedId)
        val after = tray.snapshot
        tray.remember(closedId, BOOK)
        assertEquals(after, tray.snapshot)
    }

    private companion object {
        const val BOOK = "http://127.0.0.1:8765/book.html"
    }
}

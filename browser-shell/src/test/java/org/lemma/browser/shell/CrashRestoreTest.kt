// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashRestoreTest {
    private val ids = List(10) { UUID.randomUUID().toString() }
    private val lost = ids[6]
    private val original = TabSnapshot(32, ids.mapIndexed { i, id ->
        ManualTab(id, if (id == lost) null else "https://reading.invalid/page/$i")
    }, ids.last())
    private val prior = CrashMark("first", 34, 12, 1_000L, mapOf(lost to "opaque-visit-id"))
    private val current = CrashMark("second", 53, 12, 3_000L, emptyMap())
    private val interrupted = PriorExit(34, 2_000L, true)
    private fun offer(
        before: CrashMark? = prior,
        after: CrashMark = current,
        modern: Boolean = true,
        exit: PriorExit? = interrupted,
        snapshot: TabSnapshot = original,
    ) = CrashRestore.offer(before, after, modern, snapshot) { exit }

    @Test fun tenPagesNineRestoredOneOverlongWithoutCopyingAddressOrTitle() {
        val file = File.createTempFile("personal", ".tabs")
        try {
            val store = PersonalTabStore(file, "about:blank")
            val long = "https://reading.invalid/".padEnd(2049, 'x')
            val open = original.copy(tabs = original.tabs.map {
                if (it.id == lost) it.copy(address = long, title = "Article title") else it
            })
            assertFalse(store.tooLongForRestore(long.dropLast(1)))
            assertTrue(store.tooLongForRestore(long))
            assertFalse(store.tooLongForRestore(long + "?code=private"))
            assertFalse(store.tooLongForRestore(long + "#fragment"))
            store.save(original.copy(revision = 0), open)
            val restored = checkNotNull(store.load())
            assertEquals(original, restored)
            assertFalse(file.readText().contains("Article title"))
            val missing = MissingAddresses()
            assertTrue(missing.save(open, store::tooLongForRestore))
            assertFalse(missing.visit(ids.first(), "not-this-page"))
            assertTrue(missing.visit(lost, "opaque-visit-id"))
            assertEquals(prior.missing, missing.snapshot())
            val news = checkNotNull(offer(snapshot = restored))
            assertEquals(2_000L, news.ended)
            assertEquals(9, news.back.count { it })
            assertEquals(listOf(6), news.back.indices.filterNot { news.back[it] })
            assertEquals(prior.missing, news.missing)
            assertTrue(missing.save(original, store::tooLongForRestore))
            assertTrue(missing.snapshot().isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test fun cleanMovesAllIntoTheSamePersonalPutAwayList() {
        val tabs = ManualTabs(original, true).also { it.lineLook = { true } }
        val offer = checkNotNull(offer())
        assertTrue(offer.clean(tabs))
        assertEquals(1, tabs.snapshot.tabs.size)
        assertFalse(tabs.snapshot.selected in ids)
        assertEquals(original.tabs, tabs.snapshot.parked.map { it.value })
        assertFalse(offer.clean(tabs))
        assertTrue(tabs.bringBack(ids.toSet()))
        assertTrue(tabs.snapshot.tabs.map { it.id }.containsAll(ids))
    }

    @Test fun staleOfferCannotMoveANewPageOrChangedSelection() {
        val offer = checkNotNull(offer())
        val tabs = ManualTabs(original, true).also { it.lineLook = { true } }
        tabs.select(ids.first())
        assertFalse(offer.clean(tabs))
        tabs.open()
        assertFalse(offer.clean(tabs))
        assertTrue(tabs.snapshot.parked.isEmpty())
    }

    @Test fun cleanRefusesPrivateAndOff() {
        val news = checkNotNull(offer())
        assertFalse(news.clean(ManualTabs(original, false).also { it.lineLook = { true } }))
        assertFalse(news.clean(ManualTabs(original, true)))
    }

    @Test fun staleLengthMarkersDoNotAccuseAnotherPageOrParkedPages() {
        val changed = original.copy(tabs = original.tabs.filterNot { it.id == lost })
        assertTrue(checkNotNull(offer(snapshot = changed)).missing.isEmpty())
        val newer = original.copy(tabs = original.tabs.map { it.copy(address = "https://new.invalid") })
        assertTrue(checkNotNull(offer(snapshot = newer)).missing.isEmpty())
    }

    @Test fun noPriorLaunchGracefulCloseOrRecreationNeverOffers() {
        assertNull(offer(before = null))
        assertNull(offer(after = current.copy(process = prior.process)))
        assertNull(offer(exit = interrupted.copy(unexpected = false)))
        assertNull(offer(exit = null))
    }

    @Test fun rebootOrInconsistentClocksSuppressRecovery() {
        for (modern in listOf(false, true)) {
            assertNull(offer(modern = modern, after = current.copy(boot = 13)))
            assertNull(offer(modern = modern, before = prior.copy(boot = -1)))
            assertNull(offer(modern = modern, after = current.copy(opened = 500L)))
        }
        assertNull(offer(exit = interrupted.copy(pid = 44)))
        assertNull(offer(exit = interrupted.copy(ended = 999L)))
        assertNull(offer(exit = interrupted.copy(ended = 3_001L)))
    }

    @Test fun legacyUncleanMarkNeedsSameBootAndDoesNotInventAnExitTime() {
        assertNull(checkNotNull(CrashRestore.offer(prior, current, false, original) {
            error("No exit-reason API on older phones")
        }).ended)
        assertNull(offer(modern = false, before = null))
    }

    @Test fun absentSnapshotAndEmptyStartAreNotRecoveries() {
        assertNull(offer(snapshot = original.copy(revision = 0L)))
        assertNull(offer(snapshot = original.copy(tabs = listOf(ManualTab(ids.first())), selected = ids.first())))
    }
}

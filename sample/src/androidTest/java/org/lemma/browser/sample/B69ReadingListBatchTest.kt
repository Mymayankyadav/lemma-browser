// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.test.InstrumentationTestCase
import androidx.room.Room
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.history.ReadingListUndo
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real Room transactions exercise one owner action, precise Undo and its failure boundary. */
class B69ReadingListBatchTest : InstrumentationTestCase() {
    private val selected = listOf(
        "First" to "https://fixture.invalid/first",
        "Second" to "https://fixture.invalid/second",
        "Third" to "https://fixture.invalid/third",
    )

    @android.annotation.TargetApi(29)
    fun testThreeChosenPagesUseTheReadingListActionAndItsOneUndo() = B69ReadingSelectionFixture.run(instrumentation)

    @android.annotation.TargetApi(29)
    fun testShareThisPageWithAnEnrolledDeviceOrTutor() = B69ReadingSelectionFixture.share(instrumentation)

    @android.annotation.TargetApi(29)
    fun testMissingPageKeepsALongSiteExplanationAndReplacesAShortOne() =
        B69ReadingSelectionFixture.missing(instrumentation)

    @android.annotation.TargetApi(29)
    fun testReadingDistanceSurvivesTheNextPageButArticleWordsStayInMemory() =
        B69ReadingSelectionFixture.progress(instrumentation)

    fun testThreeSelectedPagesHaveOneUndoWithoutWritingHistory() = withLibrary { store, db ->
        val change = await<ReadingListUndo> { store.addReadingListBatch(selected, it) }
        assertEquals(3, change.count)
        assertEquals(3, db.history().readingList(false, "").size)
        assertTrue(db.history().recent(Long.MIN_VALUE, 20).isEmpty())
        val anotherOwner = HistoryStore.fromDatabase(db)
        assertTrue(awaitResult<Int> { anotherOwner.undoReadingListBatch(change, it) }.isFailure)
        assertEquals(3, db.history().readingList(false, "").size)
        assertEquals(3, await<Int> { store.undoReadingListBatch(change, it) })
        assertTrue(db.history().readingList(false, "").isEmpty())
        assertEquals(0, await<Int> { store.undoReadingListBatch(change, it) })
    }

    fun testDuplicatesAndLaterChangesDoNotBelongToUndo() = withLibrary { store, db ->
        val dao = db.history()
        val old = "https://fixture.invalid/old"
        dao.addReadingList(ReadingListEntry(old, "Older owner title", 1, 2, "content://fixture/old"))
        val pages = selected + selected.first() + ("Changed old title" to old) + ("Blank" to "about:blank")
        val change = await<ReadingListUndo> { store.addReadingListBatch(pages, it) }
        assertEquals(3, change.count)
        assertEquals(0, await<ReadingListUndo> { store.addReadingListBatch(pages, it) }.count)
        dao.markReadingListRead(selected[1].second, 200)
        dao.setReadingListOfflineCopy(selected[2].second, "content://fixture/third")
        assertEquals(1, await<Int> { store.undoReadingListBatch(change, it) })
        val kept = dao.readingList(false, "") + dao.readingList(true, "")
        assertEquals(setOf(old, selected[1].second, selected[2].second), kept.map { it.address }.toSet())
        val existing = kept.single { it.address == old }
        assertEquals("Older owner title", existing.title)
        assertEquals(1L, existing.savedAt)
        assertEquals(2L, existing.readAt)
        assertEquals("content://fixture/old", existing.offlineCopyUri)
        assertEquals(setOf(old, selected[2].second),
            await<List<ReadingListEntry>> { store.savedReadingCopies(it) }.map { it.address }.toSet())
    }

    fun testFailedUndoRollsBackEveryRowAndDoesNotConsumeTheAction() = withLibrary { store, db ->
        val change = await<ReadingListUndo> { store.addReadingListBatch(selected, it) }
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fixture_refuse_reading_delete " +
            "BEFORE DELETE ON reading_list WHEN OLD.address = 'https://fixture.invalid/second' " +
            "BEGIN SELECT RAISE(ABORT, 'fixture refusal'); END")
        assertTrue(awaitResult<Int> { store.undoReadingListBatch(change, it) }.isFailure)
        assertEquals(3, db.history().readingList(false, "").size)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fixture_refuse_reading_delete")
        assertEquals(3, await<Int> { store.undoReadingListBatch(change, it) })
        assertTrue(db.history().readingList(false, "").isEmpty())
    }

    private fun withLibrary(run: (HistoryStore, HistoryDatabase) -> Unit) {
        val context = instrumentation.targetContext
        val name = "b69-reading-batch-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, HistoryDatabase::class.java, name).build()
        try { run(HistoryStore.fromDatabase(db), db) }
        finally { db.close(); context.deleteDatabase(name) }
    }

    private fun <T> await(start: ((Result<T>) -> Unit) -> Unit): T = awaitResult(start).getOrThrow()

    private fun <T> awaitResult(start: ((Result<T>) -> Unit) -> Unit): Result<T> {
        val results = LinkedBlockingQueue<Result<T>>()
        start { results.add(it) }
        return checkNotNull(results.poll(10, TimeUnit.SECONDS)) { "Reading list callback missing" }
    }
}

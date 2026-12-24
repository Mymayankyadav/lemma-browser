// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.features.B33DownloadTestHooks
import org.lemma.browser.shell.features.DownloadController
import org.lemma.browser.shell.features.DownloadFileAction
import org.lemma.browser.shell.features.DownloadState
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33PdfRecoveryFixture {
    private val bytes = "%PDF-1.7\nsynthetic recovery fixture\n".toByteArray()

    @JvmStatic fun recover(context: Context) {
        val store = HistoryStore.personal(context)
        for (linkFailed in listOf(false, true)) {
            val id = UUID.randomUUID().toString()
            val address = "https://fixture.invalid/recovered-$id"
            val title = "Recovered $id"
            val directory = File(context.cacheDir, "b33-recovery-$id")
            val media = publishedPdf(context, title)
            var controller: DownloadController? = null
            try {
                assertTrue(entries(store, address).isEmpty())
                B33DownloadTestHooks.seedPublishedPdf(directory, address, title, media, bytes.size.toLong(), linkFailed)
                val recovered = B33DownloadTestHooks.recover(context, directory)
                controller = recovered
                await("Recovered publication links Reading list before Complete") {
                    recovered.records().singleOrNull()?.state == DownloadState.COMPLETE
                }
                val entry = entries(store, address).single()
                assertEquals(title, entry.title)
                assertEquals(media.toString(), entry.offlineCopyUri)
                assertTrue(context.contentResolver.openInputStream(media)!!.use { it.readBytes() }.contentEquals(bytes))
                remove(store, address)
                B33DownloadTestHooks.stop(recovered)
                val restored = B33DownloadTestHooks.recover(context, directory)
                controller = restored
                await("Completed download is restored") { restored.records().singleOrNull()?.state == DownloadState.COMPLETE }
                assertTrue("A completed save does not undo the owner's later Reading list removal", entries(store, address).isEmpty())
            } finally {
                controller?.let(B33DownloadTestHooks::stop)
                context.contentResolver.delete(media, null, null)
                remove(store, address)
                directory.deleteRecursively()
            }
        }
    }

    @JvmStatic fun failedLink(activity: MainActivity, instrumentation: Instrumentation) {
        val id = UUID.randomUUID().toString()
        val address = "https://fixture.invalid/link-$id"
        val title = "Link $id"
        val trigger = "b33_link_" + id.replace("-", "")
        val store = HistoryStore.personal(activity)
        val downloads = DownloadController.forContext(activity)
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java,
            File(activity.noBackupFilesDir, "lemma-browsing.db").absolutePath)
            .addMigrations(HistoryDatabase.MIGRATION_1_2, HistoryDatabase.MIGRATION_2_3).build()
        fun row() = downloads.records().firstOrNull { it.matchesSource(address) }
        try {
            database.openHelper.writableDatabase.execSQL("CREATE TRIGGER $trigger BEFORE INSERT ON reading_list " +
                "WHEN NEW.address = '$address' BEGIN SELECT RAISE(ABORT, 'Synthetic offline link failure'); END")
            instrumentation.runOnMainSync { B33DownloadTestHooks.enqueuePdf(downloads, address, title, bytes) }
            await("Room failure leaves an actionable Failed row") { row()?.state == DownloadState.FAILED }
            val failed = checkNotNull(row())
            assertTrue(failed.canRetry)
            assertTrue(entries(store, address).isEmpty())
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER $trigger")
            instrumentation.runOnMainSync { downloads.retry(activity, failed.id) }
            await("Retry links the already-published file without regenerating its page") { row()?.state == DownloadState.COMPLETE }
            assertEquals(failed.id, row()?.id)
            val entry = entries(store, address).single()
            assertEquals(title, entry.title)
            val uri = Uri.parse(checkNotNull(entry.offlineCopyUri))
            assertTrue(activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.contentEquals(bytes))
            activity.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf("$title.pdf"), null)!!.use {
                assertEquals("Retry reuses the published PDF", 1, it.count)
            }
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS $trigger")
            row()?.let { record ->
                if (record.state == DownloadState.COMPLETE) {
                    val deleted = LinkedBlockingQueue<Boolean>()
                    downloads.perform(activity, record.id, DownloadFileAction.DELETE) { deleted.add(it) }
                    assertEquals(true, deleted.poll(10, TimeUnit.SECONDS))
                } else {
                    activity.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf("$title.pdf"))
                    downloads.remove(record.id) { }
                }
            }
            remove(store, address)
            database.close()
        }
    }

    private fun publishedPdf(context: Context, title: String): Uri {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "$title.pdf")
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }))
        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun entries(store: HistoryStore, address: String): List<ReadingListEntry> {
        val result = LinkedBlockingQueue<List<ReadingListEntry>>()
        store.readingList(false, address) { result.add(it.getOrThrow()) }
        return checkNotNull(result.poll(10, TimeUnit.SECONDS))
    }

    private fun remove(store: HistoryStore, address: String) {
        val result = LinkedBlockingQueue<Boolean>()
        store.removeReadingList(address) { result.add(it.isSuccess) }
        assertEquals(true, result.poll(10, TimeUnit.SECONDS))
    }

    private fun await(description: String, check: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        do { if (check()) return; SystemClock.sleep(50) } while (SystemClock.elapsedRealtime() < until)
        assertTrue(description, false)
    }
}

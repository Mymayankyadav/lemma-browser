// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.features.B33DownloadTestHooks
import org.lemma.browser.shell.history.HistoryStore
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33LegacyGrantFixture {
    @Suppress("DEPRECATION")
    @JvmStatic fun run(context: Context) {
        B33DownloadTestHooks.verifyLegacyResume(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val resolver = context.contentResolver
        val id = UUID.randomUUID().toString()
        val address = "https://fixture.invalid/legacy-$id"
        val store = HistoryStore.personal(context)
        val media = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "lemma-b33-$id.pdf")
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }))
        try {
            resolver.openOutputStream(media)!!.use { it.write("original PDF".toByteArray()) }
            val path = resolver.query(media, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); it.getString(0)
            }
            val file = File(path)
            val grant = B33DownloadTestHooks.legacyUri(context, id, file, "application/pdf")
            assertEquals("application/pdf", resolver.getType(grant.buildUpon().appendQueryParameter("type", "text/plain").build()))
            assertEquals("original PDF", resolver.openInputStream(grant)!!.bufferedReader().use { it.readText() })
            val linked = LinkedBlockingQueue<Boolean>()
            store.saveReadingListOfflineCopy(address, "Legacy offline", grant.toString()) { linked.add(it.isSuccess) }
            assertEquals(true, linked.poll(10, TimeUnit.SECONDS))
            file.writeText("unrelated replacement file")
            val persisted = LinkedBlockingQueue<String>()
            store.readingList(false, address) { persisted.add(checkNotNull(it.getOrThrow().single().offlineCopyUri)) }
            val offline = Uri.parse(checkNotNull(persisted.poll(10, TimeUnit.SECONDS)))
            for (uri in listOf(grant, offline)) {
                val error = runCatching { resolver.openInputStream(uri)?.use { it.read() } }.exceptionOrNull()
                assertNotNull(error)
                assertTrue(error is FileNotFoundException)
            }
            assertEquals("unrelated replacement file", file.readText())
        } finally {
            resolver.delete(media, null, null)
            val removed = LinkedBlockingQueue<Boolean>()
            store.removeReadingList(address) { removed.add(it.isSuccess) }
            assertEquals(true, removed.poll(10, TimeUnit.SECONDS))
        }
    }
}

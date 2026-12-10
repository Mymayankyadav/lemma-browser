// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.features.B33PickerTestHooks
import java.io.File
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33PickerFixture {
    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val resolver = activity.contentResolver
        val documents = (1..2).map { number ->
            checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "b33-picker-${UUID.randomUUID()}.txt")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            })).also { uri -> resolver.openOutputStream(uri)!!.use { it.write("fixture $number".toByteArray()) } }
        }
        fun picker() = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
        fun monitor(data: Intent): Instrumentation.ActivityMonitor {
            val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addDataType("*/*")
            }
            return instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK, data), true)
        }
        try {
            for (multiple in listOf(false, true)) {
                val selection = if (multiple) Intent().apply {
                    clipData = ClipData.newRawUri("fixtures", documents[0]).apply { addItem(ClipData.Item(documents[1])) }
                } else Intent().setData(documents[0])
                val stub = monitor(selection)
                try {
                    val returned = LinkedBlockingQueue<Pair<Boolean, List<Uri>>>()
                    instrumentation.runOnMainSync {
                        B33PickerTestHooks.pick(activity, picker().putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)) { accepted, files ->
                            returned.add(accepted to files)
                        }
                    }
                    val result = checkNotNull(returned.poll(15, TimeUnit.SECONDS)) { "Web picker did not return to the owner" }
                    assertTrue(result.first)
                    assertEquals(if (multiple) 2 else 1, result.second.size)
                    result.second.forEachIndexed { index, uri ->
                        assertEquals("file", uri.scheme)
                        val file = File(checkNotNull(uri.path))
                        assertEquals("fixture ${index + 1}", file.readText())
                        val upload = file.parentFile!!
                        val owner = upload.parentFile!!
                        assertTrue(upload.name.startsWith("upload-"))
                        assertEquals(upload.name.removePrefix("upload-"), UUID.fromString(upload.name.removePrefix("upload-")).toString())
                        assertEquals(owner.name, UUID.fromString(owner.name).toString())
                        assertEquals(File(activity.cacheDir, "lemma-handoffs").canonicalFile, owner.parentFile!!.canonicalFile)
                        assertTrue(File(owner, ".lease").isFile)
                        file.parentFile!!.deleteRecursively()
                    }
                } finally { instrumentation.removeMonitor(stub) }
            }
            val stub = monitor(Intent().setData(documents[0]))
            try {
                val returned = LinkedBlockingQueue<Pair<Uri?, AutoCloseable?>>()
                instrumentation.runOnMainSync {
                    B33PickerTestHooks.document(activity, picker()) { uri, lease -> returned.add(uri to lease) }
                }
                val selected = checkNotNull(returned.poll(15, TimeUnit.SECONDS))
                assertEquals(documents[0], selected.first)
                assertEquals("fixture 1", resolver.openInputStream(checkNotNull(selected.first))!!.bufferedReader().use { it.readText() })
                instrumentation.runOnMainSync { checkNotNull(selected.second).close() }
                B33DownloadFixture.control(activity, instrumentation, "Menu")
            } finally { instrumentation.removeMonitor(stub) }
        } finally { documents.forEach { resolver.delete(it, null, null) } }
    }
}

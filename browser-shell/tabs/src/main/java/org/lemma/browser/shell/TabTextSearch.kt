// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.ContentResolver
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.pagetools.ReadingProgress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal data class PageHit(val address: String, val title: String, val count: Int)

internal fun mentionPrefix(words: String, privateMode: Boolean): String? =
    words.trim().takeIf { !privateMode && it.codePoints().filter(Character::isLetter).count() >= 3 &&
        it.none(Char::isWhitespace) && !it.startsWith('/') }

/** Only titles, addresses and counts return to the tray. Copies are read locally without opening a web session. */
internal class TabTextSearch(
    private val store: HistoryStore,
    private val resolver: ContentResolver,
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val disk: ExecutorService = Executors.newSingleThreadExecutor()
    private var request = 0L
    private var running: Future<*>? = null

    fun find(prefix: String, result: (List<PageHit>) -> Unit) {
        cancel()
        val generation = request
        store.savedReadingCopies { saved ->
            if (generation != request) return@savedReadingCopies
            val entries = saved.getOrNull().orEmpty()
            running = disk.submit {
                val found = mutableListOf<PageHit>()
                for (entry in entries) {
                    if (Thread.currentThread().isInterrupted) return@submit
                    val hits = try { count(entry, prefix) } catch (_: Exception) { 0 }
                    if (hits > 0) found.add(PageHit(entry.address, entry.title, hits))
                }
                main.post { if (generation == request) result(found) }
            }
        }
    }

    fun cancel() {
        request++
        running?.cancel(true)
        running = null
    }

    override fun close() {
        cancel()
        disk.shutdownNow()
    }

    private fun count(entry: ReadingListEntry, prefix: String): Int {
        val uri = entry.offlineCopyUri?.let(Uri::parse)?.takeIf { it.scheme == "content" } ?: return 0
        return when (resolver.getType(uri)?.substringBefore(';')) {
            "text/plain" -> resolver.openInputStream(uri)?.bufferedReader()?.use { stream ->
                var count = 0
                while (!Thread.currentThread().isInterrupted) {
                    val line = stream.readLine() ?: break
                    count += ReadingProgress.mentionsIn(line, prefix)
                }
                count
            } ?: 0
            "application/pdf" -> if (Build.VERSION.SDK_INT >= 35) pdfCount(uri, prefix) else 0
            else -> 0
        }
    }

    @android.annotation.TargetApi(35)
    private fun pdfCount(uri: Uri, prefix: String): Int {
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: return 0
        val document = try { PdfRenderer(descriptor) } catch (error: Exception) {
            descriptor.close()
            throw error
        }
        return document.use { pdf ->
            var count = 0
            for (index in 0 until pdf.pageCount) {
                if (Thread.currentThread().isInterrupted) break
                pdf.openPage(index).use { page ->
                    for (part in page.textContents) count += ReadingProgress.mentionsIn(part.text, prefix)
                }
            }
            count
        }
    }
}

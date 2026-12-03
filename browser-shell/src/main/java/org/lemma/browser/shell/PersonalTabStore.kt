// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** The personal host supplies its exact, restorable addresses. Empty addresses restore the start page. */
internal class PersonalTabStore(private val file: File, restorable: Set<String>) {
    private val restorable = restorable.toSet()

    init {
        require(this.restorable.all { address ->
            val uri = URI(address)
            address.length in 1..2048 && uri.scheme in setOf("http", "https") && uri.host != null &&
                uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null
        })
    }

    fun addressFor(location: String): String? = location.takeIf(restorable::contains)

    fun load(): TabSnapshot? {
        if (!file.isFile || file.length() !in 1..MAX_BYTES) return null
        val content = file.readText()
        if (!content.endsWith('\n')) return null
        val lines = content.dropLast(1).split('\n')
        val header = lines.first().split('\t')
        if (header.size != 4 || header[0] != VERSION) return null
        val revision = header[1].toLongOrNull()?.takeIf { it in 1 until Long.MAX_VALUE } ?: return null
        val rows = header[3].toIntOrNull()?.takeIf { it in 1..MAX_TABS } ?: return null
        if (lines.size != rows + 1) return null
        val tabs = lines.drop(1).asSequence().mapNotNull { row ->
            val fields = row.split('\t')
            if (fields.size != 2 || !TAB_ID.matches(fields[0])) null
            else ManualTab(fields[0], addressFor(fields[1]))
        }.distinctBy(ManualTab::id).take(MAX_TABS).toList()
        if (tabs.isEmpty()) return null
        val selected = tabs.firstOrNull { it.id == header[2] }?.id ?: tabs.first().id
        return TabSnapshot(revision, tabs, selected)
    }

    @Throws(IOException::class)
    fun save(previous: TabSnapshot, next: TabSnapshot) {
        // Both activity instances, if Android creates more than one, write serially on the UI thread.
        if ((load()?.revision ?: 0L) != previous.revision) throw IOException("Stale personal tab snapshot")
        val content = buildString {
            append(VERSION).append('\t').append(next.revision).append('\t').append(next.selected)
                .append('\t').append(next.tabs.size).append('\n')
            next.tabs.forEach { tab ->
                append(tab.id).append('\t').append(tab.address?.let(::addressFor).orEmpty()).append('\n')
            }
        }
        val buffer = content.toByteArray(Charsets.UTF_8)
        if (buffer.size > MAX_BYTES) throw IOException("Personal tab snapshot is too large")
        val pending = File.createTempFile(file.name, ".pending", file.parentFile)
        try {
            FileOutputStream(pending).use { stream ->
                stream.write(buffer)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private companion object {
        const val VERSION = "lemma-tabs-v1"
        const val MAX_BYTES = 64 * 1024L
        val TAB_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    }
}

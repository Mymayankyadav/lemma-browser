// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Empty addresses restore the start page. Login query and fragment data stay in the live tab. */
internal class PersonalTabStore(
    private val file: File,
    private val startPage: String,
    private val persistence: Persistence? = null,
) : AutoCloseable {
    interface Persistence : AutoCloseable {
        fun load(): TabSnapshot?
        fun save(previous: TabSnapshot, next: TabSnapshot)
    }

    fun addressFor(location: String): String? {
        if (location == startPage || location.length !in 1..2048) return null
        val address = webAddress(location) ?: return null
        return location.takeIf { address.rawQuery == null && address.rawFragment == null }
    }

    @Throws(IOException::class)
    fun load(): TabSnapshot? = synchronized(disk) {
        if (persistence == null) loadLegacy() else persistence.load()
    }

    private fun loadLegacy(): TabSnapshot? {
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
    fun save(previous: TabSnapshot, next: TabSnapshot) = synchronized(disk) {
        val after = safeSnapshot(next)
        if (persistence == null) {
            if ((loadLegacy()?.revision ?: 0L) != previous.revision) throw IOException("Stale personal tab snapshot")
            writeLegacy(after)
        } else {
            val before = safeSnapshot(previous)
            persistence.save(before, after)
            if (previous.revision == 0L || before.selected != after.selected || legacyTabs(before) != legacyTabs(after)) {
                // Room is already committed. A failed compatibility write must not roll back the live state.
                try {
                    writeLegacy(after)
                } catch (_: IOException) {
                    // A later change to the open tabs can update the B7 mirror.
                }
            }
        }
    }

    private fun safeSnapshot(snapshot: TabSnapshot) = snapshot.copy(
        tabs = snapshot.tabs.map(::safeTab),
        recentlyClosed = snapshot.recentlyClosed.map { it.copy(tabs = it.tabs.map(::safeTab)) },
    )

    private fun safeTab(tab: ManualTab): ManualTab {
        val safeAddress = tab.address?.let(::addressFor)
        val title = if (safeAddress != null || tab.address == null || tab.address == startPage) tab.title else ""
        return tab.copy(address = safeAddress, title = title)
    }

    private fun legacyTabs(snapshot: TabSnapshot) = snapshot.tabs.map { it.id to it.address }

    private fun writeLegacy(next: TabSnapshot) {
        val content = buildString {
            append(VERSION).append('\t').append(next.revision).append('\t').append(next.selected)
                .append('\t').append(next.tabs.size).append('\n')
            next.tabs.forEach { tab ->
                append(tab.id).append('\t').append(tab.address.orEmpty()).append('\n')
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

    override fun close() = synchronized(disk) { persistence?.close() ?: Unit }

    companion object {
        const val LEGACY_FILE_NAME = "manual-personal-tabs.v1"
        private const val VERSION = "lemma-tabs-v1"
        private const val MAX_BYTES = 64 * 1024L
        private val TAB_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val disk = Any()
    }
}

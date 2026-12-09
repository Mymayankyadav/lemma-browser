// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

/** Kept with personal history in the app's no-backup directory. */
internal class NewTabShortcutStore(private val file: File) {
    @Throws(IOException::class)
    fun load(): ShortcutState = synchronized(lock) { read() }

    @Throws(IOException::class)
    fun update(change: (ShortcutState) -> ShortcutState?): Boolean = synchronized(lock) {
        val previous = read()
        val next = change(previous) ?: return@synchronized false
        if (next != previous) write(next)
        true
    }

    private fun read(): ShortcutState {
        if (!file.exists()) return ShortcutState()
        val properties = Properties()
        try {
            file.inputStream().buffered().use { properties.load(it) }
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid shortcut file", error)
        }
        if (properties.getProperty("version") != "1") throw IOException("Unsupported shortcut file")
        val count = properties.getProperty("count")?.toIntOrNull()?.takeIf { it in 0..SHORTCUT_SLOT_COUNT }
            ?: throw IOException("Invalid shortcut count")
        val saved = (0 until count).map { index ->
            val address = properties.getProperty("$index.address", "")
            val name = properties.getProperty("$index.name", "")
            val shortcut = newShortcut(name, address) ?: throw IOException("Invalid saved shortcut")
            val slot = properties.getProperty("$index.position")?.let {
                it.toIntOrNull()?.takeIf { position -> position in 0 until SHORTCUT_SLOT_COUNT }
                    ?: throw IOException("Invalid shortcut position")
            }
            shortcut.copy(pinnedPosition = slot)
        }
        val removed = properties.stringPropertyNames().asSequence()
            .filter { it.startsWith(REMOVED_PREFIX) }
            .map { it.removePrefix(REMOVED_PREFIX) }
            .toSet()
        return ShortcutState(saved, removed)
    }

    private fun write(state: ShortcutState) {
        val properties = Properties().apply {
            setProperty("version", "1")
            setProperty("count", state.saved.size.toString())
            state.saved.forEachIndexed { index, shortcut ->
                setProperty("$index.address", shortcut.address)
                setProperty("$index.name", shortcut.name)
                shortcut.pinnedPosition?.let { setProperty("$index.position", it.toString()) }
            }
            state.removedSites.forEach { setProperty("$REMOVED_PREFIX$it", "true") }
        }
        val pending = File.createTempFile(file.name, ".pending", file.parentFile)
        try {
            FileOutputStream(pending).use { stream ->
                properties.store(stream, null)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    private companion object {
        const val REMOVED_PREFIX = "removed."
        val lock = Any()
    }
}

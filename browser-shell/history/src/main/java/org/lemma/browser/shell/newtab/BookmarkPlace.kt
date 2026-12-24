// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import android.content.Context
import java.io.File

/** A save changes only the place that the owner saw when opening this form. */
internal class BookmarkPlace(private val store: NewTabShortcutStore, private val originalAddress: String) {
    constructor(context: Context, originalAddress: String) :
        this(NewTabShortcutStore(File(context.noBackupFilesDir, "lemma-new-tab-shortcuts.v1")), originalAddress)

    private val before = store.load()
    private val original = before.saved.firstOrNull { it.address == originalAddress }
    val full = original == null && before.saved.size >= SHORTCUT_SLOT_COUNT
    var selected = original != null

    fun save(title: String, address: String): Boolean {
        if (!selected && original == null) return true
        val candidate = newShortcut(title.trim().ifEmpty { address }, address) ?: return false
        return store.update { current ->
            val existing = current.saved.firstOrNull { it.address == originalAddress }
            if (existing != original) return@update null
            when {
                !selected && existing != null -> current.remove(existing)
                current.saved.any { it.address == address && it != existing } -> null
                else -> current.save(candidate.copy(pinnedPosition = existing?.pinnedPosition), existing)
            }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

/** All deletions still inside the visible Undo window remain reversible together. */
internal class LibraryUndo {
    private val actions = mutableListOf<() -> Unit>()
    val pending: Boolean get() = actions.isNotEmpty()

    fun add(action: (() -> Unit)?) { if (action != null) actions.add(action) }

    fun restore() {
        val restoring = actions.toList()
        actions.clear()
        restoring.forEach { it() }
    }

    fun expire() { actions.clear() }
}

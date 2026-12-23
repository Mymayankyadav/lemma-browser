// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

/** Only new rows from this owner action belong to its one Undo. */
class ReadingListUndo internal constructor(
    internal val owner: HistoryStore,
    internal val added: List<ReadingListEntry>,
) {
    val count: Int get() = added.size
    internal var used = false
}

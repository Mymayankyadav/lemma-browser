// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo

/** A single document's pending popup decisions. Each request retains its own policy check. */
internal class LinePopups(val generation: Long) {
    private data class Entry(val current: () -> Boolean, val resolve: (Boolean) -> Unit)
    private val entries = ArrayList<Entry>()
    private var settled = false
    var changed: ((Int) -> Unit)? = null
    val count get() = entries.size

    fun add(current: () -> Boolean, resolve: (Boolean) -> Unit) {
        if (settled || count >= 8 || !current()) return resolve(false)
        entries.add(Entry(current, resolve))
        changed?.invoke(count)
    }

    fun finish(show: Boolean, displayed: Int = count) {
        if (settled) return
        settled = true
        changed = null
        val pending = entries.toList()
        entries.clear()
        for ((index, entry) in pending.withIndex()) {
            entry.resolve(show && index < displayed && entry.current())
        }
    }
}

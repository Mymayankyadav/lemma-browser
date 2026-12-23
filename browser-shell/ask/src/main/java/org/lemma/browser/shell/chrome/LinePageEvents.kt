// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import org.lemma.browser.approvals.look.PageEvents
import org.lemma.browser.approvals.look.PageRef

/** Runs on the host UI thread. No page data is persisted or sent outside this window. */
internal class LinePageEvents : PageEvents {
    private val listeners = LinkedHashSet<PageEvents.Listener>()
    private var visible: PageRef? = null

    override fun add(listener: PageEvents.Listener) { listeners.add(listener) }
    override fun remove(listener: PageEvents.Listener) { listeners.remove(listener) }

    private inline fun fire(event: PageEvents.Listener.() -> Unit) {
        listeners.toList().forEach {
            if (it in listeners) try { it.event() } catch (_: Exception) {
                // A failed observer must neither break navigation nor disclose a page in diagnostics.
            }
        }
    }

    fun display(next: PageRef?) {
        val previous = visible
        visible = next
        if (previous?.id == next?.id && previous?.session === next?.session) return
        if (previous != null) fire { hidden(previous) }
        if (next != null && visible === next) fire { shown(next) }
    }

    fun loaded(page: PageRef) = fire { loaded(page) }

    fun closed(page: PageRef) {
        if (visible?.id == page.id) display(null)
        fire { closed(page) }
    }

    fun clear() {
        display(null)
        listeners.clear()
    }
}

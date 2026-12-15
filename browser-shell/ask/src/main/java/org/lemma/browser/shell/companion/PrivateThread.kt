// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.PrivateCompanionEventKind

/** B51 has no CompanionThread, pinned-answer, hand-off, Inbox or history dependency. */
internal class PrivateThread {
    private val live = mutableListOf<PrivateCompanionEvent>()

    fun append(event: PrivateCompanionEvent): Boolean {
        if (!event.transient || event.text.isBlank() || event.text.length > MAX_TEXT ||
            event.text.length + (event.context?.length ?: 0) > MAX_TEXT || live.size >= MAX_EVENTS) return false
        // Opening setup carries no page, draft or chat data into the new task.
        if (event.kind == PrivateCompanionEventKind.NEW_TASK && event.text != NEW_TASK) return false
        val withPage = event.kind == PrivateCompanionEventKind.ASK_PAGE || event.kind == PrivateCompanionEventKind.SELECTION
        if (withPage != (!event.context.isNullOrBlank() && !event.origin.isNullOrBlank())) return false
        if (!withPage && (event.context != null || event.origin != null)) return false
        live.add(event)
        return true
    }

    fun snapshot(): List<PrivateCompanionEvent> = live.toList()

    fun clear() = live.clear()

    companion object {
        const val NEW_TASK = "New task"
        const val MAX_TEXT = 8192
        const val MAX_EVENTS = 32
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.newtab

import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.shell.companion.drive.DriveTaskRef
import org.lemma.browser.shell.companion.drive.DriveTaskSnapshot
import org.lemma.browser.shell.profiles.TabProfileKind

/** The task surface needs no page address, event payload, file, or sign-in data. */
internal data class LineTask(
    val ref: DriveTaskRef, val generation: Long?, val title: String, val assistant: Assistant, val pages: Int,
)

internal fun DriveTaskSnapshot.lineTask(stopped: DriveTaskRef?): LineTask? {
    if (task == stopped || title.isBlank()) return null
    val pages = liveTabs.filter { it.profile == TabProfileKind.PERSONAL }.distinctBy { it.ref }.size
    return LineTask(task, generation, title, assistant, pages)
}

internal class LineTaskSource(
    private val read: () -> LineTask?,
    private val show: () -> Unit,
) {
    private var last: LineTask? = null
    private val listeners = linkedSetOf<(LineTask?) -> Unit>()

    fun listen(receive: (LineTask?) -> Unit): AutoCloseable {
        refresh()
        if (listeners.isEmpty()) last = read()
        listeners.add(receive)
        receive(last)
        return AutoCloseable {
            listeners.remove(receive)
            if (listeners.isEmpty()) last = null
        }
    }

    fun refresh() {
        if (listeners.isEmpty()) return
        val task = read()
        if (task == last) return
        last = task
        listeners.toList().forEach { it(task) }
    }

    fun open(task: LineTask) {
        if (listeners.isNotEmpty() && read() == task) show() else refresh()
    }
}

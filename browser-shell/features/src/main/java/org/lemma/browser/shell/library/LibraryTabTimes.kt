// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.content.Context
import org.lemma.browser.shell.TabSnapshot

/** Stores a personal tab's last use without recording its location twice. */
internal class LibraryTabTimes(context: Context) {
    private val times = context.getSharedPreferences("lemma-personal-tab-times", Context.MODE_PRIVATE)

    fun synchronize(previous: TabSnapshot, next: TabSnapshot) {
        val before = if (previous.revision == 0L) emptySet() else previous.tabs.mapTo(mutableSetOf()) { it.id }
        val after = next.tabs.mapTo(mutableSetOf()) { it.id }
        if (before == after) return
        val now = System.currentTimeMillis()
        val editor = times.edit()
        (before - after).forEach(editor::remove)
        (after - before).forEach { editor.putLong(it, now) }
        editor.apply()
    }

    fun noteUse(id: String) {
        times.edit().putLong(id, System.currentTimeMillis()).apply()
    }

    fun inWindow(tabIds: List<String>, since: Long, until: Long): List<String> = tabIds.filter { id ->
        val unknown = !times.contains(id)
        if (unknown) since == Long.MIN_VALUE && until == Long.MAX_VALUE
        else times.getLong(id, Long.MIN_VALUE) in since..until
    }
}

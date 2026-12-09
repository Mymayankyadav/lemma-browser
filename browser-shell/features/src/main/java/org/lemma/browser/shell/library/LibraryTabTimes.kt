// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.content.Context
import org.lemma.browser.shell.ManualTab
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

    fun inWindow(tabs: List<ManualTab>, since: Long, until: Long): List<String> =
        tabs.filter { tab ->
            val used = times.getLong(tab.id, tab.lastTouchedAt)
            if (used == 0L) since == Long.MIN_VALUE && until == Long.MAX_VALUE
            else used in since..until
        }.map(ManualTab::id)
}

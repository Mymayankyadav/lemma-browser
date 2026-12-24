// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.NameShield

/**
 * B60: when the open Drive group may say which page each tab shows. It keeps no title: each change reads them again
 * and hands the group all of them. A Private one needs a protected window that is in front, and a Private side that
 * is not locked. UI thread only.
 */
class DriveGroupNames(
    /** Null where the window cannot be protected: Private tabs then keep their numbers. */
    private val shield: NameShield?,
    private val read: () -> Map<DriveTabBinding, String>,
) {
    private var rows = emptyMap<String, DriveTabProfile>()
    private var show: ((Map<String, String?>) -> Unit)? = null
    private var front = false
    private var locked = false
    private var wanted = false
    private var allowed = false

    /** A new group view, still without names, and the tabs it stands for. */
    fun opened(rows: Map<String, DriveTabProfile>, show: (Map<String, String?>) -> Unit) {
        this.rows = rows
        this.show = show
        update()
        draw()
    }

    /** Call before the group view goes, for whatever reason. */
    fun closed() {
        show?.invoke(emptyMap())
        show = null
        rows = emptyMap()
        update()
    }

    fun front(front: Boolean) {
        this.front = front
        update()
    }

    fun locked(locked: Boolean) {
        this.locked = locked
        update()
    }

    fun changed() = draw()

    private fun update() {
        val next = shield != null && show != null && front && !locked && rows.containsValue(DriveTabProfile.PRIVATE)
        if (next == wanted) return
        wanted = next
        if (next) shield?.raise {
            allowed = true
            draw()
        } else {
            allowed = false
            draw()
            shield?.lower()
        }
    }

    private fun draw() {
        val view = show ?: return
        // A tab that changed its profile since the group was drawn is another tab.
        view(read().filterKeys { rows[it.tabRef] == it.profile && (allowed || it.profile == DriveTabProfile.PERSONAL) }
            .mapKeys { it.key.tabRef })
    }
}

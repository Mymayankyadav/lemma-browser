// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.window

import org.lemma.browser.core.NameShield

/**
 * B60: what this window knows of the other window's tabs, and when it may know their names. It holds nothing of
 * Android, so that tests can check every way a name has to go. UI thread only.
 */
internal class OtherTabs(
    private val privateMode: Boolean,
    /** Null for the Private window: it is protected from its first frame. */
    private val shield: NameShield?,
    /** Tells the other window whether this one can take titles. It sends none before that. */
    private val askTitles: (Boolean) -> Unit,
) {
    /** This window's tab list and count. */
    interface Viewer {
        fun otherTabsChanged()
        /** Every title of the other window that may stand in a view now. All others go in this same call. */
        fun showOtherTitles(titles: Map<SharedTabKey, String>)
    }

    var viewer: Viewer? = null
    private var shared: SharedTabs? = null
    private var order = emptyList<String>()
    private var adoptOrder = true
    private var listShown = false
    private var front = false
    private var switching = false
    private var wanted = false
    private var allowed = false

    val tabs: List<SharedTab> get() = shared?.tabs.orEmpty()
    val locked: Boolean get() = shared?.locked == true
    val titles: Map<SharedTabKey, String>
        get() = tabs.mapNotNull { tab -> tab.title?.let { tab.key to it } }.toMap()

    /** The places both kinds had when this window last drew them. */
    val lastOrder: List<String> get() = order

    /** Only the window in front forgets places, because only it sees both sides. */
    fun arrange(own: List<String>, opener: (String) -> String? = { null }): List<String> {
        val other = tabs.map { it.key.ref }
        val merged = if (privateMode) mergeTabOrder(order, other, own, opener) else mergeTabOrder(order, own, other, opener)
        if (front && shared != null) order = merged
        return merged
    }

    fun listShown(shown: Boolean) {
        listShown = shown
        update()
    }

    /** Where this window stands. Anything but the front, or Lemma's own way to the other window, ends the titles. */
    fun place(front: Boolean, switching: Boolean) {
        this.front = front
        this.switching = switching
        update()
    }

    /** The window is off the screen. After a switch by Lemma the other window decides the order next. */
    fun hidden(switched: Boolean) {
        if (switched) adoptOrder = true
        place(front = false, switching = false)
    }

    fun linked() {
        if (allowed) askTitles(true)
    }

    fun received(next: SharedTabs) {
        if (adoptOrder && next.order.isNotEmpty()) order = next.order
        adoptOrder = false
        val before = shared
        val shown = if (allowed) next else next.withoutTitles()
        shared = shown
        // Straight into the views: the list's own redraw waits while a finger or a menu holds it.
        viewer?.showOtherTitles(titles)
        update()
        if (!shown.withoutTitles().sameAs(before?.withoutTitles())) viewer?.otherTabsChanged()
    }

    /** The other window closed, its process ended, or there never was one. */
    fun gone() {
        if (shared == null) return
        shared = null
        update()
        viewer?.otherTabsChanged()
    }

    private fun update() {
        val next = listShown && (front || (switching && wanted)) && !locked && tabs.isNotEmpty()
        if (next == wanted) return
        wanted = next
        if (!next) {
            allowed = false
            shared = shared?.withoutTitles()
            viewer?.showOtherTitles(emptyMap())
            askTitles(false)
            shield?.lower()
            return
        }
        val ask = {
            allowed = true
            askTitles(true)
        }
        if (shield == null) ask() else shield.raise(ask)
    }
}

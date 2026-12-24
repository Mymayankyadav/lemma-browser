// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import org.lemma.browser.shell.tabs.TabSessionKind

/** A menu choice belongs to the displayed document, never to the window or the next tab. */
internal class MiniPagePlacement {
    private var above: Any? = null
    private var button: Any? = null
    private var pinned: Any? = null

    fun retain(document: Any?) {
        if (above !== document) above = null
        if (button !== document) button = null
        if (pinned !== document) pinned = null
    }

    fun enabled(document: Any): Boolean = above === document

    fun toggle(document: Any, current: Any?) {
        if (document !== current) return
        above = if (enabled(document)) null else document
    }

    fun requestButton(document: Any, current: Any?) {
        if (document !== current) return
        above = null
        button = document
    }

    fun takeButton(current: Any?, focused: Boolean): Boolean {
        val requested = button ?: return false
        if (current !== requested || focused) button = null
        return focused && current === requested
    }

    fun enter(current: Any?, supported: Boolean, visible: Boolean): Boolean {
        if (current == null || above !== current || pinned != null || !supported || !visible) return false
        pinned = current
        return true
    }

    fun showing(current: Any?): Boolean = current != null && pinned === current

    fun returned(current: Any?): Boolean {
        val same = showing(current)
        pinned = null
        return same
    }
}

internal fun miniPlacementDocument(
    token: Any,
    kind: TabSessionKind,
    line: Boolean,
    locked: Boolean,
    covered: Boolean,
    samePage: Boolean,
): Any? = token.takeIf { line && kind == TabSessionKind.PERSONAL && !locked && !covered && samePage }

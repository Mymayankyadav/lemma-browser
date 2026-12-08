// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import org.lemma.browser.shell.research.ResearchTabGroup
import org.lemma.browser.shell.research.ResearchTabGroups

/**
 * B29 integration boundary. Bind createGroup to TabGroups.create(name, colour,
 * badge); the returned group projects the already-guarded ai:public document.
 * It must never reopen a source in a personal or Private browser session.
 * B29 owns persistence, group menus and the underlying tab implementation.
 */
class ResearchTabGroupsAdapter(
    private val createGroup: (name: String, colour: String, badge: String) -> ResearchTabGroup,
) : ResearchTabGroups {
    override fun create(name: String, colour: String, badge: String): ResearchTabGroup =
        createGroup(name, colour, badge)
}

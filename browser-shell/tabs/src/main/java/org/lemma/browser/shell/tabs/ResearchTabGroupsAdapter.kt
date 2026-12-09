// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.TabGroup
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.research.ResearchTab
import org.lemma.browser.shell.research.ResearchTabGroup
import org.lemma.browser.shell.research.ResearchTabGroups
import java.io.IOException
import java.util.Locale

/** B29 backs both the Watch projections and the owner's post-run navigation. */
class ResearchTabGroupsAdapter(
    private val watchTabs: ResearchWatchTabs,
    private val personalTabs: ManualTabView,
    private val showCitedGroup: (TabGroup, List<String>) -> Boolean = personalTabs::openTabGroupAddresses,
) : ResearchTabGroups {
    override fun create(name: String, colour: String, badge: String): ResearchTabGroup =
        watchTabs.createGroup(name, TabGroupColour.valueOf(colour.uppercase(Locale.ROOT)), badge)

    override fun createCitedGroup(name: String, colour: String, badge: String): ResearchTabGroup {
        val groups = checkNotNull(personalTabs.tabGroups)
        val group = try {
            groups.create(name, TabGroupColour.valueOf(colour.uppercase(Locale.ROOT)), badge)
        } catch (error: IOException) {
            throw IllegalStateException("Could not save the research tab group", error)
        }
        return object : ResearchTabGroup {
            override fun open(url: String): ResearchTab = error("Cited groups only open owner-selected pages")
            override fun openSources(urls: List<String>): Boolean = showCitedGroup(group, urls)
            override fun close() = personalTabs.releaseEmptyTabGroup(group)
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.tabs

import org.lemma.browser.shell.TabGroup
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.TabGroups
import org.lemma.browser.shell.research.ResearchTabGroup
import org.lemma.browser.shell.research.ResearchTabGroups
import java.io.IOException
import java.util.Locale

/** Creates B29 groups for the canary host's guarded read projection and cited tabs. */
class ResearchTabGroupsAdapter(
    private val groups: TabGroups,
    private val releaseGroup: (TabGroup) -> Unit,
    private val bindGroup: (TabGroup) -> ResearchTabGroup,
) : ResearchTabGroups {
    override fun create(name: String, colour: String, badge: String): ResearchTabGroup {
        val group = try {
            groups.create(name, TabGroupColour.valueOf(colour.uppercase(Locale.ROOT)), badge)
        } catch (error: IOException) {
            throw IllegalStateException("Could not save the research tab group", error)
        }
        val surface = try {
            bindGroup(group)
        } catch (error: RuntimeException) {
            releaseGroup(group)
            throw error
        }
        return object : ResearchTabGroup by surface {
            override fun close() {
                try {
                    surface.close()
                } finally {
                    releaseGroup(group)
                }
            }
        }
    }
}

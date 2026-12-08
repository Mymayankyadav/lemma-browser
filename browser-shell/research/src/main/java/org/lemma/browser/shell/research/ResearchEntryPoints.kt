// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.lemma.browser.shell.R

/** The surface supplies its own tab context when displaying and invoking a hook. */
data class ResearchPageContext(val isPrivate: Boolean, val url: String? = null)

data class ResearchSetupSeed(val question: String = "", val sourceUrl: String? = null)

/** The browser and Companion host their own controls and call these registered handlers. */
interface ResearchHookRegistry {
    fun registerOmniboxCommand(command: String, submit: (String, ResearchPageContext) -> Boolean)

    fun registerPageMenuAction(
        label: Int,
        available: (ResearchPageContext) -> Boolean,
        select: (ResearchPageContext) -> Boolean,
    )

    fun registerCompanionAction(
        label: Int,
        available: (ResearchPageContext) -> Boolean,
        select: (ResearchPageContext, String?) -> Boolean,
    )
}

class ResearchEntryPoints(
    private val sites: ResearchSitePolicy = ResearchSitePolicy.DEFAULT,
    private val openSetup: (ResearchSetupSeed) -> Unit,
) {
    fun register(registry: ResearchHookRegistry) {
        registry.registerOmniboxCommand(OMNIBOX_COMMAND, ::onOmniboxSubmit)
        registry.registerPageMenuAction(R.string.research_this, ::canResearchPage, ::onResearchThis)
        registry.registerCompanionAction(R.string.research_go_deeper, ::canGoDeeper, ::onGoDeeper)
    }

    /** True when the omnibox submission was handled before normal address or query routing. */
    fun onOmniboxSubmit(raw: String, page: ResearchPageContext): Boolean {
        if (page.isPrivate) return false
        val input = raw.trim()
        if (!input.startsWith(OMNIBOX_COMMAND, ignoreCase = true)) return false
        val suffix = input.substring(OMNIBOX_COMMAND.length)
        if (suffix.isNotEmpty() && !suffix.first().isWhitespace()) return false
        openSetup(ResearchSetupSeed(question = suffix.trim()))
        return true
    }

    fun canResearchPage(page: ResearchPageContext): Boolean = allowedSource(page) != null

    fun onResearchThis(page: ResearchPageContext): Boolean {
        val source = allowedSource(page) ?: return false
        openSetup(ResearchSetupSeed(sourceUrl = source))
        return true
    }

    fun canGoDeeper(page: ResearchPageContext): Boolean =
        !page.isPrivate && (page.url == null || canResearchPage(page))

    fun onGoDeeper(page: ResearchPageContext, question: String?): Boolean {
        if (!canGoDeeper(page)) return false
        openSetup(ResearchSetupSeed(question = question.orEmpty().trim(), sourceUrl = allowedSource(page)))
        return true
    }

    private fun allowedSource(page: ResearchPageContext): String? =
        if (page.isPrivate) null else page.url?.let(sites::sourceUrl)?.takeIf(sites::canRead)

    companion object {
        const val OMNIBOX_COMMAND = "/research"

        /** The host build channel determines whether the research hooks are installed. */
        fun registerCanary(
            registry: ResearchHookRegistry,
            canaryBuild: Boolean,
            privateBrowsing: Boolean = false,
            sites: ResearchSitePolicy = ResearchSitePolicy.DEFAULT,
            openSetup: (ResearchSetupSeed) -> Unit,
        ): ResearchEntryPoints? {
            if (!canaryBuild || privateBrowsing) return null
            return ResearchEntryPoints(sites, openSetup).also { it.register(registry) }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.R

class ResearchEntryPointsTest {
    @Test fun registeredHooksPrefillTheQuestionAndSeedOnlyTheCurrentPublicPage() {
        val seeds = mutableListOf<ResearchSetupSeed>()
        val hooks = Hooks()
        ResearchEntryPoints.registerCanary(hooks, canaryBuild = true, sites = testResearchSites(), openSetup = { seeds.add(it) })
        val page = ResearchPageContext(isPrivate = false, url = "https://reference.fixture.invalid/guide#heading")

        assertEquals("/research", hooks.command)
        assertEquals(listOf(R.string.research_this, R.string.research_go_deeper), hooks.labels)
        assertFalse(hooks.submit("/researching something", page))
        assertTrue(hooks.submit("  /RESEARCH   solar tariffs  ", page))
        assertTrue(hooks.menuAvailable(page))
        assertTrue(hooks.selectMenu(page))
        assertTrue(hooks.companionAvailable(page))
        assertTrue(hooks.selectCompanion(page, "  Why does it change? "))

        assertEquals(listOf(
            ResearchSetupSeed(question = "solar tariffs"),
            ResearchSetupSeed(sourceUrl = "https://reference.fixture.invalid/guide"),
            ResearchSetupSeed("Why does it change?", "https://reference.fixture.invalid/guide"),
        ), seeds)
    }

    @Test fun releaseAndPrivateHostsRegisterNothingAndPrivateTabsCannotUseCanaryHooks() {
        val release = Hooks()
        val privateHost = Hooks()
        assertNull(ResearchEntryPoints.registerCanary(release, canaryBuild = false) { error("Unexpected setup") })
        assertNull(ResearchEntryPoints.registerCanary(privateHost, canaryBuild = true, privateBrowsing = true) { error("Unexpected setup") })
        assertNull(release.command)
        assertNull(privateHost.command)
        assertTrue(release.labels.isEmpty())
        assertTrue(privateHost.labels.isEmpty())

        val hooks = Hooks()
        ResearchEntryPoints.registerCanary(hooks, canaryBuild = true) { error("Unexpected setup") }
        val privateTab = ResearchPageContext(isPrivate = true, url = "https://reference.fixture.invalid/guide")
        assertFalse(hooks.submit("/research topic", privateTab))
        assertFalse(hooks.menuAvailable(privateTab))
        assertFalse(hooks.selectMenu(privateTab))
        assertFalse(hooks.companionAvailable(privateTab))
        assertFalse(hooks.selectCompanion(privateTab, "Private question"))

        val neverAsk = ResearchPageContext(isPrivate = false, url = "https://never-ask.fixture.invalid/guide")
        assertFalse(hooks.menuAvailable(neverAsk))
        assertFalse(hooks.selectMenu(neverAsk))
        assertFalse(hooks.companionAvailable(neverAsk))
        assertFalse(hooks.selectCompanion(neverAsk, "Protected page"))
    }

    private class Hooks : ResearchHookRegistry {
        var command: String? = null
        val labels = mutableListOf<Int>()
        lateinit var submit: (String, ResearchPageContext) -> Boolean
        lateinit var menuAvailable: (ResearchPageContext) -> Boolean
        lateinit var selectMenu: (ResearchPageContext) -> Boolean
        lateinit var companionAvailable: (ResearchPageContext) -> Boolean
        lateinit var selectCompanion: (ResearchPageContext, String?) -> Boolean

        override fun registerOmniboxCommand(command: String, submit: (String, ResearchPageContext) -> Boolean) {
            this.command = command
            this.submit = submit
        }

        override fun registerPageMenuAction(label: Int, available: (ResearchPageContext) -> Boolean, select: (ResearchPageContext) -> Boolean) {
            labels.add(label)
            menuAvailable = available
            selectMenu = select
        }

        override fun registerCompanionAction(label: Int, available: (ResearchPageContext) -> Boolean, select: (ResearchPageContext, String?) -> Boolean) {
            labels.add(label)
            companionAvailable = available
            selectCompanion = select
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.research.ResearchSetupDraft.AddSite
import org.lemma.browser.shell.research.ResearchSetupDraft.SiteList

class ResearchSetupDraftTest {
    private val sites = ResearchSitePolicy.DEFAULT

    @Test fun depthPresetsCarryThePageAndTimeBudgets() {
        val draft = ResearchSetupDraft(ResearchSetupSeed("A question"), sites)
        val budgets = ResearchDepth.entries.associateWith { requested ->
            val request = requireNotNull(draft.request(
                draft.question, emptyList(), requested, ResearchVisibility.BACKGROUND, ResearchStart.LIVE,
            ))
            assertEquals(ResearchVisibility.BACKGROUND, request.visibility)
            assertEquals(ResearchStart.LIVE, request.start)
            request.depth.pages to request.depth.minutes
        }
        assertEquals(mapOf(
            ResearchDepth.QUICK to (10 to 5),
            ResearchDepth.STANDARD to (30 to 15),
            ResearchDepth.DEEP to (80 to 45),
        ), budgets)
    }

    @Test fun neverAskSitesCannotBeReintroducedThroughEitherListOrASeed() {
        val neverAsk = "https://sub.never-ask.fixture.invalid:8443"
        val draft = ResearchSetupDraft(ResearchSetupSeed(sourceUrl = "$neverAsk/paper"), sites)
        assertNull(draft.sourceUrl)
        for (list in SiteList.entries) {
            assertEquals(AddSite.UNAVAILABLE, draft.add(list, "never-ask.fixture.invalid"))
            assertEquals(AddSite.UNAVAILABLE, draft.add(list, neverAsk))
            draft.remove(list, "https://never-ask.fixture.invalid")
            assertEquals(AddSite.UNAVAILABLE, draft.add(list, "HTTPS://NEVER-ASK.FIXTURE.INVALID.:443"))
            assertTrue(draft.entries(list).isEmpty())
        }
        assertEquals(AddSite.ADDED, draft.add(SiteList.PREFER, " Reference.Fixture.Invalid "))
        assertEquals(AddSite.DUPLICATE, draft.add(SiteList.PREFER, "https://reference.fixture.invalid:443/"))
        assertEquals(AddSite.CONFLICT, draft.add(SiteList.AVOID, "reference.fixture.invalid"))
        draft.remove(SiteList.PREFER, "https://reference.fixture.invalid")
        assertEquals(AddSite.ADDED, draft.add(SiteList.AVOID, "reference.fixture.invalid"))
        val request = requireNotNull(draft.request("A question", emptyList(), ResearchDepth.QUICK, ResearchVisibility.VISIBLE, ResearchStart.HAND_OFF))
        assertTrue(request.prefer.isEmpty())
        assertEquals(listOf("https://reference.fixture.invalid"), request.avoid)
        assertNull(request.seedUrl)
    }

    @Test fun suggestedSubQuestionsAreOptionalAndEditedValuesAreSubmitted() {
        val draft = ResearchSetupDraft(ResearchSetupSeed("  Which sources agree?  "), sites)
        assertEquals("Which sources agree?", draft.question)
        assertTrue(ResearchSetupDraft.claudeSuggestions(listOf("one", "two")).isEmpty())
        val suggestions = ResearchSetupDraft.claudeSuggestions((1..8).map { "  Topic $it " })
        assertEquals((1..6).map { "Topic $it" }, suggestions)
        val edited = listOf(suggestions.first(), "  A revised sub-question  ", " ")
        val request = requireNotNull(draft.request(draft.question, edited, ResearchDepth.STANDARD, ResearchVisibility.VISIBLE, ResearchStart.HAND_OFF))
        assertEquals(listOf("Topic 1", "A revised sub-question"), request.subQuestions)
        assertFalse(request.subQuestions.contains(suggestions.last()))
        assertNull(draft.request("  ", edited, ResearchDepth.STANDARD, ResearchVisibility.VISIBLE, ResearchStart.HAND_OFF))
    }
}

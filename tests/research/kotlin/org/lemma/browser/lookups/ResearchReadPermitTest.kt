// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.rules.*
import java.util.concurrent.CompletableFuture

class ResearchReadPermitTest {
    @Test fun revocationDuringBindingOrGuardStartupRefusesTheDeferredGet() {
        val fixture = Fixture()
        for (stage in listOf("binding", "guard startup")) {
            fixture.approved = true
            val permit = PublicResearchReadPermit(URL, fixture.access)
            assertTrue(permit.allows(URL))
            val ready = CompletableFuture<Unit>()
            val requests = mutableListOf<String>()
            ready.thenRun { if (permit.allows(URL)) requests += URL }
            fixture.approved = false
            ready.complete(Unit)
            assertTrue("GET escaped after revocation during $stage", requests.isEmpty())
            assertFalse(permit.allows(URL))
        }
    }

    @Test fun aPermitIsBoundToItsDocumentAndCannotBeRevivedAfterCancellation() {
        val fixture = Fixture()
        val permit = PublicResearchReadPermit(URL, fixture.access)
        assertFalse(permit.allows("$URL?different=true"))
        assertTrue(permit.allows(URL))
        permit.close()
        fixture.approved = true
        assertFalse(permit.allows(URL))
        assertTrue(PublicResearchReadPermit(URL, fixture.access).allows(URL))
    }

    private class Fixture {
        var approved = true
        private val defaults = RuleDefaults.bundled()
        private val recipe = SiteRecipe("reference", "ai:public", SITE, URL,
            extraction = RecipeExtraction(publicReadability = true))
        private val routes = PublicResearchReadRoutes(listOf(recipe)) { PublicResearchRecipeCall(recipe.id) }
        val access = PublicResearchAccess(RuleEngine(defaults), routes) { origin, action ->
            PublicResearchRuleInputs(RuleRequest("owner", "phone", "research", defaults.revision,
                origin, action, Preset.READ_ONLY), approvedInSetup = approved)
        }
    }

    private companion object {
        const val SITE = "https://reference.fixture.invalid"
        const val URL = "$SITE/article"
    }
}

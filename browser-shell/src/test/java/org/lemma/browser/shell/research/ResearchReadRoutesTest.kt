// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.lookups.*

class ResearchReadRoutesTest {
    @Test fun installedReadPathsAndBoundedArgumentsMustMatchTheExactWireUrl() {
        val recipe = SiteRecipe("search", "ai:public", SITE, "$SITE/search?q={q}",
            mapOf("q" to RecipeArgument(20, Regex("[a-z ]+"))), RecipeExtraction(publicReadability = true))
        var call = PublicResearchRecipeCall("search", mapOf("q" to "trees"))
        val routes = PublicResearchReadRoutes(listOf(recipe)) { call }
        assertTrue(routes.admits("$SITE/search?q=trees"))
        for (url in listOf("$SITE/activate?q=trees", "$SITE/search?q=trees&activate=true",
            "$SITE/search?q=trees&q=other", "$SITE/search?q=other")) assertFalse(url, routes.admits(url))
        call = PublicResearchRecipeCall("uninstalled", mapOf("q" to "trees"))
        assertFalse(routes.admits("$SITE/search?q=trees"))
        call = PublicResearchRecipeCall("search", mapOf("q" to "x".repeat(21)))
        assertFalse(routes.admits("$SITE/search?q=" + "x".repeat(21)))
        call = PublicResearchRecipeCall("search", mapOf("q" to "trees", "extra" to "value"))
        assertFalse(routes.admits("$SITE/search?q=trees"))

        val alias = SiteRecipe("alias", "ai:public", SITE, "$SITE/%61rticle",
            extraction = RecipeExtraction(publicReadability = true))
        assertFalse(PublicResearchReadRoutes(listOf(alias)) { PublicResearchRecipeCall("alias") }.admits("$SITE/article"))
    }

    @Test fun recipeCatalogRejectsLoggedInAndStructuredExtractionProfiles() {
        val otherProfile = SiteRecipe("other", "ai:account", SITE, "$SITE/article",
            extraction = RecipeExtraction(publicReadability = true))
        val structured = SiteRecipe("structured", "ai:public", SITE, "$SITE/article", extraction =
            RecipeExtraction(rowSelector = "article", fields = listOf(ExtractField("title", "h1", FieldKind.TEXT))))
        for (recipe in listOf(otherProfile, structured)) {
            assertTrue(runCatching { PublicResearchReadRoutes(listOf(recipe)) { PublicResearchRecipeCall(recipe.id) } }
                .exceptionOrNull() is IllegalArgumentException)
        }
    }

    private companion object { const val SITE = "https://reference.fixture.invalid" }
}

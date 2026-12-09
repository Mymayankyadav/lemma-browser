// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

/** Values for an installed B20 recipe, supplied by the trusted host's route resolver. */
data class PublicResearchRecipeCall(val recipeId: String, val arguments: Map<String, String> = emptyMap())

/** Research retains B20's declared read paths and bounded arguments; a GET alone is not admission. */
class PublicResearchReadRoutes(
    recipes: Collection<SiteRecipe>,
    private val resolve: (String) -> PublicResearchRecipeCall?,
) {
    private val installed = recipes.associateBy(SiteRecipe::id)

    init {
        require(installed.size == recipes.size)
        require(installed.values.all { it.profileId == "ai:public" && it.extraction.publicReadability })
        require(installed.values.groupBy(SiteRecipe::origin).values.all { definitions ->
            definitions.map(SiteRecipe::rate).distinct().size == 1
        }) { "Recipes for a site must use the same rate budget" }
    }

    fun admits(url: String): Boolean = route(url) != null

    internal fun route(url: String): PublicResearchReadRoute? = try {
        val canonical = PublicResearchPolicy.sourceUrl(url)
        val call = canonical?.let(resolve)
        val recipe = call?.let { installed[it.recipeId] }
        if (recipe == null || recipe.resolve(call.arguments.toMap()) != canonical) null
        else PublicResearchReadRoute(recipe, canonical)
    } catch (_: RuntimeException) {
        null
    }
}

internal data class PublicResearchReadRoute(val recipe: SiteRecipe, val url: String)

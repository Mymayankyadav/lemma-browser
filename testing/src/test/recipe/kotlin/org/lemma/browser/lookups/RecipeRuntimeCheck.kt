// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture

object RecipeRuntimeCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        followOnlyReturnedReads()
        maximumExtractionKeepsFollowTokens()
        argumentsAndProfiles()
        dedicatedProcessBoundary()
        sessionAndSiteRates()
        cancellationAndPublicFallback()
        println("Lookup recipe fixtures, argument and profile bounds, rate budgets and cancellation passed")
    }

    private fun recipe(profile: String = "ai:catalogue", limit: RecipeRate = RecipeRate(3, 4, 250)) =
        SiteRecipe(
            id = "catalogue.search", profileId = profile, origin = SITE, urlTemplate = "$SITE/search?q={q}",
            arguments = mapOf("q" to RecipeArgument(16, Regex("[a-z &%/=]+"))),
            extraction = RecipeExtraction(
                readySelector = "#loaded", waitMs = 1000, rowSelector = ".book",
                fields = listOf(ExtractField("name", ".name", FieldKind.TEXT), ExtractField("link", "a", FieldKind.LINK)),
            ),
            followPaths = setOf("/catalogue/book-5"),
            rate = limit,
        )

    private fun followOnlyReturnedReads() {
        val clock = TestClock()
        val requests = mutableListOf<String>()
        val reader = RecipeReader { profile, uri, plan ->
            check(profile == "ai:catalogue" && plan.readySelector == "#loaded" && plan.waitMs == 1000)
            requests += uri
            CompletableFuture.completedFuture(PageExtraction(listOf(
                mapOf("name" to "Read this", "link" to "$SITE/catalogue/book-5"),
                mapOf("name" to "Add to cart", "link" to "$SITE/cart/add?id=5"),
                mapOf("name" to "Delete in the catalogue", "link" to "$SITE/catalogue/delete"),
                mapOf("name" to "Delete", "link" to "$SITE/catalogue/book-5?delete=true"),
                mapOf("name" to "Untrusted", "link" to "https://other.test/catalogue/book-5"),
                mapOf("name" to "Encoded", "link" to "$SITE/catalogue/%2faccount"),
            ), null))
        }
        val rate = RateBudget(MemoryStore(), clock)
        val session = RecipeSession(recipe(), reader, rate)
        val first = session.open(mapOf("q" to "paper")).join()
        val token = first.links.single()
        check(first.rows.first()["link"] == token)
        check(first.rows.drop(1).all { it.keys == setOf("name") })
        rejects<IllegalArgumentException> { session.follow("$SITE/cart/add?id=5") }
        rejects<IllegalArgumentException> { session.follow("$SITE/catalogue/book-5") }
        val other = RecipeSession(recipe(), reader, rate)
        rejects<IllegalArgumentException> { other.follow(token) }
        clock.advance(250)
        val second = session.follow(token).join()
        check(second.links.single() != token)
        rejects<IllegalArgumentException> { session.follow(token) }
        check(requests == listOf("$SITE/search?q=paper", "$SITE/catalogue/book-5"))
    }

    private fun argumentsAndProfiles() {
        val definition = recipe()
        check(definition.resolve(mapOf("q" to "a &b=x")) == "$SITE/search?q=a%20%26b%3Dx")
        rejects<IllegalArgumentException> { definition.resolve(emptyMap()) }
        rejects<IllegalArgumentException> { definition.resolve(mapOf("q" to "x", "url" to "y")) }
        rejects<IllegalArgumentException> { definition.resolve(mapOf("q" to "a".repeat(17))) }
        rejects<IllegalArgumentException> { definition.resolve(mapOf("q" to "hello\n")) }
        rejects<IllegalArgumentException> { recipe(profile = "personal") }
        rejects<IllegalArgumentException> { recipe(profile = "ai:../personal") }
        rejects<IllegalArgumentException> {
            SiteRecipe("recipe", "ai:catalogue", SITE, "https://other.test/path", extraction = definition.extraction)
        }
        // The fixture's /catalogue/delete and /cart/add links cannot also become Open routes.
        for (template in listOf("$SITE/catalogue/{id}", "$SITE/cart/{id}?id=5", "$SITE/search?{id}=true")) {
            rejects<IllegalArgumentException> {
                SiteRecipe("catalogue.by-id", "ai:catalogue", SITE, template,
                    mapOf("id" to RecipeArgument(12, Regex(".+"))), definition.extraction)
            }
        }
        val staticQuery = SiteRecipe(
            "catalogue.static", "ai:catalogue", SITE, "$SITE/catalogue?q=reader's", extraction = definition.extraction,
        )
        check(staticQuery.resolve(emptyMap()) == "$SITE/catalogue?q=reader%27s")
        val quotedQuery = SiteRecipe(
            "catalogue.quoted", "ai:catalogue", SITE, "$SITE/catalogue?q=" + "'".repeat(1_400),
            extraction = definition.extraction,
        )
        val document = quotedQuery.resolve(emptyMap())
        check(document == "$SITE/catalogue?q=" + "%27".repeat(1_400))
        check(isRecipeDocumentUrl(document))
    }

    private fun maximumExtractionKeepsFollowTokens() {
        val fields = List(8) { ExtractField("link_$it", "a", FieldKind.LINK) }
        val paths = List(20) { index ->
            val prefix = "/catalogue/$index/"
            prefix + "r".repeat(2048 - SITE.length - prefix.length)
        }
        val recipe = SiteRecipe(
            "catalogue.full", "ai:catalogue", SITE, "$SITE/catalogue",
            extraction = RecipeExtraction(rowSelector = ".book", fields = fields, maxRows = 20),
            followPaths = paths.toSet(),
        )
        val requests = mutableListOf<String>()
        val rows = paths.map { path -> fields.associate { it.name to (SITE + path) } }
        val reader = RecipeReader { _, uri, _ ->
            requests += uri
            CompletableFuture.completedFuture(PageExtraction(rows, null))
        }
        val clock = TestClock()
        val session = RecipeSession(recipe, reader, RateBudget(MemoryStore(), clock))
        val page = session.open(emptyMap()).join()
        check(page.rows.size == 20 && page.links.size == 20)
        check(page.rows.all { row -> row.size == 8 && row.values.all { it in page.links } })
        clock.advance(recipe.rate.minIntervalMs)
        session.follow(page.rows.last().getValue("link_7")).join()
        check(requests == listOf("$SITE/catalogue", SITE + paths.last()))
    }

    private fun dedicatedProcessBoundary() {
        val app = "org.lemma.fixture"
        val recipe = "$app:lemma_recipe"
        check(isDedicatedRecipeProcess(app, app, recipe))
        check(isDedicatedRecipeProcess(app, ":foreground", recipe))
        check(!isDedicatedRecipeProcess(app, recipe, recipe))
        check(!isDedicatedRecipeProcess(app, ":lemma_recipe", recipe))
        check(!isDedicatedRecipeProcess(app, null, recipe))
        check(!isDedicatedRecipeProcess(app, app, null))
        check(!isDedicatedRecipeProcess(app, app, app))
        check(!isDedicatedRecipeProcess(app, app, "$app:lemma_private"))
        check(!isDedicatedRecipeProcess(app, app, "$app:lemma_lookup"))
    }

    private fun sessionAndSiteRates() {
        val clock = TestClock()
        val store = MemoryStore()
        var reads = 0
        val reader = RecipeReader { _, _, _ ->
            reads += 1
            CompletableFuture.completedFuture(PageExtraction(emptyList(), null))
        }
        val recipe = recipe(limit = RecipeRate(2, 3, 250))
        val first = RecipeSession(recipe, reader, RateBudget(store, clock))
        val second = RecipeSession(recipe, reader, RateBudget(store, clock))
        val args = mapOf("q" to "paper")
        first.open(args).join()
        rejects<IllegalStateException> { second.open(args) }
        clock.advance(250)
        first.open(args).join()
        clock.advance(250)
        rejects<IllegalStateException> { first.open(args) }
        second.open(args).join()
        clock.advance(250)
        rejects<IllegalStateException> { second.open(args) }
        check(reads == 3)
        clock.advance(86_400_000L)
        RecipeSession(recipe, reader, RateBudget(store, clock)).open(args).join()
        check(reads == 4)
    }

    private fun cancellationAndPublicFallback() {
        val recipe = SiteRecipe(
            "catalogue.public", "ai:catalogue", SITE, "$SITE/public", extraction = RecipeExtraction(publicReadability = true),
        )
        val clock = TestClock()
        val rate = RateBudget(MemoryStore(), clock)
        val blocked = CompletableFuture<PageExtraction>()
        val pending = RecipeSession(recipe, RecipeReader { _, _, _ -> blocked }, rate)
        val result = pending.open(emptyMap())
        rejects<IllegalStateException> { pending.open(emptyMap()) }
        pending.close()
        check(blocked.isCancelled && result.isCancelled)
        rejects<IllegalStateException> { pending.open(emptyMap()) }
        clock.advance(3_000L)
        val session = RecipeSession(recipe, RecipeReader { _, _, extraction ->
            check(extraction.publicReadability)
            CompletableFuture.completedFuture(PageExtraction(emptyList(), "a".repeat(5_000)))
        }, rate)
        val page = session.open(emptyMap()).join()
        check(page.publicText?.length == 4_000 && page.rows.isEmpty() && page.links.isEmpty())
    }

    private inline fun <reified T : Exception> rejects(call: () -> Any?) {
        val failure = runCatching(call).exceptionOrNull()
        check(failure is T) { "Expected ${T::class.java.simpleName}, received $failure" }
    }

    private class MemoryStore : RateStore {
        private val values = mutableMapOf<String, RateRecord>()
        override fun read(key: String): RateRecord? = values[key]
        override fun write(key: String, value: RateRecord) { values[key] = value }
    }

    private class TestClock : Clock() {
        private var now = Instant.parse("2026-12-05T12:00:00Z")
        fun advance(ms: Long) { now = now.plusMillis(ms) }
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }

    private const val SITE = "https://catalogue.test"
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.time.Clock
import java.util.UUID
import java.util.concurrent.CompletableFuture

data class LookupResult(
    val rows: List<Map<String, String>>,
    val publicText: String?,
    val links: Set<String>,
)

internal data class PageExtraction(val rows: List<Map<String, String>>, val publicText: String?)
internal fun interface RecipeReader {
    fun read(profile: String, document: String, extraction: RecipeExtraction): CompletableFuture<PageExtraction>
}

internal data class RateRecord(val day: Long, val count: Int, val last: Long)
internal interface RateStore {
    fun read(key: String): RateRecord?
    fun write(key: String, value: RateRecord)
    fun <T> transaction(block: () -> T): T = synchronized(this) { block() }
}

internal class RateBudget(private val store: RateStore, private val clock: Clock = Clock.systemUTC()) {
    /** Research queues a paced read without consuming its reservation until the deadline. */
    fun delay(recipe: SiteRecipe, used: Int): Long = synchronized(lock) { store.transaction {
        val limit = recipe.rate
        val now = clock.millis()
        val previous = store.read(recipe.origin)
        val count = if (previous?.day == Math.floorDiv(now, 86_400_000L)) previous.count else 0
        check(used < limit.perSession && count < limit.perDay) { "Lookup rate limit reached" }
        if (previous == null) 0L else (previous.last + limit.minIntervalMs - now).coerceAtLeast(0)
    } }

    fun take(recipe: SiteRecipe, used: Int) = synchronized(lock) { store.transaction {
        val limit = recipe.rate
        val now = clock.millis()
        val day = Math.floorDiv(now, 86_400_000L)
        val previous = store.read(recipe.origin)
        val count = if (previous?.day == day) previous.count else 0
        check(used < limit.perSession && count < limit.perDay &&
            (previous == null || now >= previous.last + limit.minIntervalMs)) { "Lookup rate limit reached" }
        store.write(recipe.origin, RateRecord(day, count + 1, now))
    } }

    companion object {
        private val lock = Any()
    }
}

/** A bounded, read-only recipe session. Follow tokens belong to its most recent result. */
class RecipeSession internal constructor(
    private val recipe: SiteRecipe,
    private val reader: RecipeReader,
    private val rate: RateBudget,
) : AutoCloseable {
    private var used = 0
    private var closed = false
    private var links = emptyMap<String, String>()
    private var pending: CompletableFuture<PageExtraction>? = null

    @Synchronized
    fun open(arguments: Map<String, String>): CompletableFuture<LookupResult> = start(recipe.resolve(arguments.toMap()))

    @Synchronized
    fun follow(token: String): CompletableFuture<LookupResult> {
        val document = requireNotNull(links[token]) { "Expected a link returned by the current recipe page" }
        return start(document)
    }

    private fun start(document: String): CompletableFuture<LookupResult> {
        check(!closed && pending == null) { "Lookup session is closed or busy" }
        rate.take(recipe, used)
        used += 1
        links = emptyMap()
        val result = CompletableFuture<LookupResult>()
        val request = reader.read(recipe.profileId, document, recipe.extraction)
        pending = request
        request.whenComplete { page, failure ->
            synchronized(this) {
                if (pending !== request) {
                    result.cancel(false)
                } else {
                    pending = null
                    if (failure != null || page == null) result.completeExceptionally(
                        failure ?: IllegalStateException("Missing lookup extraction"),
                    ) else result.complete(buildResult(page))
                }
            }
        }
        result.whenComplete { _, _ ->
            if (result.isCancelled) synchronized(this) {
                if (pending === request) {
                    pending = null
                    request.cancel(false)
                }
            }
        }
        return result
    }

    @Synchronized
    override fun close() {
        closed = true
        links = emptyMap()
        val request = pending
        pending = null
        request?.cancel(false)
    }

    private fun buildResult(page: PageExtraction): LookupResult {
        val plan = recipe.extraction
        if (plan.publicReadability) return LookupResult(emptyList(), page.publicText.orEmpty().take(4_000), emptySet())
        val tokens = linkedMapOf<String, String>()
        val rows = page.rows.take(plan.maxRows).mapNotNull { row ->
            val extracted = buildMap {
                for (field in plan.fields) {
                    val value = row[field.name] ?: continue
                    when (field.kind) {
                        FieldKind.TEXT -> put(field.name, value.take(field.maxLength))
                        FieldKind.LINK -> {
                            val url = recipe.follow(value) ?: continue
                            val token = tokens.getOrPut(url) { UUID.randomUUID().toString() }
                            put(field.name, token)
                        }
                    }
                }
            }
            extracted.takeUnless(Map<*, *>::isEmpty)
        }
        links = tokens.entries.associate { (url, token) -> token to url }
        return LookupResult(rows, null, links.keys.toSet())
    }
}

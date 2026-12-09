// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.rules.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CompletableFuture

class ResearchRecipeSessionTest {
    @Test fun researchRetainsB20PacingPerSessionAndDailyLimitsAcrossRuns() {
        val fixture = Fixture()
        val firstRun = fixture.run()
        val first = firstRun.read("$SITE/search?q=first")
        fixture.queue.advance(0)
        assertEquals(1, fixture.loads.size)
        assertTrue(first.cancel(false))
        assertTrue(fixture.loads.single().isCancelled)
        val second = firstRun.read("$SITE/search?q=second")
        fixture.queue.advance(249)
        assertEquals(1, fixture.loads.size)
        fixture.queue.advance(1)
        fixture.loads.last().complete("Second")
        assertEquals("Second", second.join())
        val third = firstRun.read("$SITE/search?q=third")
        fixture.queue.advance(0)
        assertTrue(third.isCompletedExceptionally)
        assertEquals(2, fixture.store.record?.count)

        val nextRun = fixture.run()
        val next = nextRun.read("$SITE/search?q=third")
        fixture.queue.advance(250)
        fixture.loads.last().complete("Third")
        assertEquals("Third", next.join())
        val daily = fixture.run().read("$SITE/search?q=fourth")
        fixture.queue.advance(0)
        assertTrue(daily.isCompletedExceptionally)
        assertEquals(3, fixture.loads.size)
        fixture.queue.advance(86_400_000L)
        val tomorrow = fixture.run().read("$SITE/search?q=fourth")
        fixture.queue.advance(0)
        fixture.loads.last().complete("Tomorrow")
        assertEquals("Tomorrow", tomorrow.join())
        assertEquals(1, fixture.store.record?.count)
    }

    @Test fun cancellationBeforeDispatchAndRevocationDuringPacingIssueNoGet() {
        val fixture = Fixture()
        val run = fixture.run()
        val cancelled = run.read("$SITE/search?q=first")
        cancelled.cancel(false)
        fixture.queue.advance(0)
        assertNull(fixture.store.record)
        assertTrue(fixture.loads.isEmpty())

        run.read("$SITE/search?q=first")
        fixture.queue.advance(0)
        fixture.loads.single().complete("First")
        val revoked = run.read("$SITE/search?q=second")
        fixture.queue.advance(0)
        fixture.approved = false
        fixture.queue.advance(250)
        assertTrue(revoked.isCompletedExceptionally)
        assertEquals(1, fixture.loads.size)
        assertEquals(1, fixture.store.record?.count)
    }

    private class Fixture {
        val queue = FakeQueue()
        val store = Store()
        val loads = mutableListOf<CompletableFuture<String>>()
        var approved = true
        private val defaults = RuleDefaults.bundled()
        private val recipe = SiteRecipe("search", "ai:public", SITE, "$SITE/search?q={q}",
            mapOf("q" to RecipeArgument(20, Regex("[a-z]+"))), RecipeExtraction(publicReadability = true),
            rate = RecipeRate(perSession = 2, perDay = 3, minIntervalMs = 250))
        private val routes = PublicResearchReadRoutes(listOf(recipe)) { url ->
            PublicResearchRecipeCall(recipe.id, mapOf("q" to url.substringAfter("?q=")))
        }
        private val access = PublicResearchAccess(RuleEngine(defaults), routes) { origin, action ->
            PublicResearchRuleInputs(RuleRequest("owner", "phone", "research", defaults.revision,
                origin, action, Preset.READ_ONLY), approvedInSetup = approved)
        }
        fun run() = PublicResearchRecipeSession(access, RateBudget(store, queue), queue) {
            CompletableFuture<String>().also(loads::add)
        }
    }

    private class Store : RateStore {
        var record: RateRecord? = null
        override fun read(key: String) = record
        override fun write(key: String, value: RateRecord) { record = value }
    }

    private class FakeQueue : Clock(), ResearchReadQueue {
        private data class Work(val at: Long, val action: () -> Unit)
        private var now = 1_000L
        private val pending = mutableListOf<Work>()
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = Instant.ofEpochMilli(now)
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val task = Work(now + delayMillis, action)
            pending += task
            return AutoCloseable { pending.remove(task) }
        }
        fun advance(delta: Long) {
            val target = now + delta
            while (true) {
                val task = pending.filter { it.at <= target }.minByOrNull { it.at } ?: break
                pending.remove(task)
                now = task.at
                task.action()
            }
            now = target
        }
    }

    private companion object { const val SITE = "https://reference.fixture.invalid" }
}

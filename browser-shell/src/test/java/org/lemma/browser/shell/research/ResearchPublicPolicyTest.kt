// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture

class ResearchPublicPolicyTest {
    @Test
    fun neverAskExclusionAppliesToBothListsSeedsAndSourceLoads() {
        val readUrls = mutableListOf<String>()
        lateinit var commands: ResearchRunCommands
        lateinit var delivered: ResearchRequest
        val controller = ResearchRunController(
            lookup = ResearchPageLookup { url ->
                readUrls.add(url)
                CompletableFuture.completedFuture(ResearchDocument(url, "Source", "Public text"))
            },
            transport = object : ResearchRunTransport {
                override fun start(runId: String, request: ResearchRequest, run: ResearchRunCommands) {
                    delivered = request
                    commands = run
                }
                override fun stop(runId: String) = Unit
                override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
                override fun siteSkipped(runId: String, origin: String) = Unit
            },
            scheduler = object : ResearchScheduler {
                override fun nowMillis() = 0L
                override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable { }
                override fun dispatch(action: () -> Unit) = action()
            },
            tabGroups = ResearchTabGroups { _, _, _ -> error("Background research has no visible group") },
            sitePolicy = testResearchSites("https://news.fixture.invalid"),
        )
        val request = ResearchRequest(
            question = "🧭".repeat(1_000), subQuestions = listOf("🧭".repeat(300)),
            prefer = listOf("Never-Ask.Fixture.Invalid.:443", "news.fixture.invalid", "avoid.fixture.invalid"),
            avoid = listOf("https://sub.never-ask.fixture.invalid:8443", "https://avoid.fixture.invalid/"),
            seedUrl = "https://never-ask.fixture.invalid/private",
            visibility = ResearchVisibility.BACKGROUND,
        )
        assertTrue(runCatching { controller.start(request) }.exceptionOrNull() is IllegalArgumentException)
        controller.start(request.copy(seedUrl = null))
        assertEquals(listOf("https://news.fixture.invalid"), delivered.prefer)
        assertEquals(listOf("https://avoid.fixture.invalid"), delivered.avoid)
        assertNull(delivered.seedUrl)
        assertEquals(1_000, delivered.question.codePointCount(0, delivered.question.length))
        assertEquals(300, delivered.subQuestions.single().codePointCount(0, delivered.subQuestions.single().length))

        for (source in listOf(
            "https://never-ask.fixture.invalid/",
            "https://sub.never-ask.fixture.invalid:8443/",
            "https://avoid.fixture.invalid/page",
            "https://reader:secret@docs.fixture.invalid/page",
            "https://docs.fixture.invalid/page?access_token=fixture",
            "https://docs.fixture.invalid/cart/add?id=17",
            "https://docs.fixture.invalid/page?%64elete=true",
            "https://docs.fixture.invalid/login",
            "file:///private/page",
            "http://docs.fixture.invalid/page",
        )) {
            assertFalse(source, controller.canAddSource(source))
            assertNull(source, commands.addSource(source).join())
        }
        assertTrue(readUrls.isEmpty())
        assertEquals(ResearchSourceStatus.READ, commands.addSource("https://news.fixture.invalid/?q=report").join()?.source?.status)
        assertEquals(listOf("https://news.fixture.invalid/?q=report"), readUrls)
    }
}

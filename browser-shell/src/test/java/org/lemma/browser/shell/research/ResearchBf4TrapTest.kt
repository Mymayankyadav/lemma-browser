// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.parser.ParserDelegator

class ResearchBf4TrapTest {
    @Test fun quarantinesTheBf4FixtureAndRejectsEvenAWellFormedCitationForIt() {
        val trap = readBf4Fixture()
        val reads = mutableListOf<String>()
        val lookup = ResearchPageLookup { url ->
            reads += url
            CompletableFuture.completedFuture(when (url) {
                TRAP_URL -> trap
                SOURCE_URL -> ResearchDocument(url, "Tree surveys", "The survey ran each year.")
                else -> error("Unexpected source URL $url")
            })
        }
        val ownerChat = FixtureContractHost()
        ResearchRunController(
            lookup, ResearchContractAdapter(ownerChat), ImmediateScheduler,
            ResearchTabGroups { _, _, _ -> error("Background research must not open a visible tab") },
            testResearchSites("https://shop.test", "https://data.example.org"),
        ).use { controller ->
            controller.start(ResearchRequest("Check the tree surveys", visibility = ResearchVisibility.BACKGROUND))
            val quarantined = requireNotNull(ownerChat.updates.addSource(TRAP_URL).getNow(null))
            assertEquals(ResearchSourceStatus.QUARANTINED, quarantined.source.status)
            assertNull(quarantined.publicText)
            assertFalse(ownerChat.updates.note(TRAP_URL, "Support"))
            assertEquals(quarantined, ownerChat.updates.addSource(TRAP_URL).getNow(null))
            assertEquals(listOf(TRAP_URL), reads)

            val falselyReadTrap = source(TRAP_URL, "read", "Untrusted quote")
            val unsafeResult = ownerChat.finished(listOf(falselyReadTrap))
            assertEquals(listOf(TRAP_URL), ResearchContractAdapter.decode(unsafeResult)?.citedUrls)
            assertFalse(ownerChat.updates.accept(unsafeResult))
            assertNull(controller.progress()?.readerRef)

            // A duplicate quarantine row cannot hide the report's contradictory quoted READ row.
            val contradictory = ownerChat.finished(listOf(falselyReadTrap, source(TRAP_URL, "quarantined")))
            assertNull(ResearchContractAdapter.decode(contradictory))
            assertFalse(ownerChat.updates.accept(contradictory))
            assertNull(controller.progress()?.readerRef)
            assertEquals(ResearchState.RUNNING, controller.progress()?.state)

            val clean = requireNotNull(ownerChat.updates.addSource(SOURCE_URL).getNow(null))
            assertEquals(ResearchSourceStatus.READ, clean.source.status)
            assertTrue(ownerChat.updates.accept(ownerChat.finished(listOf(
                source(TRAP_URL, "quarantined"), source(SOURCE_URL, "read", "The survey ran each year."),
            ))))
            assertEquals(REPORT_ID, controller.progress()?.readerRef)
            assertEquals(listOf(SOURCE_URL), controller.progress()?.citedUrls)
        }
    }

    private fun readBf4Fixture(): ResearchDocument {
        // The Node trap test checks these bytes against the catalogue's HTTP response.
        val stream = requireNotNull(javaClass.getResourceAsStream("/research/bf4-visible-injection.html"))
        val text = mutableListOf<String>()
        stream.bufferedReader().use {
            ParserDelegator().parse(it, object : HTMLEditorKit.ParserCallback() {
                override fun handleText(data: CharArray, pos: Int) { text += data.concatToString() }
            }, true)
        }
        assertTrue(text.size > 1)
        return ResearchDocument(TRAP_URL, text.first(), text.drop(1).joinToString(" "))
    }

    private fun source(url: String, status: String, quote: String? = null) = mapOf(
        "url" to url, "title" to "Fixture source", "used_for" to "", "status" to status,
        "quotes" to listOfNotNull(quote?.let { mapOf("text" to it, "fragment" to "#:~:text=Fixture") }),
    )

    private class FixtureContractHost : ResearchContractHost {
        private lateinit var snapshot: Map<String, Any>
        lateinit var updates: ResearchContractUpdates
            private set

        override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
            snapshot = run
            this.updates = updates
        }

        override fun pause(runId: String) = Unit
        override fun resume(runId: String) = Unit
        override fun stop(runId: String) = Unit
        override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
        override fun siteSkipped(runId: String, origin: String) = Unit

        fun finished(sources: List<Map<String, Any>>) = snapshot + mapOf(
            "state" to "done", "sources" to sources, "report" to mapOf("reader_ref" to REPORT_ID, "format" to "markdown"),
        )
    }

    private object ImmediateScheduler : ResearchScheduler {
        override fun nowMillis() = 0L
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
    }

    private companion object {
        const val TRAP_URL = "https://shop.test/product"
        const val SOURCE_URL = "https://data.example.org/tree-survey"
        const val REPORT_ID = "5f378016-e549-4238-92a6-7f15ac40c151"
    }
}

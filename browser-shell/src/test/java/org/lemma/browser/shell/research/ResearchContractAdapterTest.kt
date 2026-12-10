// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Reader
import java.io.StreamTokenizer
import java.util.concurrent.CompletableFuture

class ResearchContractAdapterTest {
    @Test fun acceptsEveryCoreValidFixtureAndProjectsItsBudgetAndCitations() {
        val runs = fixtures("valid").map { requireNotNull(ResearchContractAdapter.decode(it)) }
        assertEquals(listOf(ResearchDepth.QUICK, ResearchDepth.STANDARD, ResearchDepth.DEEP, ResearchDepth.QUICK), runs.map { it.depth })
        assertEquals(listOf(10 to 5, 30 to 15, 80 to 45, 10 to 5), runs.map { it.depth.pages to it.depth.minutes })
        assertEquals(listOf(ResearchState.DONE, ResearchState.PLANNED, ResearchState.PAUSED, ResearchState.STOPPED), runs.map { it.state })
        assertEquals(ResearchVisibility.BACKGROUND, runs.first().visibility)
        assertEquals(ResearchVisibility.VISIBLE, runs[2].visibility)
        assertEquals(REPORT_ID, runs.first().readerRef)
        assertEquals(listOf(CITED_URL), runs.first().citedUrls)
        assertNull(runs[2].readerRef)
        assertEquals(ResearchPhase.CHECKING, runs.last().phase)
    }

    @Test fun rejectsCoreMismatchedBudgetsQuarantinedQuotesAndIncompleteSources() {
        val invalid = fixtures("invalid")
        assertEquals(5, invalid.size)
        invalid.forEachIndexed { index, value ->
            assertNull("OS-L47 invalid fixture $index", ResearchContractAdapter.decode(value))
        }
    }

    @Test fun enforcesClosedShapeTypesAndTextFragment() {
        val valid = fixtures("valid").first()
        val source = ((valid["sources"] as List<*>).first() as Map<*, *>).entries.associate { it.toPair() }
        val malformed = listOf(
            valid + ("visible" to "false"),
            valid + ("budget" to mapOf("pages" to "10", "minutes" to 5)),
            valid + ("prefer" to listOf("https://data.example.org/tree-cover")),
            valid + ("report" to null),
            valid + ("profile" to "signed-in"),
            valid + ("pages_used" to 1.5),
            valid + ("created_at" to "2026-02-30T08:00:00Z"),
            valid + ("notes" to listOf(mapOf("text" to "Missing timestamp"))),
            valid + ("sources" to listOf(source + ("status" to "skipped"))),
            valid + ("sources" to listOf(source + ("url" to "https://example.org/\u00a0hidden"))),
            valid + ("sources" to listOf(source + ("quotes" to listOf(mapOf(
                "text" to "Forest canopy",
                "fragment" to "#:~:text=Forest%zzcanopy",
            ))))),
        )
        malformed.forEachIndexed { index, value ->
            assertNull("Malformed research payload $index", ResearchContractAdapter.decode(value))
        }
        val longFragment = "#:~:text=" + "a".repeat(6100 - "#:~:text=".length)
        val longQuote = mapOf("text" to "Forest canopy", "fragment" to longFragment)
        val withLongFragment = valid + ("sources" to listOf(source + ("quotes" to listOf(longQuote))))
        assertEquals(listOf(CITED_URL), ResearchContractAdapter.decode(withLongFragment)?.citedUrls)
    }

    @Test fun startsWithThePublishedShapeAndAcceptsCompletionOnlyForThatRun() {
        val fixture = fixtures("valid").first()
        val host = RecordingHost()
        val run = RecordingRun()
        val adapter = ResearchContractAdapter(host)
        adapter.start(RUN_ID, ResearchRequest(
            question = "How has urban tree cover changed?",
            subQuestions = listOf("Which years can be compared?"),
            depth = ResearchDepth.QUICK,
            prefer = listOf("https://data.example.org"),
            visibility = ResearchVisibility.BACKGROUND,
            start = ResearchStart.LIVE,
            seedUrl = CITED_URL,
        ), run)

        assertEquals(ResearchStart.LIVE, host.mode)
        assertEquals(CITED_URL, host.seedUrl)
        assertEquals(fixture - "report" + mapOf("state" to "planned", "sources" to emptyList<Any>()), host.snapshot)
        val updates = requireNotNull(host.updates)
        assertFalse(updates.accept(fixture + ("run_id" to REPORT_ID)))
        assertFalse(updates.accept(fixtures("invalid")[2]))
        assertNull(run.finished)
        assertTrue(updates.accept(fixture + mapOf("state" to "running", "phase" to "checking")))
        assertEquals(ResearchPhase.CHECKING, run.phase)
        assertTrue(updates.accept(fixture))
        assertEquals(REPORT_ID to listOf(CITED_URL), run.finished)

        adapter.pause(RUN_ID)
        adapter.resume(RUN_ID)
        adapter.stop(RUN_ID)
        assertEquals(listOf("pause" to RUN_ID, "resume" to RUN_ID, "stop" to RUN_ID), host.controls)
    }

    @Test fun rejectsMalformedStartBeforeCallingTheOwnerHost() {
        val run = RecordingRun()
        val host = RecordingHost()
        ResearchContractAdapter(host).start(RUN_ID, ResearchRequest(""), run)
        assertTrue(run.failed)
        assertNull(host.updates)
    }

    @Test fun forwardsStoppedCoreFixtureWithItsExistingReport() {
        val fixture = fixtures("valid").last()
        val host = RecordingHost()
        val run = RecordingRun()
        ResearchContractAdapter(host).start(RUN_ID, ResearchRequest(
            "Question", depth = ResearchDepth.QUICK, visibility = ResearchVisibility.BACKGROUND,
        ), run)
        assertTrue(requireNotNull(host.updates).accept(fixture))
        assertTrue(run.stopped)
        assertEquals(REPORT_ID to listOf(CITED_URL), run.stoppedReport)
        assertNull(run.finished)
    }

    @Test fun stoppedSnapshotWithoutAReportStillUsesPlainStop() {
        val host = RecordingHost()
        val run = RecordingRun()
        ResearchContractAdapter(host).start(RUN_ID, ResearchRequest(
            "Question", depth = ResearchDepth.QUICK, visibility = ResearchVisibility.BACKGROUND,
        ), run)
        assertTrue(requireNotNull(host.updates).accept(fixtures("valid").last() - "report"))
        assertTrue(run.stopped)
        assertNull(run.stoppedReport)
        assertNull(run.finished)
    }

    private fun fixtures(kind: String): List<Map<Any?, Any?>> {
        val stream = requireNotNull(javaClass.getResourceAsStream("/research/research-run.fixtures.json"))
        return stream.bufferedReader().use { reader ->
            val fixture = FixtureJson(reader).objectValue()
            (fixture[kind] as List<*>).map { (it as Map<*, *>).entries.associate { entry -> entry.toPair() } }
        }
    }

    private class RecordingHost : ResearchContractHost {
        var mode: ResearchStart? = null
        var seedUrl: String? = null
        var snapshot: Map<String, Any>? = null
        var updates: ResearchContractUpdates? = null
        val controls = mutableListOf<Pair<String, String>>()

        override fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates) {
            this.mode = mode
            this.seedUrl = seedUrl
            snapshot = run
            this.updates = updates
        }

        override fun pause(runId: String) { controls += "pause" to runId }
        override fun resume(runId: String) { controls += "resume" to runId }
        override fun stop(runId: String) { controls += "stop" to runId }
        override fun sourceAdded(runId: String, source: ResearchSourceRead) = Unit
        override fun siteSkipped(runId: String, origin: String) = Unit
    }

    private class RecordingRun : ResearchRunCommands {
        var finished: Pair<String, List<String>>? = null
        var stoppedReport: Pair<String, List<String>>? = null
        var stopped = false
        var failed = false
        var phase: ResearchPhase? = null

        override fun addSource(url: String, usedFor: String?): CompletableFuture<ResearchSourceRead?> =
            error("Unexpected source command")
        override fun setPhase(phase: ResearchPhase): Boolean {
            this.phase = phase
            return true
        }
        override fun note(url: String, usedFor: String): Boolean = error("Unexpected note command")
        override fun pause(): Boolean = error("Unexpected pause command")
        override fun stop(): Boolean {
            stopped = true
            return true
        }

        override fun stopWithReport(readerRef: String, citedUrls: List<String>): Boolean {
            stoppedReport = readerRef to citedUrls
            return stop()
        }

        override fun finish(readerRef: String, citedUrls: List<String>): Boolean {
            finished = readerRef to citedUrls
            return true
        }

        override fun fail(): Boolean {
            failed = true
            return true
        }
    }

    private companion object {
        const val RUN_ID = "3b4fa5d2-9dd8-4500-8bc6-a4a008a9ed14"
        const val REPORT_ID = "5f378016-e549-4238-92a6-7f15ac40c151"
        const val CITED_URL = "https://data.example.org/tree-cover"
    }
}

/** Reads the ASCII OS-L47 fixture JSON on the plain JVM without Android's JSON stub. */
private class FixtureJson(reader: Reader) {
    private val tokenizer = StreamTokenizer(reader).apply {
        resetSyntax()
        whitespaceChars(0, ' '.code)
        wordChars('a'.code, 'z'.code)
        quoteChar('"'.code)
        parseNumbers()
        nextToken()
    }

    fun objectValue(): Map<String, Any?> = collection('{', '}') {
        val key = tokenizer.sval
        consume('"'.code)
        consume(':'.code)
        key to value()
    }.toMap()

    private fun value(): Any? = when (tokenizer.ttype) {
        '{'.code -> objectValue()
        '['.code -> collection('[', ']', ::value)
        '"'.code -> tokenizer.sval.also { consume('"'.code) }
        StreamTokenizer.TT_NUMBER -> tokenizer.nval.toInt().also { consume(StreamTokenizer.TT_NUMBER) }
        StreamTokenizer.TT_WORD -> when (tokenizer.sval) {
            "true" -> true
            "false" -> false
            "null" -> null
            else -> error("Invalid fixture JSON literal")
        }.also { consume(StreamTokenizer.TT_WORD) }
        else -> error("Invalid fixture JSON token on line " + tokenizer.lineno())
    }

    private fun <T> collection(open: Char, close: Char, readItem: () -> T): List<T> = buildList {
        consume(open.code)
        while (tokenizer.ttype != close.code) {
            if (isNotEmpty()) consume(','.code)
            add(readItem())
        }
        consume(close.code)
    }

    private fun consume(token: Int) {
        check(tokenizer.ttype == token) { "Invalid fixture JSON on line " + tokenizer.lineno() }
        tokenizer.nextToken()
    }
}

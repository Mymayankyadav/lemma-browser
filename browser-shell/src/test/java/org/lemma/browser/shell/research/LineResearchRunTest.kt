// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LineResearchRunTest {
    private class App(override val appName: String? = "Connected") : LineResearchHost {
        var visible = true
        var changes = 0
        val actions = mutableListOf<String>()
        lateinit var draft: Map<String, Any>
        lateinit var updates: LineResearchUpdates
        override var reportWaitMillis: Long? = RESEARCH_REPORT_WAIT_MILLIS
        var joined = true
        var receipt: ((Boolean) -> Unit)? = null
        override fun current() = visible
        override fun joined() = joined
        override fun report(runId: String, receipt: (Boolean) -> Unit) {
            assertEquals(draft["run_id"], runId)
            actions += "report"
            this.receipt = receipt
        }
        override fun start(draft: Map<String, Any>, updates: LineResearchUpdates) {
            actions += "start"
            this.draft = draft
            this.updates = updates
        }
        override fun pause(runId: String) { actions += "pause" }
        override fun resume(runId: String) { actions += "resume" }
        override fun stop(runId: String) { actions += "stop" }
        override fun add(runId: String, address: String): Boolean { actions += "add $address"; return true }
        override fun skip(runId: String, origin: String) { actions += "skip $origin" }
        override fun open(address: String) { actions += "open $address" }
        override fun close() { visible = false }

        fun run(visibility: ResearchVisibility = ResearchVisibility.VISIBLE, seed: String? = null) = LineResearchRun(
            this, ResearchRequest("Which dates?", start = ResearchStart.LIVE, visibility = visibility, seedUrl = seed),
        ) { changes++ }
        fun received(state: String) = updates.accept(draft + ("state" to state))
    }

    private fun page(number: Int, time: Long, status: ResearchSourceStatus = ResearchSourceStatus.READ) =
        LineResearchPage(UUID(0, number.toLong()), Instant.ofEpochSecond(time), "Page $number",
            "https://paper.example/$number", status, ResearchFinding("January $number", ResearchConfidence.AGREE))

    @Test fun oneLinePerSourceInStableReadingOrder() {
        val app = App()
        val run = app.run()
        assertTrue(run.start())
        val pages = listOf(page(3, 10), page(2, 20), page(1, 10))
        assertFalse(app.updates.sources("foreign", pages))
        assertFalse(app.updates.sources(run.id, pages + pages.first()))
        assertFalse(app.updates.sources(run.id, listOf(page(9, 1).copy(address = "file:///private"))))
        assertFalse(app.updates.sources(run.id, listOf(page(9, 1).copy(title = ""))))
        assertTrue(app.updates.sources(run.id, pages))
        assertTrue(app.received("running"))
        assertEquals(listOf("January 1", "January 3", "January 2"), run.shown.map { it.finding?.line })
        assertTrue(app.updates.sources(run.id, pages.reversed()))
        assertTrue(app.received("running"))
        assertEquals(1, app.changes)
        val amended = pages.first().copy(finding = ResearchFinding("January 4", ResearchConfidence.DIFFERS))
        assertTrue(app.updates.sources(run.id, pages.drop(1) + amended))
        assertTrue(app.received("running"))
        assertEquals(listOf("January 1", "January 4", "January 2"), run.shown.map { it.finding?.line })
        assertEquals(listOf("start"), app.actions)
    }

    @Test fun oneStartNoSeedNoImplicitReaderAndOnlyConfirmedControls() {
        assertFalse(App(null).run().start())
        assertFalse(App().run(seed = "https://site.example/").start())
        val app = App()
        val run = app.run()
        assertTrue(run.start())
        assertFalse(run.start())
        assertEquals(emptyList<Any>(), app.draft["sources"])
        assertFalse(app.updates.accept(app.draft + ("question" to "Other")))
        assertFalse(app.updates.accept(app.draft + ("run_id" to UUID.randomUUID().toString())))
        assertFalse(app.received("done"))
        assertTrue(app.received("running"))
        run.pause()
        run.resume()
        assertEquals(ResearchState.RUNNING, run.state)
        assertTrue(app.received("paused"))
        run.resume()
        assertTrue(app.received("running"))
        run.stop()
        assertTrue(app.received("stopped"))
        assertFalse(app.received("running"))
        run.resume()
        assertEquals(listOf("start", "pause", "resume", "stop"), app.actions)
    }

    @Test fun noPageOnHiddenSettingOrRetiredDocument() {
        val app = App()
        val run = app.run(ResearchVisibility.BACKGROUND)
        assertTrue(run.start())
        val row = page(2, 1)
        assertTrue(app.updates.sources(run.id, listOf(row)))
        assertTrue(app.received("running"))
        assertEquals(emptyList<LineResearchPage>(), run.shown)
        run.open(row)
        run.skip(row)
        app.close()
        assertFalse(app.received("paused"))
        assertFalse(app.updates.sources(run.id, listOf(row)))
        run.pause()
        run.retire()
        app.visible = true
        assertFalse(app.received("running"))
        assertTrue(run.pages.isEmpty())
        assertEquals(listOf("start"), app.actions)
    }

    @Test fun aSourceCanOnlyBeOpenedByItsOwnTap() {
        val app = App()
        val run = app.run()
        assertTrue(run.start())
        val read = page(1, 1)
        val blocked = page(2, 1, ResearchSourceStatus.QUARANTINED)
        val skipped = page(3, 1, ResearchSourceStatus.SKIPPED)
        assertTrue(app.updates.sources(run.id, listOf(read, blocked, skipped)))
        assertTrue(app.received("running"))
        run.open(skipped)
        run.open(blocked)
        run.skip(blocked)
        run.open(read.copy(address = "https://other.example/"))
        assertFalse(run.add("https://user@paper.example/private"))
        assertEquals(listOf("start"), app.actions)
        run.open(read)
        run.skip(read)
        assertTrue(run.add("https://paper.example/next"))
        assertEquals(listOf("start", "open https://paper.example/1", "skip https://paper.example",
            "add https://paper.example/next"), app.actions)
    }

    @Test fun onlyAnExplicitTapCanAskAndOnlyServerProgressMeansWriting() {
        val app = App()
        val run = app.run()
        assertTrue(run.start())
        var wait: (() -> Unit)? = null
        fun tap() = run.requestReport { millis, elapsed ->
            assertEquals(RESEARCH_REPORT_WAIT_MILLIS, millis)
            wait = elapsed
        }
        tap()
        assertNull(wait)
        val reading = app.draft + mapOf("state" to "running", "phase" to "reading")
        assertTrue(app.updates.accept(reading))
        app.reportWaitMillis = null
        tap()
        app.reportWaitMillis = 0L
        tap()
        app.reportWaitMillis = RESEARCH_REPORT_WAIT_MILLIS
        app.joined = false
        tap()
        assertEquals(listOf("start"), app.actions)
        app.joined = true
        assertEquals(LineResearchRun.Report.NONE, run.report)
        tap()
        tap()
        assertEquals(listOf("start", "report"), app.actions)
        assertEquals(LineResearchRun.Report.ASKED, run.report)
        val firstWait = checkNotNull(wait)
        checkNotNull(app.receipt)(true)
        assertEquals(ResearchPhase.READING, run.phase)
        firstWait()
        assertEquals(LineResearchRun.Report.LATE, run.report)
        assertEquals(listOf("start", "report"), app.actions)
        tap()
        firstWait()
        assertEquals(LineResearchRun.Report.ASKED, run.report)
        assertEquals(listOf("start", "report", "report"), app.actions)
        assertTrue(app.updates.accept(reading + ("phase" to "writing")))
        checkNotNull(wait)()
        assertEquals(LineResearchRun.Report.NONE, run.report)
        assertEquals(ResearchPhase.WRITING, run.phase)
        tap()
        assertEquals(3, app.actions.size)
    }

    @Test fun waitStartsAtTapEvenForADelayedReceiptAndLateWritingClearsTheNotice() {
        class Clock {
            var now = 91L
            var deadline = Long.MAX_VALUE
            var action: (() -> Unit)? = null
            fun after(millis: Long, run: () -> Unit) { deadline = now + millis; action = run }
            fun advance(millis: Long) {
                now += millis
                if (now >= deadline) {
                    val fire = action
                    action = null
                    fire?.invoke()
                }
            }
        }
        for (accepted in listOf(true, false)) {
            val clock = Clock()
            val app = App()
            val run = app.run()
            assertTrue(run.start())
            val reading = app.draft + mapOf("state" to "running", "phase" to "reading")
            assertTrue(app.updates.accept(reading))
            run.requestReport(clock::after)
            assertEquals(LineResearchRun.Report.ASKED, run.report)
            clock.advance(29_999L)
            checkNotNull(app.receipt)(accepted)
            assertTrue(run.awaitingReport)
            assertEquals(ResearchPhase.READING, run.phase)
            clock.advance(1L)
            assertEquals(LineResearchRun.Report.LATE, run.report)
            clock.advance(1_000L)
            assertEquals(listOf("start", "report"), app.actions)
            assertTrue(app.updates.accept(reading + ("phase" to "writing")))
            assertEquals(LineResearchRun.Report.NONE, run.report)
            assertFalse(run.awaitingReport)
            assertEquals(ResearchPhase.WRITING, run.phase)
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReadingRunTest {
    private val pages = (1..4).map { ReadingTarget("p$it", "https://p$it.invalid/", "P$it", true) }
    private val date = "Deadline 15 Jan 2027"
    private var visible = true
    private var same = true
    private var time = 0L
    private var open = 0
    private val requests = mutableListOf<String>()
    private val replies = mutableListOf<(String?, Boolean) -> Unit>()
    private var result: List<PageFinding>? = null
    private var stopped = false
    private var timeout = false
    private fun run(ask: ReadQuestion = ReadQuestion(), group: List<ReadingTarget> = pages,
                    before: Map<String, LastFact> = emptyMap()) =
        ReadingRun(group, ask, before, LocalDate.of(2026, 12, 24), { time }, { same }, { visible }, { page, reply ->
            check(open++ == 0)
            requests += page.handle
            replies += reply
            AutoCloseable { check(--open == 0) }
        }, {}) { rows, waited -> result = rows; timeout = waited; stopped = rows == null }

    @Test fun initialGeckoBlankDoesNotStartOrFinishTheSelectedPage() {
        val target = pages.first().address
        val progress = ReadingProgress(target) { it == target }
        assertTrue(progress.start("about:blank"))
        assertTrue(progress.stop(true))
        assertFalse(progress.started)
        assertFalse(progress.loaded)
        assertEquals(target, progress.address)
        assertTrue(progress.start(target))
        assertTrue(progress.started)
        assertFalse(progress.loaded)
        assertTrue(progress.stop(true))
        assertTrue(progress.loaded)
        assertFalse(progress.start(target))
    }

    @Test fun onlyTheFirstBlankIsIgnoredAndRealLoadsStillNeedPermissionAndSuccess() {
        val target = pages.first().address
        fun fresh() = ReadingProgress(target) { same && it == target }
        val duplicate = fresh()
        assertTrue(duplicate.start("about:blank"))
        assertTrue(duplicate.stop(true))
        assertFalse(duplicate.start("about:blank"))
        assertFalse(fresh().start("about:blank#other"))
        assertFalse(fresh().start(pages.last().address))
        val direct = fresh()
        assertTrue(direct.start(target))
        assertFalse(direct.start("about:blank"))
        val failed = fresh()
        assertTrue(failed.start(target))
        assertFalse(failed.stop(false))
        assertFalse(failed.loaded)
        val stale = fresh()
        assertTrue(stale.start(target))
        same = false
        assertFalse(stale.stop(true))
        assertFalse(stale.loaded)
        assertFalse(fresh().start("about:blank"))
    }

    @Test fun nothingIsReadBeforeStart() {
        val reader = run()
        repeat(3) { reader.tick() }
        assertTrue(requests.isEmpty())
        visible = false
        assertFalse(reader.start())
        visible = true
        assertTrue(reader.start())
        assertFalse(reader.start())
        assertEquals(listOf("p1"), requests)
    }

    @Test fun itWaitsWhenHeLeaves() {
        val reader = run()
        reader.start()
        visible = false
        reader.tick()
        assertEquals(0, open)
        replies.first()(date, false)
        time = 599_999
        reader.tick()
        assertEquals(1, requests.size)
        visible = true
        reader.tick()
        assertEquals(listOf("p1", "p1"), requests)
        replies.first()(date, false)
        assertTrue(reader.found.isEmpty())
        replies.last()(date, false)
        reader.tick()
        visible = false
        reader.tick()
        time += ReadingRun.AWAY_MS
        reader.tick()
        assertTrue(timeout)
        assertEquals(listOf("found", "skipped", "skipped", "skipped"), result!!.map { it.state })
        assertEquals(0, open)
    }

    @Test fun stopEndsAtOnce() {
        val reader = run()
        reader.start()
        reader.stop()
        replies.single()(date, false)
        reader.tick()
        assertTrue(stopped)
        assertEquals(0, open)
        assertEquals(1, requests.size)
    }

    @Test fun aSixthPageIsRefused() {
        assertFalse(run(group = pages + pages.take(2).map { it.copy(handle = "other" + it.handle) }).start())
        assertFalse(run(group = pages + pages.first()).start())
        assertTrue(requests.isEmpty())
    }

    @Test fun aPrivatePageIsRefused() {
        assertFalse(run(group = pages + pages.first().copy(handle = "secret", personal = false)).start())
        assertTrue(requests.isEmpty())
    }

    @Test fun staleOrderOrLoginStopsBeforeASecondRequest() {
        val reader = run()
        reader.start()
        same = false
        replies.single()(date, false)
        reader.tick()
        assertTrue(stopped)
        assertEquals(1, requests.size)
    }

    @Test fun secondReadingShowsOnlyChangesAndTimesOutAnUnopenedPage() {
        val before = pages.associate { it.address to LastFact("2027-01-15", null) }
        val reader = run(before = before)
        reader.start()
        replies.last()(date, false)
        reader.tick()
        replies.last()("Apply by 20 January", false)
        reader.tick()
        replies.last()(null, true)
        reader.tick()
        time = ReadingRun.PAGE_MS
        reader.tick()
        assertEquals(listOf("unchanged", "changed", "sign_in", "unopened"), result!!.map { it.state })
        assertEquals(listOf(null, "2027-01-20", null, null), result!!.map { it.output(true) })
        assertEquals(0, open)
    }

    @Test fun routineStopsOnMissingOrFirstChange() {
        val reader = run(ReadQuestion(ifMissing = "stop"))
        reader.start()
        replies.last()("No date supplied.", false)
        assertEquals(listOf("missing", "skipped", "skipped", "skipped"), result!!.map { it.state })
        val again = run(ReadQuestion(until = "changed"), before = mapOf(pages.first().address to LastFact("2027-02-10", null)))
        again.start()
        replies.last()(date, false)
        again.tick()
        assertEquals(listOf("changed", "skipped", "skipped", "skipped"), result!!.map { it.state })
        assertEquals(2, requests.size)
    }
}

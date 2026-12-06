// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.tests

import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.junit.Assert.*
import org.junit.Test
import org.lemma.browser.agent.*
import org.lemma.browser.core.DriveRuntimeFixture

class TabReadTest {
    private val uri = URI("https://example.test")
    private val browser = object : DriveBrowser {
        override fun isAvailable() = true
        override fun tabs() = List(2) { DriveTab("t$it", "Unverified cached title", it > 0, it == 0) }
        override fun prepare(step: DriveStep): CompletionStage<PreparedBrowserStep?> =
            CompletableFuture.completedFuture(object : PreparedBrowserStep {
                override val context = StepContext(step, "t0", uri)
            })
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletionStage<Boolean> =
            error("Unexpected step input")
        override fun cancelInput() = Unit
    }
    private val scheduler = object : DriveScheduler {
        override fun nowMillis() = 0L
        override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable {}
        override fun dispatch(action: () -> Unit) = action()
    }

    @Test fun tabLabelsRequireAnAuthorizedActiveReadAtPublication() {
        var permission: StepPermission = StepPermission.Allow
        val runner = StepRunner(browser, { permission }, { error("Unexpected step input") }, {}, scheduler)
        assertTrue(runner.giveBack())
        assertTrue(runner.tabs().all { it.title.isEmpty() })
        var reads = 0
        var bound = true
        fun tabs(read: () -> CompletableFuture<String>) =
            DriveRuntimeFixture.readTabs(runner, "t0", uri, { bound }) {
                reads++
                read()
            }
        val public = tabs { CompletableFuture.completedFuture("Owned page") }.get()
        assertEquals(listOf("t0", "t1"), public.map(DriveTab::id))
        assertEquals(listOf("Owned page", ""), public.map(DriveTab::title))

        runner.pause(PauseReason.TAKE_OVER)
        assertTrue(tabs { error("paused read started") }.isCompletedExceptionally)
        assertTrue(runner.giveBack())
        permission = StepPermission.YourTurn("Owner action", "Finish the fixture")
        runner.run(listOf(DriveStep.Reload)).get()
        assertEquals(DriveMode.YOUR_TURN, runner.state.mode)
        assertTrue(tabs { error("handoff read started") }.isCompletedExceptionally)
        assertTrue(runner.giveBack())
        permission = StepPermission.Block
        assertTrue(tabs { error("blocked read started") }.isCompletedExceptionally)
        assertEquals(1, reads)

        permission = StepPermission.Allow
        val denied = CompletableFuture<String>()
        val blocked = tabs { denied }
        denied.completeExceptionally(IllegalStateException("Guard denied the page read"))
        assertTrue(blocked.isCompletedExceptionally)
        for (change in listOf({ bound = false }, { permission = StepPermission.Block },
                { runner.pause(PauseReason.TAKE_OVER) })) {
            bound = true
            permission = StepPermission.Allow
            val pending = CompletableFuture<String>()
            val labels = tabs { pending }
            change()
            pending.complete("Changed private title")
            assertTrue(labels.isCompletedExceptionally)
        }
        runner.stop()
        assertTrue(tabs { error("stopped read started") }.isCompletedExceptionally)
    }
}

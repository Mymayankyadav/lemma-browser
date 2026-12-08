// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.LinearLayout
import org.lemma.browser.shell.research.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/** Exercises the native Watch boundary on the device; no live account or site. */
internal object B38ResearchFixture {
    @JvmStatic
    fun run(activity: MainActivity, instrumentation: Instrumentation) {
        val loads = CopyOnWriteArrayList<CompletableFuture<ResearchDocument>>()
        val tabs = CopyOnWriteArrayList<FixtureTab>()
        val stops = CopyOnWriteArrayList<String>()
        lateinit var controller: ResearchRunController
        lateinit var view: ResearchWatchView
        instrumentation.b38OnUi {
            controller = ResearchRunController(
                lookup = ResearchPageLookup { _ -> CompletableFuture<ResearchDocument>().also(loads::add) },
                transport = object : ResearchRunTransport {
                    override fun start(runId: String, request: ResearchRequest, run: ResearchRunCommands) = Unit
                    override fun stop(runId: String) { stops.add(runId) }
                },
                scheduler = AndroidResearchScheduler(),
                tabGroups = ResearchTabGroups { name, _, badge ->
                    check(name == "Research · Fixture research")
                    check(badge == "claude")
                    object : ResearchTabGroup {
                        override fun open(url: String): ResearchTab = FixtureTab().also(tabs::add)
                        override fun close() { tabs.forEach(FixtureTab::close) }
                    }
                },
            )
            view = ResearchWatchView(activity, controller)
            view.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ResearchProgressCard(activity, controller, object : ResearchReportHost {
                    override fun openResearchReport(readerRef: String) = Unit
                    override fun openResearchSources(question: String, citedUrls: List<String>) = Unit
                }))
            })
            activity.setContentView(view)
            view.setForeground(true)
        }
        try {
            waitFor("research surface focus") { instrumentation.b38OnUi { view.hasWindowFocus() } }
            instrumentation.b38OnUi {
                view.refreshWatchState()
                controller.start(ResearchRequest("Fixture research", depth = ResearchDepth.QUICK))
                check(controller.progress()?.state == ResearchState.RUNNING)
                controller.addSource("https://research.fixture.invalid/touch")
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
                try { view.dispatchTouchEvent(event) } finally { event.recycle() }
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(tabs.last().closed)

                view.refreshWatchState()
                check(controller.resume())
                controller.addSource("https://research.fixture.invalid/bubble")
                view.setBubble(true)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(!controller.resume())
                view.setBubble(false)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(controller.resume())

                controller.addSource("https://research.fixture.invalid/leave")
                view.setForeground(false)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(loads.last().isCancelled)
                check(!controller.resume())
                view.setForeground(true)
                check(controller.progress()?.state == ResearchState.PAUSED)
                check(controller.resume())
                controller.addSource("https://research.fixture.invalid/lock")
            }

            // A real screen-off broadcast exercises lock observation in the native view.
            instrumentation.uiAutomation.executeShellCommand("input keyevent 223").close()
            waitFor("visible research pause on lock") {
                instrumentation.b38OnUi { controller.progress()?.state == ResearchState.PAUSED }
            }
            instrumentation.b38OnUi {
                view.refreshWatchState()
                check(!controller.resume())
                check(loads.last().isCancelled)
            }
            instrumentation.uiAutomation.executeShellCommand("input keyevent 224").close()
            instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
            waitFor("research focus after wake") { instrumentation.b38OnUi { view.hasWindowFocus() } }
            instrumentation.b38OnUi {
                view.setForeground(true)
                view.refreshWatchState()
                check(controller.resume())
                controller.addSource("https://research.fixture.invalid/stop")
                val before = SystemClock.elapsedRealtime()
                controller.stop()
                check(SystemClock.elapsedRealtime() - before < 2_000)
                check(controller.progress()?.state == ResearchState.STOPPED)
                check(loads.last().isCancelled && tabs.all { it.closed })
                check(stops.size == 1)
            }
        } finally {
            instrumentation.uiAutomation.executeShellCommand("input keyevent 224").close()
            instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard").close()
            instrumentation.b38OnUi { controller.stop() }
        }
    }

    private class FixtureTab : ResearchTab {
        var closed = false
        override fun show(source: ResearchSource, publicText: String?) = Unit
        override fun close() { closed = true }
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $label" }
            SystemClock.sleep(25)
        }
    }
}

private fun <T> Instrumentation.b38OnUi(action: () -> T): T {
    val result = AtomicReference<T>()
    val failure = AtomicReference<Throwable>()
    runOnMainSync {
        try { result.set(action()) } catch (error: Throwable) { failure.set(error) }
    }
    failure.get()?.let { throw it }
    return result.get()
}

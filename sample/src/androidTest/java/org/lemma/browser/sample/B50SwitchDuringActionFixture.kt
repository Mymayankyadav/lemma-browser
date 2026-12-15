// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveTabProfile
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class B50SwitchDuringActionFixture : GuardedBrowserFixtureTest() {
    fun testQueuedClickIsRetiredWhenOwnerSwitchesAndStopClosesTabs() {
        val test = instrumentation
        val activity = getActivity()
        val gate = CompletableFuture<GuardLease>()
        val entered = CompletableFuture<Unit>()
        var hold = false
        var cancelled = false
        val lease = object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() { cancelled = true }
        }
        B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8765/b50-stale-action.html"), setOf(8765),
            taskTabs = true, gate = { if (hold) { entered.complete(Unit); gate } else CompletableFuture.completedFuture(lease) }).use { seat ->
            seat.start()
            val old = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            var lastPage: org.json.JSONObject? = null
            val map = try {
                seat.awaitMap { page ->
                    lastPage = page
                    seat.entries(page).any { it.optString("name") == "Add one" }
                }
            } catch (failure: AssertionError) {
                // Preserve the hard-site assertion; print the actual task-bound page and read outcome.
                val binding = test.onUi { seat.browser.currentTabBinding() }
                val mode = test.onUi { seat.runner.state.mode }
                val direct = runCatching {
                    test.onUi { seat.browser.read(PageRead(PageScope.PAGE)) }.get(10, TimeUnit.SECONDS).data.toString()
                }.fold({ it.take(3000) }, { "${it.javaClass.simpleName}: ${it.message}" })
                throw AssertionError(
                    "B50 task-bound stale-action map missing Add one; binding=$binding mode=$mode last=${lastPage?.toString()?.take(3000)} direct=$direct",
                    failure,
                )
            }
            check(seat.entry(map, "Add one").optString("role") == "button")
            check(seat.hasText(map, "Count 0"))
            val ref = seat.ref(map, "Add one")
            val screenshot = seat.screenshot()
            test.onUi { hold = true }
            val pending = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(ref), old))) }
            // Wait for preparation to reach the queued guard. The incomplete gate cannot dispatch input.
            entered.get(10, TimeUnit.SECONDS)
            check(!pending.isDone)
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab())
                check(seat.browser.tabs().size == 2)
                check(seat.browser.tabs().map { it.identity?.contextId }.distinct().size == 2)
                check(seat.browser.selectOwnerTab(old.tabRef))
                gate.complete(lease)
            }
            check(pending.get(10, TimeUnit.SECONDS).single().outcome != StepOutcome.APPLIED)
            test.onUi { check(cancelled) }
            val returned = seat.awaitText("Count 0")
            check(seat.hasText(returned, "Count 0"))
            check(test.onUi { !org.lemma.browser.core.DriveRuntimeFixture.hasScreenshot(seat.browser, screenshot.ref) })
            test.onUi { check(seat.runner.giveBack()) }
            val stale = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(ref), old))) }
                .get(10, TimeUnit.SECONDS).single()
            check(stale.code == "stale_tab" && stale.outcome == StepOutcome.BLOCKED)
            check(stale.page?.profile == DriveTabProfile.PRIVATE)
            // Prove the same target has a real effect with a *fresh* identity and guard.
            // The earlier Count 0 check is meaningful only if authorized input can increment it.
            test.onUi { hold = false }
            val fresh = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            val live = seat.awaitMap { page -> seat.entries(page).any { it.optString("name") == "Add one" } }
            val applied = test.onUi {
                seat.runner.runBound(listOf(BoundDriveStep(DriveStep.Click(seat.ref(live, "Add one")), fresh)))
            }.get(10, TimeUnit.SECONDS).single()
            check(applied.outcome == StepOutcome.APPLIED)
            check(seat.hasText(seat.awaitText("Count 1"), "Count 1"))
            test.onUi {
                seat.runner.pause(PauseReason.TAKE_OVER)
                check(seat.browser.openOwnerPrivateTab(URI("http://127.0.0.1:8765/b50-stale-action.html")))
                seat.runner.stop()
                check(seat.browser.tabs().isEmpty())
            }
            // The capture is in memory only: there must not be a screenshot file with its opaque reference.
            check(activity.cacheDir.walkTopDown().none { it.isFile && it.name.contains(screenshot.ref.id) &&
                it.extension.lowercase() in setOf("jpg", "jpeg", "png") })
        }
    }
}

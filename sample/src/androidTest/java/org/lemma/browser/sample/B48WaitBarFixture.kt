// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.approvals.DriveSetupPreset
import org.lemma.browser.approvals.DriveSetupRequest
import org.lemma.browser.core.B48WaitSeatFixture
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.R
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

internal object B48WaitBarFixture {
    @JvmStatic
    fun run(activity: MainActivity, test: Instrumentation) {
        val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
        val installed = CompletableFuture<WebExtension>()
        test.onUi {
            PageMapper.install(runtime).accept({ installed.complete(checkNotNull(it)) },
                { installed.completeExceptionally(checkNotNull(it)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val html = "<!doctype html><title>Bar fixture</title><button autofocus>First</button><button>Second</button>"
        B48HardSitesFixture.FramePage(8766, html).use {
            val seat = test.onUi { B48WaitSeatFixture.open(activity, runtime, extension) }
            try {
                val task = "Check the bar"
                test.onUi {
                    activity.setContentView(seat.view)
                    seat.showSetup(DriveSetupRequest("Claude", "Local fixture", task,
                        listOf(DriveSetupPreset("standard", "Standard", emptyList())), "standard")) { true }
                }
                test.onUi {
                    check(seat.view.visibleViews().single {
                        it.contentDescription?.toString() == "Start Claude's drive session"
                    }.performClick())
                }
                await("loaded fixture") {
                    runCatching { test.onUi { seat.read() }.get(4, TimeUnit.SECONDS).data.optString("title") }
                        .getOrNull() == "Bar fixture"
                }
                fun bandStartsWith(prefix: String) = test.onUi {
                    seat.view.visibleViews().filterIsInstance<TextView>().any {
                        it.text.startsWith("$prefix · ")
                    }
                }
                check(bandStartsWith(task))
                val key = activity.getString(R.string.b48_press_key, DriveKey.TAB.wireName)
                val wait = activity.getString(R.string.b48_wait)
                val batch = test.onUi { seat.run(listOf(DriveStep.Key(DriveKey.TAB), DriveStep.Wait(2000))) }
                await("dispatched Tab") { bandStartsWith("$key · $task") }
                await("Wait replacing Tab") { bandStartsWith("$wait · $task") }
                check(!bandStartsWith("$key · $task"))
                await("restored task detail") { bandStartsWith(task) }
                check(!bandStartsWith("$wait · $task"))
                check(batch.get(30, TimeUnit.SECONDS).map { it.outcome } ==
                    listOf(StepOutcome.APPLIED, StepOutcome.APPLIED))
            } finally {
                test.onUi { seat.close() }
            }
        }
    }

    private fun View.visibleViews(): Sequence<View> = sequence {
        if (!isShown) return@sequence
        yield(this@visibleViews)
        if (this@visibleViews is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).visibleViews())
        }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(20)
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import org.lemma.browser.agent.DriveGuard
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.tabs.DriveInvalidation
import org.lemma.browser.agent.tabs.DriveObservationBinding
import org.lemma.browser.agent.tabs.DriveObservationHost
import org.lemma.browser.agent.tabs.DriveSignalKind
import org.lemma.browser.agent.tabs.DriveWait
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Exercise a real HTTPS seat and page map. The fixture controls only the workflow lease and guard. */
internal object B53ObservationFixture {
    fun run(activity: MainActivity, test: Instrumentation) {
        var reads = 0
        var holding = false
        val pending = CompletableFuture<GuardLease>()
        val cancelled = CompletableFuture<Unit>()
        val lease = object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() { cancelled.complete(Unit) }
        }
        val guard = DriveGuard {
            reads++
            if (holding) pending else CompletableFuture.completedFuture(lease)
        }
        B50ApprovedFileFixture.withSeat(activity, test, guard) { seat, _ ->
            val tab = test.onUi { checkNotNull(seat.taskTabState()).current }
            val deadline = SystemClock.elapsedRealtime() + 30_000
            val binding = DriveObservationBinding("fixture-drive", "step", "resource", 1, tab, deadline)
            val host = object : DriveObservationHost {
                override val taskId = binding.taskId
                var enabled = false
                var listener: (() -> Unit)? = null
                override fun workflowsEnabled() = enabled
                override fun current() = binding.takeIf { enabled }
                override fun onInvalidated(listener: () -> Unit): AutoCloseable {
                    check(this.listener == null)
                    this.listener = listener
                    return AutoCloseable { this.listener = null }
                }
            }
            val observations = test.onUi { seat.bindWorkflowObservations(host) }
            fun waitFor(condition: DriveWait) = test.onUi {
                observations.waitFor(binding, condition, deadline, freshnessMillis = 15_000, readBudget = 2)
            }
            val denied = waitFor(DriveWait.PageReady).get(5, TimeUnit.SECONDS)
            check(denied.invalidation == DriveInvalidation.UNAVAILABLE)
            test.onUi { check(reads == 0); host.enabled = true }
            val ready = waitFor(DriveWait.PageReady).get(20, TimeUnit.SECONDS)
            check(ready.kind == DriveSignalKind.PAGE_READY && ready.binding == binding && ready.sourceRevision != null)
            test.onUi {
                check(host.listener == null && reads == 1)
                holding = true
            }
            val waiting = waitFor(DriveWait.Selector("button", "Later"))
            test.onUi {
                check(reads == 2 && !waiting.isDone)
                host.enabled = false
                checkNotNull(host.listener).invoke()
                check(host.listener == null)
                pending.complete(lease)
            }
            check(waiting.get(5, TimeUnit.SECONDS).invalidation == DriveInvalidation.REBOUND)
            cancelled.get(5, TimeUnit.SECONDS)
            test.onUi { check(reads == 2 && host.listener == null) }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.classify

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.*
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Run the real wait controller and classified runner against a monotonic clock and held native reads. */
object B53ObservationCheck {
    private val button = DriveWait.Selector("button", "Details")
    private val change = DriveWait.ValueChange(button, DriveObservedState.EXPANDED)
    private val media = DriveWait.MediaReady("pm:12345:e1", 8)
    private val tab = DriveTabBinding("t1", 2, DriveTabProfile.PRIVATE)
    private val scope = DriveObservationBinding("task", "step", "resource", 3, tab, 9_000)
    private val click = DriveStep.Click(ElementRef("12345:1", "e1"))

    private class Fixture : DriveScheduler, ObservationSeat, DriveObservationHost, DriveBrowser {
        private data class Task(val at: Long, val action: () -> Unit)
        private val tasks = mutableListOf<Task>()
        var now = 100L
        override fun nowMillis() = now
        override fun dispatch(action: () -> Unit) = action()
        override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
            val next = Task(now + delayMillis, action)
            tasks += next
            return AutoCloseable { tasks.remove(next) }
        }

        fun advance(millis: Long) {
            val until = now + millis
            while (true) {
                val task = tasks.minByOrNull { it.at }?.takeIf { it.at <= until } ?: break
                tasks.remove(task)
                now = task.at
                task.action()
            }
            now = until
        }

        var enabled = true
        var foreground = true
        var permitted = true
        var selected = tab
        var step: DriveObservationBinding? = scope
        var native: Any? = "document"
        var revision = "12345:1"
        override fun publishedRevision() = revision
        var expiry = 8_000L
        var changed: (() -> Unit)? = null
        var lost: (() -> Unit)? = null
        var samples = mutableListOf<CompletableFuture<ObservationSample>>()
        var classified = 0
        var effects = 0
        var afterDispatch: () -> Unit = {}
        var guard = CompletableFuture<GuardLease>()
        var held = false
        var cancelled = false
        var handoff = false
        override val taskId = scope.taskId
        override fun workflowsEnabled() = enabled
        override fun current() = step
        override fun onInvalidated(listener: () -> Unit): AutoCloseable {
            check(lost == null)
            lost = listener
            return AutoCloseable { if (lost === listener) lost = null }
        }
        override fun permitsAction(binding: DriveObservationBinding, step: DriveStep) = permitted
        override fun checkThread() = Unit
        override fun window(acting: Boolean) = if (foreground) ObservationWindow(selected, expiry, native) else null
        override fun watch(listener: () -> Unit): AutoCloseable {
            check(changed == null)
            changed = listener
            return AutoCloseable { if (changed === listener) changed = null }
        }
        override fun sample(condition: DriveWait) = CompletableFuture<ObservationSample>().also { samples += it }
        override fun runClassified(
            step: BoundDriveStep, current: () -> Boolean, renew: (DriveStep, DriveStep) -> Boolean,
        ) = runner.stepRunner.runObserved(current) { runner.runBoundCommand(listOf(step), renew) }

        override val requiresTabBinding = true
        override fun currentTabBinding() = selected
        override fun isAvailable() = foreground
        override fun tabs() = listOf(DriveTab(selected.tabRef, "", false, true))
        override fun prepare(step: DriveStep) = CompletableFuture.completedFuture<PreparedBrowserStep?>(object : PreparedBrowserStep {
            override val context = StepContext(step, selected.tabRef, page, target = StepTarget(
                (step as DriveStep.Click).target, "button", "Details", "button", false, null, null,
                emptyList(), true, TargetRect(0f, 0f, 40f, 50f)))
            override fun screenPresentation() = CompletableFuture.completedFuture(true)
        })
        override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
            check(stillAuthorized() && selected == tab && foreground && permitted)
            effects++
            afterDispatch()
            return CompletableFuture.completedFuture(true)
        }
        override fun cancelInput() = Unit
        private val lease = object : GuardLease {
            override fun finish() = CompletableFuture.completedFuture(true)
            override fun cancel() { cancelled = true }
        }
        private val page = URI("https://shop.test")
        private val runner = ClassifiedStepRunner(this, { StepPermission.Allow }, {
            if (held) guard else CompletableFuture.completedFuture(lease)
        }, {}, this, { canRead ->
            check(canRead(StepContext(DriveStep.ReadMap, selected.tabRef, page)))
            classified++
            CompletableFuture.completedFuture(if (handoff) ReviewPage(page, ClassifiedAction.PAYMENT) else null)
        }, {}, {})
        val observer = DriveObservations(this, this, this)
        init { check(runner.giveBack()) }

        fun wait(condition: DriveWait = button, budget: Int = 5, deadline: Long = 7_000L) =
            observer.waitFor(scope, condition, deadline, 2_000L, budget)
        fun publish(
            id: String = "12345:1", ref: String? = "e1", value: Boolean? = null, matched: Boolean = true,
        ) = samples.last().complete(ObservationSample(id, matched, ref?.let { ElementRef(id, it) }, value))
        fun issue(): DriveObservation {
            val answer = wait()
            check(publish() && answer.isDone)
            return answer.join()
        }
        fun release() = guard.complete(lease)
        fun detached() {
            check(changed == null && lost == null && tasks.isEmpty())
        }
    }

    private fun CompletableFuture<DriveObservation>.reason(expected: DriveInvalidation) {
        check(isDone)
        val signal = join()
        check(signal.kind == DriveSignalKind.INVALIDATED && signal.invalidation == expected && !signal.isFresh(signal.sampledAtMillis))
    }

    @JvmStatic fun main(args: Array<String>) = run()

    fun run() {
        projection()
        kindsAndFreshness()
        retirement()
        classifiedActions()
        println("B53 observation, expiry, revocation and classified action checks passed")
    }

    private fun projection() {
        fun entry(screened: Boolean, value: Any? = null) =
            ObservedControl("e1", "button", "Details", screened, value)
        fun select(vararg entries: ObservedControl) = projectControl("12345:1", change, entries.asSequence())
        check(select(entry(true, true)).value == true)
        check(select(entry(true, "mixed")).value == null)
        check(!select(entry(false, true)).matched)
        check(!select(ObservedControl("e1", "button", "Different", true, true)).matched)
        check(runCatching { select(entry(true), entry(true)) }.isFailure)
        fun player(source: String, seconds: Long?, duration: Long? = 100, id: String = media.elementId) =
            ObservedMedia(id, source, "video", seconds, duration)
        fun ready(vararg entries: ObservedMedia) = projectMedia("12345:1", media, entries.asSequence()).matched
        check(ready(player("direct", 8)))
        check(!ready(player("direct", 7)) && !ready(player("direct", null)))
        check(!ready(player("direct", 8, 7)) && !ready(player("direct", 8, id = "pm:12345:e2")))
        check(!ready(player("unknown", 8)) && !ready(player("stream", 8)))
        check(runCatching { ready(player("protected", 8)) }.isFailure)
        check(runCatching { ready(player("direct", 8), player("direct", 8)) }.isFailure)
        check(runCatching { projectMedia("54321:2", media, sequenceOf(player("direct", 8))) }.isFailure)
    }

    private fun kindsAndFreshness() {
        with(Fixture()) {
            native = null
            val answer = wait(DriveWait.PageReady)
            advance(500)
            check(samples.isEmpty())
            native = "loaded"
            advance(500)
            check(publish(ref = null))
            val signal = answer.join()
            check(signal.kind == DriveSignalKind.PAGE_READY && signal.binding == scope && signal.sourceRevision == "12345:1")
            check(signal.sampledAtMillis == 1_100L && signal.isFresh(3_099) && !signal.isFresh(3_100))
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            check(publish(ref = null, matched = false))
            advance(500)
            check(publish("12345:2"))
            check(answer.join().kind == DriveSignalKind.SELECTOR && answer.join().target == ElementRef("12345:2", "e1"))
            detached()
        }
        with(Fixture()) {
            val answer = wait(change)
            check(publish(value = false))
            advance(500)
            check(publish(value = true) && !answer.isDone) // Duplicate revision.
            advance(500)
            check(publish("12345:2", value = false) && !answer.isDone)
            advance(500)
            check(publish("12345:3", value = true))
            check(answer.join().kind == DriveSignalKind.VALUE_CHANGE && answer.join().sourceRevision == "12345:3")
            check(answer.join().readCount == 4)
            detached()
        }
        with(Fixture()) {
            val answer = wait(media)
            check(publish(ref = null, matched = false))
            advance(500)
            check(publish("12345:2", ref = null))
            check(answer.join().kind == DriveSignalKind.MEDIA_READY && answer.join().target == null)
            detached()
        }
        for (revision in listOf("12345:1", "54321:3")) with(Fixture()) {
            val answer = wait(change)
            check(publish("12345:2", value = true))
            advance(500)
            check(publish(revision, value = false))
            answer.reason(DriveInvalidation.STALE)
            detached()
        }
        with(Fixture()) {
            val answer = wait(change)
            check(publish(value = false))
            advance(500)
            check(publish("12345:2", "e2", true)) // Frame replaced, same label.
            answer.reason(DriveInvalidation.REBOUND)
            detached()
        }
    }

    private fun retirement() {
        val refusals = listOf<Fixture.() -> Unit>(
            { enabled = false }, { foreground = false }, { step = null }, { step = scope.copy(taskId = "new") },
            { step = scope.copy(generation = 4) }, { step = scope.copy(stepId = "new") },
            { step = scope.copy(resourceId = "new") }, { selected = tab.copy(tabRef = "t2") },
            { selected = tab.copy(profile = DriveTabProfile.PERSONAL) }, { selected = tab.copy(tabVersion = 3) },
        )
        with(Fixture()) {
            val wrong = scope.copy(taskId = "different")
            step = wrong
            observer.waitFor(wrong, button, 7_000, 2_000, 2).reason(DriveInvalidation.UNAVAILABLE)
            check(samples.isEmpty())
            detached()
        }
        for (refuse in refusals) with(Fixture()) {
            refuse()
            wait().reason(DriveInvalidation.UNAVAILABLE)
            check(samples.isEmpty())
            detached()
        }
        for (refuse in refusals) with(Fixture()) {
            val answer = wait()
            refuse()
            check(publish())
            answer.reason(DriveInvalidation.UNAVAILABLE)
            detached()
        }
        with(Fixture()) {
            val first = wait()
            val previousListener = checkNotNull(changed)
            val second = wait()
            val third = wait()
            first.reason(DriveInvalidation.REBOUND)
            second.reason(DriveInvalidation.REBOUND)
            previousListener()
            check(samples.take(2).all { it.isCancelled } && !third.isDone)
            check(publish() && third.join().kind == DriveSignalKind.SELECTOR)
            detached()
        }
        for (revoke in listOf<Fixture.() -> Unit>({ lost!!() }, { changed!!() })) with(Fixture()) {
            val answer = wait()
            revoke()
            answer.reason(DriveInvalidation.REBOUND)
            check(!publish() && effects == 0)
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            native = "redirect"
            check(publish())
            answer.reason(DriveInvalidation.REBOUND)
            detached()
        }
        with(Fixture()) {
            val answer = wait(deadline = 250)
            advance(150)
            answer.reason(DriveInvalidation.TIMED_OUT)
            check(!publish() && effects == 0)
            detached()
        }
        with(Fixture()) {
            expiry = 250
            val answer = wait()
            advance(150)
            answer.reason(DriveInvalidation.EXPIRED)
            check(!publish())
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            now = 7_000 // A queued reply runs ahead of a delayed timeout callback.
            check(publish())
            answer.reason(DriveInvalidation.TIMED_OUT)
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            advance(2_000)
            check(publish())
            answer.reason(DriveInvalidation.STALE)
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            observer.close()
            answer.reason(DriveInvalidation.STOPPED)
            check(!publish() && effects == 0)
            detached()
        }
        with(Fixture()) {
            val answer = wait()
            answer.cancel(false)
            check(samples.single().isCancelled)
            detached()
        }
        with(Fixture()) {
            val answer = wait(budget = 1)
            check(publish(ref = null, matched = false))
            answer.reason(DriveInvalidation.READ_LIMIT)
            detached()
        }
    }

    private fun classifiedActions() {
        with(Fixture()) {
            val signal = issue()
            check(observer.act(signal, click).join().single().outcome == StepOutcome.APPLIED)
            check(classified == 2 && effects == 1)
            check(observer.act(signal, click).isCompletedExceptionally && effects == 1)
            detached()
        }
        with(Fixture()) {
            afterDispatch = { selected = tab.copy(tabVersion = 3); native = "destination" }
            check(observer.act(issue(), click).join().single().outcome == StepOutcome.APPLIED)
            check(classified == 2 && effects == 1)
            detached()
        }
        with(Fixture()) {
            handoff = true
            check(observer.act(issue(), click).join().single().outcome == StepOutcome.YOUR_TURN)
            check(classified == 1 && effects == 0)
            detached()
        }
        with(Fixture()) {
            val signal = issue()
            check(observer.act(signal, DriveStep.Click(ElementRef("12345:2", "e1"))).isCompletedExceptionally)
            check(observer.act(signal, DriveStep.SwitchTab("t2")).isCompletedExceptionally)
            check(observer.act(signal, DriveStep.CloseTab("t2")).isCompletedExceptionally)
            check(effects == 0 && classified == 0)
        }
        val invalidate = listOf<Fixture.() -> Unit>(
            { selected = tab.copy(tabVersion = 3) }, { selected = tab.copy(tabRef = "t2") },
            { native = "new document" }, { step = scope.copy(generation = 4) }, { revision = "12345:8" },
            { foreground = false }, { permitted = false }, { enabled = false }, { now = 2_100 }, { observer.close() },
        )
        for (change in invalidate) with(Fixture()) {
            val signal = issue()
            change()
            check(observer.act(signal, click).isCompletedExceptionally && effects == 0 && classified == 0)
        }
        with(Fixture()) {
            held = true
            val pending = observer.act(issue(), click)
            advance(2_000)
            check(lost == null && !pending.isDone)
            check(release() && pending.join().single().outcome != StepOutcome.APPLIED && effects == 0)
            detached()
        }
        for (change in invalidate + listOf<Fixture.() -> Unit>({ lost!!() })) with(Fixture()) {
            held = true
            val pending = observer.act(issue(), click)
            check(classified == 1 && !pending.isDone)
            change()
            check(release() && pending.isDone)
            check(pending.join().single().outcome != StepOutcome.APPLIED && cancelled && effects == 0)
            detached()
        }
    }
}

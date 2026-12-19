// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.BoundDriveStep
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.StepResult
import java.util.concurrent.CompletableFuture

/** The identity includes native document and grant epochs. Null is permitted only while initially loading. */
internal data class ObservationWindow(val tab: DriveTabBinding, val expiresAt: Long, val identity: Any?)

internal data class ObservationSample(
    val revision: String, val matched: Boolean, val target: ElementRef? = null, val value: Boolean? = null,
)

internal interface ObservationSeat {
    fun checkThread()
    fun window(acting: Boolean): ObservationWindow?
    fun watch(listener: () -> Unit): AutoCloseable
    fun publishedRevision(): String?
    fun sample(condition: DriveWait): CompletableFuture<ObservationSample>
    fun runClassified(
        step: BoundDriveStep, current: () -> Boolean, renew: (DriveStep, DriveStep) -> Boolean,
    ): CompletableFuture<List<StepResult>>
}

/** One active wait per seat. All state is owned by the UI thread, including completion and cancellation. */
class DriveObservations internal constructor(
    private val scheduler: DriveScheduler,
    private val host: DriveObservationHost,
    private val seat: ObservationSeat,
) : AutoCloseable {
    private class Pending(
        val binding: DriveObservationBinding, val condition: DriveWait, val deadline: Long,
        val freshness: Long, var remaining: Int,
    ) {
        val result = CompletableFuture<DriveObservation>()
        var readCount = 0
        var finished = false
        var window: ObservationWindow? = null
        var previous: ObservationSample? = null
        var read: CompletableFuture<ObservationSample>? = null
        var wake: AutoCloseable? = null
        var timeout: AutoCloseable? = null
        var changes: AutoCloseable? = null
        var revocation: AutoCloseable? = null
    }

    private val taskId = host.taskId
    private var active: Pending? = null
    private var last: Pair<DriveObservation, ObservationWindow>? = null
    private var closed = false
    private var retireAction: (() -> Unit)? = null

    private fun current(binding: DriveObservationBinding, action: Boolean = false): ObservationWindow? =
        runCatching {
            if (closed || binding.taskId != taskId || !host.workflowsEnabled() || host.current() != binding) return null
            seat.window(action)?.takeIf { it.tab == binding.tab }
        }.getOrNull()

    /** Deadline, freshness, and the run's remaining read allowance are supplied by the executor. */
    fun waitFor(
        binding: DriveObservationBinding, condition: DriveWait, deadlineMillis: Long,
        freshnessMillis: Long, readBudget: Int,
    ): CompletableFuture<DriveObservation> {
        seat.checkThread()
        require(freshnessMillis > 0 && readBudget >= 0)
        val job = Pending(binding, condition, deadlineMillis, freshnessMillis, readBudget)
        val replaced = active
        active = job
        last = null
        replaced?.let { finish(it, DriveInvalidation.REBOUND) }
        if (active !== job) return job.result
        job.result.whenComplete { _, _ -> scheduler.dispatch {
            if (active === job) finish(job, DriveInvalidation.CANCELLED)
        } }
        if (closed || retireAction != null || checkWindow(job) == null) {
            if (active === job) finish(job, DriveInvalidation.UNAVAILABLE)
            return job.result
        }
        try {
            val revocation = host.onInvalidated { finish(job, DriveInvalidation.REBOUND) }
            if (active !== job) revocation.close() else {
                job.revocation = revocation
                val listener = seat.watch { finish(job, DriveInvalidation.REBOUND) }
                if (active !== job) listener.close() else {
                    job.changes = listener
                    probe(job)
                }
            }
        } catch (_: RuntimeException) {
            finish(job, DriveInvalidation.UNAVAILABLE)
        }
        return job.result
    }

    /** Inspect native identity and the clock on entry and again after every asynchronous boundary. */
    private fun checkWindow(job: Pending): ObservationWindow? {
        if (active !== job) return null
        val window = current(job.binding)
        val now = scheduler.nowMillis()
        val previous = job.window
        val failure = when {
            now >= job.deadline -> DriveInvalidation.TIMED_OUT
            now >= job.binding.expiresAtMillis -> DriveInvalidation.EXPIRED
            window == null -> DriveInvalidation.UNAVAILABLE
            now >= window.expiresAt -> DriveInvalidation.EXPIRED
            previous?.identity != null && window != previous -> DriveInvalidation.REBOUND
            else -> null
        }
        if (failure != null) {
            finish(job, failure)
            return null
        }
        if (active !== job || window == null) return null
        if (window != previous) {
            job.window = window
            job.timeout?.close()
            val end = minOf(job.deadline, job.binding.expiresAtMillis, window.expiresAt)
            job.timeout = scheduler.after(end - now) {
                finish(job, if (end == job.deadline) DriveInvalidation.TIMED_OUT else DriveInvalidation.EXPIRED)
            }
        }
        return window
    }

    private fun retry(job: Pending) {
        if (job.remaining <= 0) return finish(job, DriveInvalidation.READ_LIMIT)
        job.wake = scheduler.after(500L) { probe(job) }
    }

    private fun probe(job: Pending) {
        val window = checkWindow(job) ?: return
        if (window.identity == null) return retry(job)
        if (job.remaining <= 0) return finish(job, DriveInvalidation.READ_LIMIT)
        job.remaining--
        job.readCount++
        val sampledAt = scheduler.nowMillis()
        val read = runCatching { seat.sample(job.condition) }.getOrElse {
            return finish(job, DriveInvalidation.UNAVAILABLE)
        }
        if (active !== job) {
            read.cancel(false)
            return
        }
        job.read = read
        read.whenComplete { sample, error -> scheduler.dispatch {
            if (active !== job || job.read !== read) return@dispatch
            job.read = null
            if (checkWindow(job) == null) return@dispatch
            if (sample == null || error != null) return@dispatch finish(job, DriveInvalidation.UNAVAILABLE)
            accept(job, sample, sampledAt, window)
        } }
    }

    private fun accept(job: Pending, sample: ObservationSample, sampledAt: Long, window: ObservationWindow) {
        val id = sample.revision
        val prior = job.previous
        if (!id.matches(REVISION) || sample.target?.let { it.snapshotId != id } == true ||
            prior != null && id.substringBefore(':') != prior.revision.substringBefore(':')
        ) return finish(job, DriveInvalidation.STALE)
        if (prior != null) {
            if (id == prior.revision) return retry(job)
            if (id.substringAfter(':').toLong() < prior.revision.substringAfter(':').toLong())
                return finish(job, DriveInvalidation.STALE)
        }
        if (job.condition is DriveWait.ValueChange) {
            if (prior?.target != null && prior.target.ref != sample.target?.ref)
                return finish(job, DriveInvalidation.REBOUND)
            if (sample.matched && (sample.value == null || sample.target == null))
                return finish(job, DriveInvalidation.UNAVAILABLE)
        }
        job.previous = sample
        if (!sample.matched || job.condition is DriveWait.ValueChange &&
            (prior?.value == null || sample.value == prior.value)
        ) return retry(job)
        val ageLimit = sampledAt + minOf(job.freshness, Long.MAX_VALUE - sampledAt)
        val until = minOf(ageLimit, job.deadline, job.binding.expiresAtMillis, window.expiresAt)
        if (scheduler.nowMillis() >= until) return finish(job, DriveInvalidation.STALE)
        val signal = DriveObservation(job.binding, job.condition.kind, sampledAt, until, id, job.readCount, sample.target)
        finish(job, null, signal)
    }

    private fun finish(job: Pending, reason: DriveInvalidation?, signal: DriveObservation? = null) {
        if (job.finished) return
        job.finished = true
        if (active === job) active = null
        if (signal != null) last = signal to checkNotNull(job.window)
        listOf(job.timeout, job.wake, job.changes, job.revocation).forEach { runCatching { it?.close() } }
        job.read?.cancel(false)
        val now = scheduler.nowMillis()
        job.result.complete(signal ?: DriveObservation(job.binding, DriveSignalKind.INVALIDATED,
            now, now, job.previous?.revision, job.readCount, invalidation = checkNotNull(reason)))
    }

    /** Consume just the most recent live signal once. An observation never grants an edit. */
    fun act(signal: DriveObservation, step: DriveStep): CompletableFuture<List<StepResult>> {
        seat.checkThread()
        val proof = last
        if (retireAction != null || proof?.first !== signal || !targets(signal, step)) return refused()
        last = null
        var valid = true
        var approved = step
        var listener: AutoCloseable? = null
        var expiry: AutoCloseable? = null
        fun retire() {
            valid = false
            runCatching { listener?.close() }
            listener = null
            expiry?.close()
            expiry = null
        }
        fun allowed(): Boolean {
            if (!valid) return false
            val admitted = runCatching {
                host.permitsAction(signal.binding, approved) && current(signal.binding, action = true) == proof.second &&
                    signal.sourceRevision == seat.publishedRevision() && signal.isFresh(scheduler.nowMillis())
            }.getOrDefault(false)
            if (!admitted) retire()
            return valid
        }
        retireAction = ::retire
        val batch = try {
            listener = host.onInvalidated(::retire)
            if (!allowed()) refused() else {
                expiry = scheduler.after((signal.freshUntilMillis - scheduler.nowMillis()).coerceAtLeast(0), ::retire)
                seat.runClassified(BoundDriveStep(step, signal.binding.tab), ::allowed) { original, renewed ->
                    if (original !== step || !allowed() || !host.bindRenewed(signal.binding, original, renewed)) false
                    else {
                        approved = renewed
                        allowed()
                    }
                }
            }
        } catch (_: RuntimeException) { refused() }
        val reply = CompletableFuture<List<StepResult>>()
        batch.whenComplete { receipt, error -> scheduler.dispatch {
            retire()
            retireAction = null
            if (error == null) reply.complete(receipt) else reply.completeExceptionally(error)
        } }
        reply.whenComplete { _, _ -> if (reply.isCancelled) scheduler.dispatch(::retire) }
        return reply
    }

    private fun targets(signal: DriveObservation, step: DriveStep): Boolean = when (step) {
        is DriveStep.Click -> step.target == signal.target
        is DriveStep.Type -> step.target == signal.target
        is DriveStep.Select -> step.target == signal.target && step.option.snapshotId == signal.sourceRevision
        is DriveStep.Check -> step.target == signal.target
        is DriveStep.Download -> step.target == signal.target
        is DriveStep.Navigate, DriveStep.Back, DriveStep.Forward, DriveStep.Reload, is DriveStep.Scroll ->
            signal.kind == DriveSignalKind.PAGE_READY
        else -> false
    }

    private fun refused() = CompletableFuture<List<StepResult>>().apply {
        completeExceptionally(IllegalStateException("No current Drive observation for this action"))
    }

    internal fun invalidate(reason: DriveInvalidation) {
        last = null
        active?.let { finish(it, reason) }
    }

    override fun close() {
        seat.checkThread()
        closed = true
        retireAction?.invoke()
        invalidate(DriveInvalidation.STOPPED)
    }

    private companion object {
        val REVISION = Regex("[0-9-]{5,40}:[1-9][0-9]{0,10}")
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import java.util.UUID
import java.util.concurrent.CompletableFuture

/** One phone-side run. All methods and callbacks except lookup completion use the scheduler's thread. */
class ResearchRunController(
    private val lookup: ResearchPageLookup,
    private val transport: ResearchRunTransport,
    private val scheduler: ResearchScheduler,
    private val tabGroups: ResearchTabGroups,
    private val sitePolicy: ResearchSitePolicy = ResearchSitePolicy.DEFAULT,
) : AutoCloseable {
    private class Load(val url: String, val usedFor: String?) {
        val reply = CompletableFuture<ResearchSourceRead?>()
        var request: CompletableFuture<ResearchDocument>? = null
        var tab: ResearchTab? = null
    }

    private class Subscription(val receive: (ResearchProgress) -> Unit)

    private class Run(val id: String, val request: ResearchRequest, val startAt: Long, val lookup: ResearchPageLookup) {
        val duration = request.depth.minutes * 60_000L
        val visible = request.visibility == ResearchVisibility.VISIBLE
        val cached = linkedMapOf<String, ResearchSourceRead>()
        val queued = linkedMapOf<String, Load>()
        val skippedSites = mutableSetOf<String>()
        val ownerSources = linkedSetOf<String>()
        val deliveredOwnerSources = mutableSetOf<String>()
        var phase = ResearchPhase.PLANNING
        var state = ResearchState.RUNNING
        var pauseReason: ResearchPauseReason? = null
        var pages = 0
        var pending: Load? = null
        var lastSource: String? = null
        var endedAt: Long? = null
        var timer: AutoCloseable? = null
        var group: ResearchTabGroup? = null
        var startedTransport = false
        var transportReady = false
        var readerRef: String? = null
        var citedUrls = emptyList<String>()
    }

    private var current: Run? = null
    private var watch = ResearchWatchState()
    private val listeners = linkedSetOf<Subscription>()
    private var version = 0L
    private var closed = false

    fun start(request: ResearchRequest): String {
        scheduler.requireCurrentThread()
        val previous = current
        check(!closed && (previous == null || previous.endedAt != null)) {
            "Stop the current research run before starting another"
        }
        val prepared = sitePolicy.prepare(request)
        previous?.let(::closeGroup)
        val run = Run(UUID.randomUUID().toString(), prepared, scheduler.nowMillis(), lookup.newRun())
        current = run
        if (run.visible) {
            try {
                val group = tabGroups.create("Research · ${prepared.question}", "purple", "claude")
                if (active(run)) run.group = group else runCatching { group.close() }
            } catch (_: RuntimeException) {
                terminate(run, ResearchState.FAILED, notifyTransport = false)
                return run.id
            }
            if (!active(run)) return run.id
            watchPauseReason()?.let { reason ->
                run.state = ResearchState.PAUSED
                run.pauseReason = reason
            }
        }
        scheduleTick(run)
        publish(run)
        if (!active(run)) return run.id
        prepared.seedUrl?.let { enqueue(run, it, null, allowPaused = true, ownerAdded = true) }
        startTransport(run)
        return run.id
    }

    fun progress(): ResearchProgress? {
        scheduler.requireCurrentThread()
        return current?.let(::snapshot)
    }

    fun observe(observer: (ResearchProgress) -> Unit): AutoCloseable {
        scheduler.requireCurrentThread()
        check(!closed)
        val subscription = Subscription(observer)
        listeners.add(subscription)
        current?.let { runCatching { observer(snapshot(it)) } }
        return AutoCloseable {
            scheduler.requireCurrentThread()
            listeners.remove(subscription)
        }
    }

    fun canAddSource(url: String): Boolean {
        scheduler.requireCurrentThread()
        val run = current ?: return false
        val canonical = sitePolicy.sourceUrl(url) ?: return false
        return active(run) && elapsed(run) < run.duration && permitted(run, canonical) && canQueue(run, canonical)
    }

    /** A source the owner adds while paused waits for an explicit Resume. */
    fun addSource(url: String, usedFor: String? = null): CompletableFuture<ResearchSourceRead?> {
        scheduler.requireCurrentThread()
        val run = current ?: return noSource()
        return enqueue(run, url, usedFor, allowPaused = true, ownerAdded = true)
    }

    fun skipSite(url: String? = null): Boolean {
        scheduler.requireCurrentThread()
        val run = current ?: return false
        if (!inTime(run)) return false
        val canonical = if (url == null) run.pending?.url ?: run.lastSource else sitePolicy.sourceUrl(url)
        if (canonical == null) return false
        val origin = sourceOrigin(canonical)
        if (!run.skippedSites.add(origin)) return false
        val pending = run.pending?.takeIf { sourceOrigin(it.url) == origin }
        if (pending != null) cancelLoad(run, pending)
        val removed = run.queued.values.filter { sourceOrigin(it.url) == origin }
        removed.forEach { run.queued.remove(it.url) }
        val discarded = run.cached.values.filter {
            it.source.status == ResearchSourceStatus.READ && sourceOrigin(it.source.url) == origin
        }
        discarded.forEach { result ->
            run.cached[result.source.url] = ResearchSourceRead(
                result.source.copy(status = ResearchSourceStatus.SKIPPED, usedFor = null), null,
            )
        }
        if (discarded.isNotEmpty()) runCatching {
            run.group?.discardSources(discarded.map { it.source.url }.toSet())
        }
        run.ownerSources.removeAll { sourceOrigin(it) == origin }
        if (run.startedTransport) runCatching { transport.siteSkipped(run.id, origin) }
        publish(run)
        pending?.reply?.complete(null)
        removed.forEach { it.reply.complete(null) }
        drain(run)
        return true
    }

    fun pause(): Boolean {
        scheduler.requireCurrentThread()
        return current?.let { pause(it, ResearchPauseReason.OWNER, notifyTransport = true) } == true
    }

    fun resume(): Boolean {
        scheduler.requireCurrentThread()
        val run = current ?: return false
        if (!inTime(run) || run.state != ResearchState.PAUSED || run.visible && watchPauseReason() != null) return false
        run.pauseReason = null
        run.state = ResearchState.RUNNING
        publish(run)
        if (!run.startedTransport) startTransport(run) else {
            if (running(run)) try {
                transport.resume(run.id)
                run.transportReady = running(run)
            } catch (_: RuntimeException) {
                terminate(run, ResearchState.FAILED, notifyTransport = true)
            }
            deliverOwnerSources(run)
        }
        drain(run)
        return true
    }

    fun stop(): Boolean {
        scheduler.requireCurrentThread()
        return current?.let { terminate(it, ResearchState.STOPPED, notifyTransport = true) } == true
    }

    fun ownerWatchChanged(state: ResearchWatchState) {
        scheduler.requireCurrentThread()
        watch = state
        val run = current ?: return
        if (!run.visible) return
        watchPauseReason()?.let { pause(run, it, notifyTransport = true) }
    }

    fun ownerTouched() {
        scheduler.requireCurrentThread()
        current?.takeIf { it.visible }?.let { pause(it, ResearchPauseReason.TOUCH, notifyTransport = true) }
    }

    fun setPhase(phase: ResearchPhase): Boolean {
        scheduler.requireCurrentThread()
        return current?.let { advance(it, phase) } == true
    }

    fun finish(readerRef: String, citedUrls: List<String>): Boolean {
        scheduler.requireCurrentThread()
        return current?.let { finish(it, readerRef, citedUrls) } == true
    }

    override fun close() {
        scheduler.requireCurrentThread()
        if (closed) return
        closed = true
        current?.let { terminate(it, ResearchState.STOPPED, notifyTransport = true) }
        current?.let(::closeGroup)
        listeners.clear()
    }

    private inner class Commands(private val run: Run) : ResearchRunCommands {
        override fun addSource(url: String, usedFor: String?): CompletableFuture<ResearchSourceRead?> {
            scheduler.requireCurrentThread()
            return enqueue(run, url, usedFor, allowPaused = false)
        }

        override fun setPhase(phase: ResearchPhase): Boolean = advance(run, phase)

        override fun note(url: String, usedFor: String): Boolean {
            scheduler.requireCurrentThread()
            if (!running(run)) return false
            val canonical = sitePolicy.sourceUrl(url) ?: return false
            if (!permitted(run, canonical)) return false
            val read = run.cached[canonical]?.takeIf { it.source.status == ResearchSourceStatus.READ } ?: return false
            run.cached[canonical] = read.copy(source = read.source.copy(usedFor = tidyLabel(usedFor, 120)))
            publish(run)
            return true
        }

        override fun finish(readerRef: String, citedUrls: List<String>): Boolean =
            this@ResearchRunController.finish(run, readerRef, citedUrls)

        override fun fail(): Boolean = terminate(run, ResearchState.FAILED, notifyTransport = false)

        override fun pause(): Boolean = pause(run, ResearchPauseReason.OWNER, notifyTransport = false)

        override fun stop(): Boolean = terminate(run, ResearchState.STOPPED, notifyTransport = false)

        override fun stopWithReport(readerRef: String, citedUrls: List<String>): Boolean {
            scheduler.requireCurrentThread()
            if (!active(run)) return false
            // A stale or untrusted report must never turn Stop into permission to keep working.
            val citations = reportCitations(run, readerRef, citedUrls)
            run.readerRef = readerRef.takeIf { citations != null }
            run.citedUrls = citations.orEmpty()
            return terminate(run, ResearchState.STOPPED, notifyTransport = false)
        }
    }

    private fun enqueue(run: Run, raw: String, usedFor: String?, allowPaused: Boolean,
        ownerAdded: Boolean = false): CompletableFuture<ResearchSourceRead?> {
        if (!inTime(run) || !allowPaused && !running(run)) return noSource()
        val url = sitePolicy.sourceUrl(raw) ?: return noSource()
        if (!permitted(run, url) || !canQueue(run, url)) return noSource()
        if (ownerAdded && url !in run.deliveredOwnerSources &&
            run.cached[url]?.source?.status != ResearchSourceStatus.SKIPPED
        ) run.ownerSources.add(url)
        run.cached[url]?.let {
            deliverOwnerSources(run)
            return CompletableFuture.completedFuture(when {
                !active(run) || !permitted(run, url) -> null
                run.state == ResearchState.PAUSED -> it.copy(publicText = null)
                else -> it
            })
        }
        val job = run.pending?.takeIf { it.url == url } ?: run.queued.getOrPut(url) {
            Load(url, tidyLabel(usedFor, 120))
        }
        drain(run)
        // Each caller gets a dependent future. The run retains cancellation authority over its load.
        return job.reply.thenApply { it }
    }

    private fun canQueue(run: Run, url: String): Boolean =
        url in run.cached || run.pending?.url == url || url in run.queued ||
            run.phase != ResearchPhase.WRITING && run.pages + run.queued.size < run.request.depth.pages

    private fun permitted(run: Run, url: String): Boolean {
        val origin = sourceOrigin(url)
        return origin !in run.request.avoid && origin !in run.skippedSites && sitePolicy.canRead(url)
    }

    private fun startTransport(run: Run) {
        if (run.startedTransport || !running(run)) return
        try {
            run.startedTransport = true
            transport.start(run.id, run.request, Commands(run))
            run.transportReady = running(run)
        } catch (_: RuntimeException) {
            terminate(run, ResearchState.FAILED, notifyTransport = true)
        }
        deliverOwnerSources(run)
        drain(run)
    }

    private fun deliverOwnerSources(run: Run) {
        if (!run.transportReady || !running(run)) return
        for (url in run.ownerSources.toList()) {
            if (!running(run)) return
            if (!permitted(run, url)) {
                run.ownerSources.remove(url)
                continue
            }
            val read = run.cached[url] ?: continue
            run.ownerSources.remove(url)
            if (read.source.status == ResearchSourceStatus.SKIPPED || !run.deliveredOwnerSources.add(url)) continue
            try { transport.sourceAdded(run.id, read) } catch (_: RuntimeException) {
                terminate(run, ResearchState.FAILED, notifyTransport = true)
                return
            }
        }
    }

    private fun drain(run: Run) {
        if (!running(run) || !run.startedTransport || run.pending != null || run.phase == ResearchPhase.WRITING) return
        val job = run.queued.values.firstOrNull() ?: return
        run.queued.remove(job.url)
        if (!permitted(run, job.url)) {
            run.ownerSources.remove(job.url)
            job.reply.complete(null)
            drain(run)
            return
        }
        run.pending = job
        run.lastSource = job.url
        run.pages += 1
        if (run.phase == ResearchPhase.PLANNING) run.phase = ResearchPhase.READING
        publish(run)
        if (run.pending !== job) return

        try {
            val tab = run.group?.open(job.url)
            if (run.pending !== job) {
                runCatching { tab?.close() }
                return
            }
            job.tab = tab
            val request = run.lookup.read(job.url)
            if (run.pending !== job) {
                request.cancel(false)
                return
            }
            job.request = request
            request.whenComplete { document, failure ->
                scheduler.dispatch { accept(run, job, document.takeIf { failure == null }) }
            }
        } catch (_: RuntimeException) {
            accept(run, job, null)
        }
    }

    private fun accept(run: Run, job: Load, document: ResearchDocument?) {
        if (run.pending !== job || !running(run)) return
        val result = if (document?.url == job.url && permitted(run, job.url)) ResearchSourceScreen.inspect(job.url, document, job.usedFor)
            else skipped(job.url)
        run.pending = null
        run.cached[job.url] = result
        checkPageLimit(run)
        runCatching { job.tab?.show(result.source, result.publicText) }
        publish(run)
        deliverOwnerSources(run)
        val currentRead = run.cached[job.url]?.takeIf { running(run) && permitted(run, job.url) }
        job.reply.complete(currentRead)
        drain(run)
    }

    private fun pause(run: Run, reason: ResearchPauseReason, notifyTransport: Boolean): Boolean {
        scheduler.requireCurrentThread()
        if (!inTime(run) || run.state == ResearchState.PAUSED) return false
        run.state = ResearchState.PAUSED
        run.transportReady = false
        run.pauseReason = reason
        val pending = run.pending
        if (pending != null) cancelLoad(run, pending)
        if (notifyTransport && run.startedTransport) runCatching { transport.pause(run.id) }
        publish(run)
        pending?.reply?.complete(null)
        return true
    }

    private fun cancelLoad(run: Run, load: Load) {
        run.pending = null
        run.cached[load.url] = skipped(load.url)
        run.ownerSources.remove(load.url)
        checkPageLimit(run)
        load.request?.cancel(false)
        runCatching { load.tab?.close() }
    }

    private fun checkPageLimit(run: Run) {
        if (run.pages == run.request.depth.pages && run.phase == ResearchPhase.READING) {
            run.phase = ResearchPhase.CHECKING
        }
    }

    private fun skipped(url: String) = ResearchSourceRead(
        ResearchSource(url, java.net.URI.create(url).host, status = ResearchSourceStatus.SKIPPED), null,
    )

    private fun advance(run: Run, phase: ResearchPhase): Boolean {
        scheduler.requireCurrentThread()
        if (!running(run) || phase < run.phase ||
            phase == ResearchPhase.WRITING && (run.pending != null || run.queued.isNotEmpty() || run.ownerSources.isNotEmpty())
        ) return false
        run.phase = phase
        publish(run)
        return true
    }

    private fun finish(run: Run, readerRef: String, citedUrls: List<String>): Boolean {
        scheduler.requireCurrentThread()
        if (!running(run) || run.pending != null || run.queued.isNotEmpty() || run.ownerSources.isNotEmpty()) return false
        val citations = reportCitations(run, readerRef, citedUrls) ?: return false
        run.phase = ResearchPhase.WRITING
        run.citedUrls = citations
        run.readerRef = readerRef
        return terminate(run, ResearchState.DONE, notifyTransport = false)
    }

    private fun reportCitations(run: Run, readerRef: String, citedUrls: List<String>): List<String>? {
        if (!REPORT_ID.matches(readerRef) || citedUrls.size > run.request.depth.pages) return null
        val citations = linkedSetOf<String>()
        for (url in citedUrls) {
            val canonical = sitePolicy.sourceUrl(url) ?: return null
            if (!permitted(run, canonical)) return null
            if (run.cached[canonical]?.source?.status != ResearchSourceStatus.READ) return null
            citations.add(canonical)
        }
        return citations.toList()
    }

    private fun terminate(run: Run, state: ResearchState, notifyTransport: Boolean): Boolean {
        scheduler.requireCurrentThread()
        if (current !== run || run.endedAt != null) return false
        run.state = state
        run.transportReady = false
        run.pauseReason = null
        run.endedAt = scheduler.nowMillis()
        run.timer?.close()
        run.timer = null
        val pending = run.pending
        val queued = run.queued.values.toList()
        run.queued.clear()
        run.ownerSources.clear()
        if (pending != null) cancelLoad(run, pending)
        if (state != ResearchState.DONE) closeGroup(run)
        // Keep source metadata for the card and release read text as soon as the run ends.
        run.cached.replaceAll { _, cached -> cached.copy(publicText = null) }
        if (notifyTransport && run.startedTransport) runCatching { transport.stop(run.id) }
        publish(run)
        pending?.reply?.complete(null)
        queued.forEach { it.reply.complete(null) }
        return true
    }

    private fun closeGroup(run: Run) {
        val previous = run.group
        run.group = null
        runCatching { previous?.close() }
    }

    private fun active(run: Run) = current === run && run.endedAt == null && !closed

    private fun inTime(run: Run): Boolean {
        if (!active(run)) return false
        if (elapsed(run) < run.duration) return true
        terminate(run, ResearchState.STOPPED, notifyTransport = true)
        return false
    }

    private fun running(run: Run): Boolean =
        inTime(run) && run.state == ResearchState.RUNNING && (!run.visible || watchPauseReason() == null)

    private fun watchPauseReason(): ResearchPauseReason? = when {
        watch.isLocked -> ResearchPauseReason.LOCKED
        watch.isBubble -> ResearchPauseReason.BUBBLE
        !watch.isForeground -> ResearchPauseReason.LEFT
        !watch.isWatching -> ResearchPauseReason.NOT_WATCHING
        else -> null
    }

    private fun elapsed(run: Run): Long = (run.endedAt ?: scheduler.nowMillis()) - run.startAt

    private fun scheduleTick(run: Run) {
        run.timer = scheduler.after(minOf(1_000L, (run.duration - elapsed(run)).coerceAtLeast(0))) {
            run.timer = null
            if (inTime(run)) {
                publish(run)
                if (active(run)) scheduleTick(run)
            }
        }
    }

    private fun snapshot(run: Run) = ResearchProgress(
        run.id, run.request, run.phase, run.state, run.pages, elapsed(run).coerceIn(0, run.duration),
        run.cached.values.map { it.source }, run.readerRef, run.pauseReason, run.citedUrls,
        run.pending?.url, run.lastSource,
    )

    private fun publish(run: Run) {
        if (current !== run) return
        val message = snapshot(run)
        val revision = ++version
        for (subscription in listeners.toList()) {
            if (version != revision) return
            if (subscription in listeners) runCatching { subscription.receive(message) }
        }
    }

    private fun noSource(): CompletableFuture<ResearchSourceRead?> = CompletableFuture.completedFuture(null)

    private companion object {
        val REPORT_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}

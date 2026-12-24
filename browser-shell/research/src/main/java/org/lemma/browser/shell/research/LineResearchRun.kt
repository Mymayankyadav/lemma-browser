// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import java.time.Instant
import java.util.UUID

/** A display record confirmed by the signed-in owner query. No page text, cookies or read grant. */
data class LineResearchPage(
    val id: UUID,
    val fetchedAt: Instant,
    val title: String,
    val address: String,
    val status: ResearchSourceStatus,
    val finding: ResearchFinding? = null,
)

/** The app owns both the originally chosen call and the current Personal document. */
interface LineResearchHost : AutoCloseable {
    val appName: String?
    fun current(): Boolean
    fun start(draft: Map<String, Any>, updates: LineResearchUpdates)
    fun pause(runId: String)
    fun resume(runId: String)
    fun stop(runId: String)
    fun add(runId: String, address: String): Boolean
    fun skip(runId: String, origin: String)
    fun open(address: String)
}

/** A separate destination from B38's public reader. There is no fetch operation in this interface. */
interface LineResearchUpdates {
    fun sources(runId: String, pages: List<LineResearchPage>): Boolean
    fun accept(snapshot: Map<*, *>): Boolean
}

internal class LineResearchRun(
    private val host: LineResearchHost,
    val request: ResearchRequest,
    private val changed: () -> Unit,
) : LineResearchUpdates {
    val id = UUID.randomUUID().toString()
    private val thread = Thread.currentThread()
    private val draft = ResearchContractAdapter.draft(id, request)
    private var started = false
    private var ended = false
    var state = ResearchState.PLANNED
        private set
    var phase = ResearchPhase.PLANNING
        private set
    var pagesUsed = 0
        private set
    var pages = emptyList<LineResearchPage>()
        private set
    val finished get() = state in setOf(ResearchState.DONE, ResearchState.STOPPED, ResearchState.FAILED)
    val shown get() = if (request.visibility == ResearchVisibility.VISIBLE || finished) pages else emptyList()

    private fun current() = Thread.currentThread() === thread && !ended && host.current()
    private fun active() = current() && started && !finished

    fun start(): Boolean {
        if (!current() || started || host.appName.isNullOrBlank() || request.seedUrl != null ||
            request.start != ResearchStart.LIVE || ResearchContractAdapter.decode(draft) == null) return false
        started = true
        host.start(draft, this)
        return true
    }

    override fun sources(runId: String, pages: List<LineResearchPage>): Boolean {
        if (!active() || runId != id || pages.size > request.depth.pages ||
            pages.distinctBy { it.id }.size != pages.size) return false
        // A poll replaces the snapshot, so a corrected finding cannot append a second line for its source.
        this.pages = pages.sortedWith(compareBy({ it.fetchedAt }, { it.id.toString() }))
        return true
    }

    override fun accept(snapshot: Map<*, *>): Boolean {
        if (!active()) return false
        val update = ResearchContractAdapter.decode(snapshot) ?: return false
        if (update.runId != id || update.depth != request.depth || update.visibility != request.visibility ||
            snapshot["question"] != request.question || snapshot["sub_questions"] != request.subQuestions ||
            (snapshot["sources"] as? List<*>)?.isEmpty() != true ||
            update.state == ResearchState.DONE && update.readerRef == null) return false
        val used = (snapshot["pages_used"] as? Number)?.toInt() ?: pagesUsed
        val next = update.phase ?: phase
        if (used != pagesUsed || next != phase || state != update.state || lastShown != shown) {
            state = update.state
            phase = next
            pagesUsed = used
            lastShown = shown
            changed()
        }
        return true
    }

    private var lastShown = emptyList<LineResearchPage>()

    fun pause() {
        if (active() && state != ResearchState.PAUSED) host.pause(id)
    }

    fun resume() {
        if (active() && state == ResearchState.PAUSED) host.resume(id)
    }

    fun stop() {
        if (active()) host.stop(id)
    }

    fun add(raw: String): Boolean {
        if (!active() || state != ResearchState.RUNNING) return false
        val address = ResearchSitePolicy.DEFAULT.sourceUrl(raw) ?: return false
        return host.add(id, address)
    }

    fun skip(page: LineResearchPage) {
        if (!active() || page !in shown || page.status == ResearchSourceStatus.QUARANTINED) return
        val address = ResearchSitePolicy.DEFAULT.sourceUrl(page.address) ?: return
        host.skip(id, sourceOrigin(address))
    }

    fun open(page: LineResearchPage) {
        if (!current() || page !in shown || page.status != ResearchSourceStatus.READ) return
        val address = ResearchSitePolicy.DEFAULT.sourceUrl(page.address) ?: return
        host.open(address)
    }

    fun retire() {
        ended = true
        pages = emptyList()
        lastShown = emptyList()
    }
}

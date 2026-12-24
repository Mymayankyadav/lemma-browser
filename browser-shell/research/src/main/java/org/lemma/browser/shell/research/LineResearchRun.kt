// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import java.net.URI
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
) {
    internal fun valid() = title.isNotBlank() && title.codePointCount(0, title.length) <= 500 &&
        address.length in 1..2048 && runCatching {
            val uri = URI(address)
            uri.scheme in setOf("https", "http") && uri.host != null && uri.userInfo == null &&
                uri.fragment == null && uri.port in -1..65535
        }.getOrDefault(false)
}

/** The app owns both the originally chosen call and the current Personal document. */
interface LineResearchHost : AutoCloseable {
    val appName: String?
    fun current(): Boolean
    fun joined(): Boolean
    /** The app supplies the report wait. An absent policy offers no early report action. */
    val reportWaitMillis: Long?
    fun report(runId: String, receipt: (Boolean) -> Unit)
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
    private var attempt = 0L
    enum class Report { NONE, ASKED, UNCONFIRMED, LATE }
    var report = Report.NONE
        private set
    val connected get() = current() && host.joined()
    val reportWait get() = host.reportWaitMillis?.takeIf { it == RESEARCH_REPORT_WAIT_MILLIS }
    val awaitingReport get() = report == Report.ASKED || report == Report.UNCONFIRMED
    val reading get() = state == ResearchState.RUNNING &&
        (phase == ResearchPhase.READING || phase == ResearchPhase.CHECKING)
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
        if (!connected || started || host.appName.isNullOrBlank() || request.seedUrl != null ||
            request.start != ResearchStart.LIVE || ResearchContractAdapter.decode(draft) == null) return false
        started = true
        host.start(draft, this)
        return true
    }

    override fun sources(runId: String, pages: List<LineResearchPage>): Boolean {
        if (!active() || runId != id || pages.size > request.depth.pages ||
            pages.any { !it.valid() } || pages.distinctBy { it.id }.size != pages.size) return false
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
            if (phase == ResearchPhase.WRITING || finished) report = Report.NONE
            pagesUsed = used
            lastShown = shown
            changed()
        }
        return true
    }

    private var lastShown = emptyList<LineResearchPage>()

    /** Only a tap can enqueue this request. A receipt can never establish Writing. */
    fun requestReport(afterWait: (millis: Long, elapsed: () -> Unit) -> Unit) {
        val waitMillis = reportWait ?: return
        if (!active() || !connected || !reading || awaitingReport) return
        val ticket = ++attempt
        report = Report.ASKED
        afterWait(waitMillis) {
            if (ticket == attempt && active() && awaitingReport) {
                report = Report.LATE
                changed()
            }
        }
        changed()
        host.report(id) { accepted ->
            if (!accepted && ticket == attempt && active() && awaitingReport) {
                report = Report.UNCONFIRMED
                changed()
            }
        }
    }

    fun pause() {
        if (active() && state != ResearchState.PAUSED) host.pause(id)
    }

    fun resume() {
        if (active() && connected && state == ResearchState.PAUSED) host.resume(id)
    }

    fun stop() {
        if (active()) host.stop(id)
    }

    fun add(raw: String): Boolean {
        if (!active() || !connected || state != ResearchState.RUNNING) return false
        val address = ResearchSitePolicy.DEFAULT.sourceUrl(raw) ?: return false
        return host.add(id, address)
    }

    fun skip(page: LineResearchPage) {
        if (!active() || !connected || page !in shown || page.status == ResearchSourceStatus.QUARANTINED) return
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

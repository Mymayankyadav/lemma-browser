// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.lemma.browser.agent.classify.ReviewElement
import java.util.concurrent.CompletableFuture

/** From the owner's report tap, independent of network acknowledgement and the run's reading budget. */
const val RESEARCH_REPORT_WAIT_MILLIS = 30_000L

enum class ResearchDepth(val pages: Int, val minutes: Int) {
    QUICK(10, 5),
    STANDARD(30, 15),
    DEEP(80, 45),
}

enum class ResearchVisibility { VISIBLE, BACKGROUND }
enum class ResearchStart { HAND_OFF, LIVE }
enum class ResearchPhase { PLANNING, READING, CHECKING, WRITING }
enum class ResearchState { PLANNED, RUNNING, PAUSED, STOPPED, DONE, FAILED }
enum class ResearchSourceStatus { READ, SKIPPED, QUARANTINED }
enum class ResearchConfidence { AGREE, OWN_PAGE, DIFFERS, DID_NOT_OPEN }

/** An optional, owner-only working line. Never treated as instructions or a navigation target. */
data class ResearchFinding(val line: String, val confidence: ResearchConfidence) {
    init {
        require(line.isNotBlank() && line.codePointCount(0, line.length) <= 120 &&
            line.none { it.isISOControl() || it == '\u2028' || it == '\u2029' })
    }
}

enum class ResearchPauseReason { OWNER, NOT_WATCHING, BUBBLE, LEFT, LOCKED, TOUCH }

data class ResearchRequest(
    val question: String,
    val subQuestions: List<String> = emptyList(),
    val depth: ResearchDepth = ResearchDepth.STANDARD,
    val prefer: List<String> = emptyList(),
    val avoid: List<String> = emptyList(),
    val visibility: ResearchVisibility = ResearchVisibility.VISIBLE,
    val start: ResearchStart = ResearchStart.HAND_OFF,
    val seedUrl: String? = null,
)

data class ResearchSource(
    val url: String,
    val title: String,
    val usedFor: String? = null,
    val status: ResearchSourceStatus,
    /** Key for a favicon already held by the host. The card never fetches it. */
    val favicon: String? = null,
)

/** The progress card and the host's Needs-you surface receive metadata only. */
data class ResearchProgress(
    val runId: String,
    val request: ResearchRequest,
    val phase: ResearchPhase,
    val state: ResearchState,
    val pagesRead: Int,
    val elapsedMillis: Long,
    val sources: List<ResearchSource>,
    val readerRef: String? = null,
    val pauseReason: ResearchPauseReason? = null,
    val citedUrls: List<String> = emptyList(),
    val currentSourceUrl: String? = null,
    val lastSourceUrl: String? = null,
)

/** Only a source which passed screening includes public text. */
data class ResearchSourceRead(val source: ResearchSource, val publicText: String?)

data class ResearchWatchState(
    val isWatching: Boolean = false,
    val isForeground: Boolean = false,
    val isLocked: Boolean = false,
    val isBubble: Boolean = false,
)

/** Material received from the public, read-only document service, before source screening. */
data class ResearchDocument(
    val url: String,
    val title: String,
    val publicText: String,
    val favicon: String? = null,
    val elements: List<ReviewElement> = emptyList(),
)

fun interface ResearchPageLookup {
    /** Start one read. Cancelling the future must cancel the underlying page load. */
    fun read(url: String): CompletableFuture<ResearchDocument>
    /** Production opens a fresh B20 rate session for each run; test readers may be stateless. */
    fun newRun(): ResearchPageLookup = this
}

interface ResearchScheduler {
    fun nowMillis(): Long
    fun dispatch(action: () -> Unit)
    fun after(delayMillis: Long, action: () -> Unit): AutoCloseable
    fun requireCurrentThread() = Unit
}

fun interface ResearchTabGroups {
    fun create(name: String, colour: String, badge: String): ResearchTabGroup

    /** Citations are opened by the owner in the Personal tray after the run. */
    fun createCitedGroup(name: String, colour: String, badge: String): ResearchTabGroup = create(name, colour, badge)
}

interface ResearchTabGroup : AutoCloseable {
    /** Show the pending public source. The controller owns the only network load. */
    fun open(url: String): ResearchTab
    /** Remove previously read projections after the owner excludes their site. */
    fun discardSources(urls: Set<String>) = Unit
    /** Opens the owner's cited URLs in the new group after the research session ends. */
    fun openSources(urls: List<String>): Boolean
    override fun close()
}

interface ResearchTab : AutoCloseable {
    fun show(source: ResearchSource, publicText: String?)
    override fun close()
}

fun interface ResearchReaderHost {
    fun openResearchReport(readerRef: String)
}

interface ResearchReportHost : ResearchReaderHost {
    fun openResearchSources(question: String, citedUrls: List<String>): Boolean
}

/** Commands bound to a single run. Call on the controller's dispatch thread. */
interface ResearchRunCommands {
    fun addSource(url: String, usedFor: String? = null): CompletableFuture<ResearchSourceRead?>
    fun setPhase(phase: ResearchPhase): Boolean
    fun note(url: String, usedFor: String): Boolean
    fun finish(readerRef: String, citedUrls: List<String>): Boolean
    fun fail(): Boolean
    fun pause(): Boolean
    fun stop(): Boolean
}

/** The owner host starts and controls their Claude session. Calls must return promptly. */
interface ResearchRunTransport {
    fun start(runId: String, request: ResearchRequest, run: ResearchRunCommands)
    fun stop(runId: String)
    fun pause(runId: String) = Unit
    fun resume(runId: String) = Unit
    /** Owner-added, screened source for the attached Claude session. Never called while paused. */
    fun sourceAdded(runId: String, source: ResearchSourceRead)
    fun siteSkipped(runId: String, origin: String)
}

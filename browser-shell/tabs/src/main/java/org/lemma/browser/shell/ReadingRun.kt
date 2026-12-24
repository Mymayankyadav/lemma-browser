// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.LocalDate
import org.lemma.browser.shell.pagetools.PageFact

internal data class ReadingTarget(
    val handle: String, val address: String, val title: String, val personal: Boolean, val document: Long? = null,
)

/** Progress events for a single temporary session. Navigation is checked separately. */
internal class ReadingProgress(target: String, private val permitted: (String) -> Boolean) {
    private var initial = true
    var address = target
        private set
    var started = false
        private set
    var loaded = false
        private set

    fun start(url: String): Boolean {
        // Gecko announces about:blank when enabling progress. Leave started false through its stop.
        val first = initial
        initial = false
        if (first && url == "about:blank") return permitted(address)
        if (!permitted(url) || loaded) return false
        address = url
        started = true
        return true
    }

    fun stop(success: Boolean): Boolean {
        if (!started) return true
        if (!success || !permitted(address)) return false
        loaded = true
        return true
    }
}

internal data class ReadQuestion(
    val what: String = "date", val word: String? = null, val changedOnly: Boolean = true,
    val until: String = "all", val ifMissing: String = "skip", val afterwards: String = "close",
) {
    fun valid(): Boolean = what in setOf("date", "price", "word", "changes") &&
        ifMissing in setOf("skip", "stop") && until in setOf("all", "changed") &&
        afterwards in setOf("close", "keep") && if (what == "word") {
            word != null && word.isNotBlank() && word.codePointCount(0, word.length) <= 64 && !word.any(Char::isISOControl)
        } else word == null
}

internal class LastFact(val value: String?, val signature: ByteArray?)
internal class PageFinding(
    val page: ReadingTarget, val state: String, val value: String? = null, val last: LastFact? = null,
    val signature: ByteArray? = null,
) {
    fun output(changesOnly: Boolean) = value.takeUnless { changesOnly && state == "unchanged" }
}

/** No DOM, session or web address is returned to a routine. The host owns the transient session. */
internal class ReadingRun(
    private val pages: List<ReadingTarget>,
    private val question: ReadQuestion,
    private val previous: Map<String, LastFact>,
    private val today: LocalDate,
    private val clock: () -> Long,
    private val sameGroup: () -> Boolean,
    private val watching: () -> Boolean,
    private val open: (ReadingTarget, (String?, Boolean) -> Unit) -> AutoCloseable,
    private val changed: () -> Unit,
    private val done: (List<PageFinding>?, Boolean) -> Unit,
) : AutoCloseable {
    private var started = false
    private var closed = false
    private var ticket: Any? = null
    private var active: AutoCloseable? = null
    private var deadline = 0L
    private var away: Long? = null
    private val rows = mutableListOf<PageFinding>()
    val found: List<PageFinding> get() = rows
    val paused get() = away != null

    fun start(): Boolean {
        if (closed || started || !question.valid() || pages.size !in 1..5 ||
            pages.any { !it.personal || it.handle.isBlank() } || pages.distinctBy { it.handle }.size != pages.size ||
            !watching() || !sameGroup()) return false
        started = true
        tick()
        return true
    }

    /** The UI checks again on focus loss and before each page, timeout and reply. */
    fun tick() {
        if (!started || closed) return
        val now = clock()
        if (away?.let { now - it >= AWAY_MS } == true) return finish(true)
        if (!watching()) return leave(now)
        if (!sameGroup()) return stop()
        if (away != null) { away = null; changed() }
        if (ticket != null) {
            if (now >= deadline) accept(null, false)
            return
        }
        if (rows.size == pages.size) return finish(false)
        val page = pages[rows.size]
        val key = Any()
        ticket = key
        deadline = now + PAGE_MS
        val session = try {
            open(page) { words, signIn ->
                if (ticket === key && !closed) {
                    when {
                        !watching() -> leave(clock())
                        !sameGroup() -> stop()
                        clock() >= deadline -> accept(null, false)
                        else -> accept(words, signIn)
                    }
                }
            }
        } catch (_: Exception) {
            if (ticket === key) accept(null, false)
            return
        }
        if (ticket === key) active = session else session.close()
    }

    private fun leave(now: Long) {
        if (away != null) return
        away = now
        drop()
        changed()
    }

    private fun drop() {
        ticket = null
        val session = active
        active = null
        session?.close()
    }

    private fun accept(words: String?, signIn: Boolean) {
        drop()
        val page = pages[rows.size]
        val before = previous[page.address]
        val finding = when {
            signIn -> PageFinding(page, "sign_in")
            words == null -> PageFinding(page, "unopened")
            question.what == "changes" -> {
                val after = PageFact.signature(words)
                val state = when {
                    before?.signature == null -> "found"
                    PageFact.changed(before.signature, after) -> "changed"
                    else -> "unchanged"
                }
                PageFinding(page, state, state, before, after)
            }
            else -> {
                val fact = PageFact.value(words, question.what, question.word, today)
                val state = when {
                    fact == null -> "missing"
                    before?.value == null -> "found"
                    fact != before.value -> "changed"
                    else -> "unchanged"
                }
                PageFinding(page, state, fact, before)
            }
        }
        rows += finding
        changed()
        if (finding.state == "changed" && question.until == "changed" ||
            finding.value == null && question.ifMissing == "stop" || rows.size == pages.size) finish(false)
        // The next lifecycle tick starts at most one page. Never issue another request from a reply.
    }

    private fun finish(timeout: Boolean) {
        if (closed) return
        close()
        done(rows + pages.drop(rows.size).map { PageFinding(it, "skipped") }, timeout)
    }

    fun stop() {
        if (closed) return
        close()
        done(null, false)
    }

    override fun close() {
        closed = true
        drop()
    }

    companion object {
        const val PAGE_MS = 15_000L
        const val AWAY_MS = 600_000L
    }
}

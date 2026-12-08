// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import java.util.Locale
import java.util.concurrent.CompletableFuture

/** Host binding for the owner's Claude session. Calls must return without waiting for the chat. */
interface ResearchContractHost {
    fun start(mode: ResearchStart, seedUrl: String?, run: Map<String, Any>, updates: ResearchContractUpdates)
    fun pause(runId: String)
    fun resume(runId: String)
    fun stop(runId: String)
    fun sourceAdded(runId: String, source: ResearchSourceRead)
    fun siteSkipped(runId: String, origin: String)
}

/** Deliver callbacks for this run on the browser controller thread that called [ResearchContractHost.start]. */
interface ResearchContractUpdates {
    fun accept(snapshot: Map<*, *>): Boolean
    fun addSource(url: String, usedFor: String? = null): CompletableFuture<ResearchSourceRead?>
    fun setPhase(phase: ResearchPhase): Boolean
    fun note(url: String, usedFor: String): Boolean
}

data class ResearchContractRun(
    val runId: String,
    val depth: ResearchDepth,
    val visibility: ResearchVisibility,
    val state: ResearchState,
    val readerRef: String?,
    val citedUrls: List<String>,
)

/** The OS-L47 research-run boundary. Host metadata and browser-only state stay out of the contract. */
class ResearchContractAdapter(private val host: ResearchContractHost) : ResearchRunTransport {
    override fun start(runId: String, request: ResearchRequest, run: ResearchRunCommands) {
        val snapshot = mapOf(
            "run_id" to runId,
            "question" to request.question,
            "sub_questions" to request.subQuestions,
            "depth" to request.depth.wireName,
            "budget" to mapOf("pages" to request.depth.pages, "minutes" to request.depth.minutes),
            "prefer" to request.prefer,
            "avoid" to request.avoid,
            "visible" to (request.visibility == ResearchVisibility.VISIBLE),
            "state" to ResearchState.PLANNED.wireName,
            "sources" to emptyList<Any>(),
        )
        if (decode(snapshot) == null) {
            run.fail()
            return
        }
        val controllerThread = Thread.currentThread()
        host.start(request.start, request.seedUrl, snapshot, object : ResearchContractUpdates {
            private fun onControllerThread() = Thread.currentThread() === controllerThread

            override fun accept(snapshot: Map<*, *>): Boolean {
                if (!onControllerThread()) return false
                val update = decode(snapshot) ?: return false
                if (update.runId != runId || update.depth != request.depth || update.visibility != request.visibility) {
                    return false
                }
                return when (update.state) {
                    ResearchState.PLANNED, ResearchState.RUNNING -> true
                    ResearchState.PAUSED -> run.pause()
                    ResearchState.STOPPED -> run.stop()
                    ResearchState.DONE -> {
                        val reference = update.readerRef ?: return false
                        // The controller verifies these candidates against its own approved read cache.
                        run.finish(reference, update.citedUrls)
                    }
                    ResearchState.FAILED -> run.fail()
                }
            }

            override fun addSource(url: String, usedFor: String?): CompletableFuture<ResearchSourceRead?> =
                if (onControllerThread()) run.addSource(url, usedFor) else CompletableFuture.completedFuture(null)

            override fun setPhase(phase: ResearchPhase) = onControllerThread() && run.setPhase(phase)

            override fun note(url: String, usedFor: String) = onControllerThread() && run.note(url, usedFor)
        })
    }

    override fun pause(runId: String) = host.pause(runId)

    override fun resume(runId: String) = host.resume(runId)

    override fun stop(runId: String) = host.stop(runId)

    override fun sourceAdded(runId: String, source: ResearchSourceRead) = host.sourceAdded(runId,
        if (source.source.status == ResearchSourceStatus.READ) source else source.copy(publicText = null))

    override fun siteSkipped(runId: String, origin: String) = host.siteSkipped(runId, origin)

    companion object {
        private val id = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val origin = Regex(
            "https?://(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" +
                "[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?(?::[0-9]{1,5})?",
        )
        // ECMAScript whitespace for the URL pattern in the JSON schema.
        private const val whitespace = "\\x09-\\x0D\\x20\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029" +
            "\\u202F\\u205F\\u3000\\uFEFF"
        private val sourceUrl = Regex("https?://[^$whitespace/?#@]+(?:[/?][^$whitespace#]*)?")
        private val fragment = Regex("#:~:text=(?:[A-Za-z0-9_.~]|%[0-9A-Fa-f]{2})++")
        private val runFields = setOf(
            "run_id", "question", "sub_questions", "depth", "budget", "prefer", "avoid", "visible", "state", "sources",
        )
        private val sourceFields = setOf("url", "title", "used_for", "status", "quotes")

        /** Accepts an already parsed JSON object from the owner-chat transport. */
        fun decode(snapshot: Map<*, *>): ResearchContractRun? = try {
            val hasReport = snapshot.containsKey("report")
            require(snapshot.keys == if (hasReport) runFields + "report" else runFields)
            val runId = snapshot.text("run_id", 36, 36, id)
            snapshot.text("question", 1, 1000)
            snapshot.items("sub_questions", 6).forEach { checkText(it, 1, 300) }
            val depth = snapshot.enum<ResearchDepth>("depth")
            val budget = snapshot.record("budget", "pages", "minutes")
            require(budget.numberMatches("pages", depth.pages) && budget.numberMatches("minutes", depth.minutes))
            snapshot.items("prefer", 20).forEach { checkText(it, 1, 267, origin) }
            snapshot.items("avoid", 20).forEach { checkText(it, 1, 267, origin) }
            val visible = snapshot["visible"] as? Boolean ?: invalidContract()
            val state = snapshot.enum<ResearchState>("state")
            val citations = linkedSetOf<String>()
            val excluded = mutableSetOf<String>()
            snapshot.items("sources", 80).forEach { value ->
                val source = value as? Map<*, *> ?: invalidContract()
                require(source.keys == sourceFields)
                val url = source.text("url", 1, 2048, sourceUrl)
                source.text("title", 1, 500)
                source.text("used_for", 0, 120)
                val status = source.enum<ResearchSourceStatus>("status")
                val quotes = source.items("quotes", if (status == ResearchSourceStatus.READ) 8 else 0)
                quotes.forEach { item ->
                    val quote = item as? Map<*, *> ?: invalidContract()
                    require(quote.keys == setOf("text", "fragment"))
                    quote.text("text", 1, 500)
                    quote.text("fragment", 1, 6100, fragment)
                }
                if (quotes.isNotEmpty()) citations.add(url)
                if (status != ResearchSourceStatus.READ) excluded.add(url)
            }
            val readerRef = if (hasReport) {
                val report = snapshot.record("report", "reader_ref", "format")
                require(report["format"] == "markdown")
                report.text("reader_ref", 36, 36, id)
            } else {
                null
            }
            require(citations.none(excluded::contains)) { "A cited source also has an excluded status" }
            ResearchContractRun(
                runId, depth, if (visible) ResearchVisibility.VISIBLE else ResearchVisibility.BACKGROUND,
                state, readerRef, citations.toList(),
            )
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun Map<*, *>.record(key: String, vararg fields: String): Map<*, *> {
            val value = this[key] as? Map<*, *> ?: invalidContract()
            require(value.keys == fields.toSet())
            return value
        }

        private fun Map<*, *>.items(key: String, max: Int): List<*> {
            val value = this[key] as? List<*> ?: invalidContract()
            require(value.size <= max)
            return value
        }

        private fun Map<*, *>.text(key: String, min: Int, max: Int, pattern: Regex? = null): String =
            checkText(this[key], min, max, pattern)

        private fun checkText(value: Any?, min: Int, max: Int, pattern: Regex? = null): String {
            val text = value as? String ?: invalidContract()
            require(Character.codePointCount(text, 0, text.length) in min..max)
            require(pattern == null || pattern.matches(text))
            return text
        }

        private fun Map<*, *>.numberMatches(key: String, expected: Int): Boolean {
            val value = this[key] as? Number ?: return false
            return value.toString().toBigDecimalOrNull()?.compareTo(expected.toBigDecimal()) == 0
        }

        private inline fun <reified T : Enum<T>> Map<*, *>.enum(key: String): T =
            enumValues<T>().firstOrNull { it.wireName == this[key] } ?: invalidContract()

        private fun invalidContract(): Nothing = throw IllegalArgumentException("Invalid research-run")

        private val Enum<*>.wireName: String get() = name.lowercase(Locale.ROOT)
    }
}

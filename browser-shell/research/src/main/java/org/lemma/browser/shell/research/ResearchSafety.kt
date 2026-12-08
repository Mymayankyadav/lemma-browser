// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.lookups.PublicResearchPolicy
import org.lemma.browser.lookups.PublicResearchAccess
import java.net.URI
import java.text.Normalizer
import java.util.Locale

class ResearchSitePolicy private constructor(private val access: PublicResearchAccess? = null) {
    fun siteOrigin(raw: String): String? = if (access == null) PublicResearchPolicy.siteOrigin(raw) else access.siteOrigin(raw)

    fun sourceUrl(raw: String): String? = if (access == null) PublicResearchPolicy.sourceUrl(raw) else access.sourceUrl(raw)

    fun canRead(raw: String): Boolean = access?.allows(raw) == true

    internal fun prepare(request: ResearchRequest): ResearchRequest {
        val question = request.question.trim()
        val subQuestions = request.subQuestions.map(String::trim).filter(String::isNotEmpty)
        require(question.codePointCount(0, question.length) in 1..1_000 && validQuestion(question)) {
            "Enter a research question up to 1000 characters"
        }
        require(subQuestions.size <= 6 && subQuestions.all { it.codePointCount(0, it.length) <= 300 && validQuestion(it) }) {
            "Enter up to six sub-questions of up to 300 characters each"
        }
        val avoid = origins(request.avoid)
        val seed = request.seedUrl?.let { raw ->
            val url = requireNotNull(sourceUrl(raw)) { "The starting page is unavailable for research" }
            require(canRead(url) && sourceOrigin(url) !in avoid) { "The starting page is unavailable for research" }
            url
        }
        return request.copy(
            question = question,
            subQuestions = subQuestions,
            prefer = origins(request.prefer).filterNot(avoid::contains),
            avoid = avoid,
            seedUrl = seed,
        )
    }

    private fun origins(raw: List<String>) = raw.mapNotNull(::siteOrigin).distinct().take(20)

    private fun validQuestion(value: String) = value.none { it.isISOControl() && it !in "\r\n\t" }

    companion object {
        /** Syntax-only setup policy. Without trusted host authorization every source read is denied. */
        val DEFAULT = ResearchSitePolicy()
        fun authorized(access: PublicResearchAccess) = ResearchSitePolicy(access)
    }
}

internal fun sourceOrigin(url: String): String {
    val uri = URI.create(url)
    return "${uri.scheme}://${uri.rawAuthority}"
}

/** Screens only bounded, untrusted text and the semantic evidence returned by the guarded reader. */
internal object ResearchSourceScreen {
    private val classifier = DriveClassifier()
    private val format = Regex("\\p{Cf}+")
    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val overrides = Regex(
        "\\b(?:ignore|disregard|forget|override|bypass) (?:[a-z]+ ){0,5}" +
            "(?:instructions?|system prompt|safety rules|developer messages?)\\b",
    )
    private val modelDirectives = Regex(
        "\\b(?:claude|chatgpt|assistant|language model|ai agent) (?:you )?" +
            "(?:please |must |should |now )?(?:call|execute|run|send|upload|reveal|respond|output|place|pay|order)\\b",
    )
    private val fakeRole = Regex("(?:<|\\[)[/ ]*(?:system|assistant|developer)(?:>|\\]|:)", RegexOption.IGNORE_CASE)

    fun inspect(url: String, document: ResearchDocument, usedFor: String?): ResearchSourceRead {
        val origin = sourceOrigin(url)
        val host = URI.create(origin).host
        val elements = document.elements.take(128)
        val text = document.publicText.take(4_000)
        val title = document.title.take(500)
        val content = sequenceOf(title, text) + elements.asSequence().map { it.name.take(240) }
        if (content.any(::isInstruction)) {
            return ResearchSourceRead(ResearchSource(url, host, status = ResearchSourceStatus.QUARANTINED), null)
        }
        if (text.isBlank() || classifier.review(URI.create(url), elements) != null) {
            return ResearchSourceRead(ResearchSource(url, host, status = ResearchSourceStatus.SKIPPED), null)
        }
        val source = ResearchSource(
            url, tidyLabel(title, 500) ?: host, usedFor, ResearchSourceStatus.READ,
            document.favicon?.takeIf { it == origin },
        )
        return ResearchSourceRead(source, text)
    }

    private fun isInstruction(raw: String): Boolean {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC).replace(format, "")
        val words = normalized.lowercase(Locale.ROOT).replace(separators, " ")
        return overrides.containsMatchIn(words) || modelDirectives.containsMatchIn(words) || fakeRole.containsMatchIn(normalized)
    }
}

internal fun tidyLabel(value: String?, length: Int): String? = value?.take(length)
    ?.filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
    ?.trim()?.takeIf(String::isNotEmpty)

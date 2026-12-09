// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

internal class ResearchSetupDraft(seed: ResearchSetupSeed, private val sites: ResearchSitePolicy) {
    enum class SiteList { PREFER, AVOID }
    enum class AddSite { ADDED, UNAVAILABLE, DUPLICATE, CONFLICT, FULL }

    private val prefer = linkedSetOf<String>()
    private val avoid = linkedSetOf<String>()
    val question = seed.question.trim().limitResearchCharacters(QUESTION_LIMIT)
    val sourceUrl = seed.sourceUrl?.let(sites::sourceUrl)?.takeIf(sites::canRead)

    fun sourceAvailable(): Boolean = sourceUrl == null || sites.canRead(sourceUrl) && sourceOrigin(sourceUrl) !in avoid

    fun entries(list: SiteList): List<String> = mutableEntries(list).toList()

    fun add(list: SiteList, raw: String): AddSite {
        val origin = sites.siteOrigin(raw)?.takeIf { it.length <= ORIGIN_LIMIT } ?: return AddSite.UNAVAILABLE
        val destination = mutableEntries(list)
        if (origin in destination) return AddSite.DUPLICATE
        val other = if (list == SiteList.PREFER) avoid else prefer
        if (origin in other) return AddSite.CONFLICT
        if (destination.size == SITE_LIMIT) return AddSite.FULL
        destination.add(origin)
        return AddSite.ADDED
    }

    fun remove(list: SiteList, origin: String) {
        mutableEntries(list).remove(origin)
    }

    fun request(
        question: String,
        subQuestions: List<String>,
        depth: ResearchDepth,
        visibility: ResearchVisibility,
        transport: ResearchStart,
    ): ResearchRequest? {
        if (!sourceAvailable()) return null
        val trimmed = question.trim().takeIf(String::isNotEmpty) ?: return null
        return ResearchRequest(
            question = trimmed.limitResearchCharacters(QUESTION_LIMIT),
            subQuestions = limitSuggestions(subQuestions),
            depth = depth,
            prefer = prefer.toList(),
            avoid = avoid.toList(),
            visibility = visibility,
            start = transport,
            seedUrl = sourceUrl,
        )
    }

    private fun mutableEntries(list: SiteList) = if (list == SiteList.PREFER) prefer else avoid

    companion object {
        const val QUESTION_LIMIT = 1_000
        const val SUB_QUESTION_LIMIT = 300
        const val SITE_LIMIT = 20
        private const val ORIGIN_LIMIT = 267
        private const val MIN_SUGGESTIONS = 3
        private const val MAX_SUGGESTIONS = 6

        fun claudeSuggestions(result: List<String>?): List<String> =
            limitSuggestions(result.orEmpty()).takeIf { it.size >= MIN_SUGGESTIONS }.orEmpty()

        private fun limitSuggestions(values: List<String>): List<String> = values.asSequence()
            .map { it.trim().limitResearchCharacters(SUB_QUESTION_LIMIT) }
            .filter(String::isNotEmpty)
            .distinct()
            .take(MAX_SUGGESTIONS)
            .toList()
    }
}

private fun String.limitResearchCharacters(limit: Int): String =
    if (Character.codePointCount(this, 0, length) <= limit) this
    else substring(0, Character.offsetByCodePoints(this, 0, limit))

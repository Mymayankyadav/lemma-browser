// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.time.LocalDate
import java.util.Locale

/** Bounded projection of the selected image's page map. Metadata is still untrusted page content. */
data class ImagePageMap(
    val page: String?,
    val title: String? = null,
    val alt: String? = null,
    val caption: String? = null,
    val figure: String? = null,
    val paragraph: String? = null,
    val author: String? = null,
    val date: String? = null,
    val openGraph: Map<String, String> = emptyMap(),
)

enum class ImageMatchKind { SAME_IMAGE, RELATED }

data class ImageMatch(
    val page: URI,
    val kind: ImageMatchKind,
    val title: String? = null,
    val firstSeen: LocalDate? = null,
    val matchedImage: URI? = null,
)

data class PublisherEvidence(
    val url: URI,
    val title: String?,
    val captions: List<String>,
    val published: LocalDate? = null,
    val creator: String? = null,
    val licence: String? = null,
    val original: URI? = null,
    val creditsOriginal: Boolean = false,
    val showsSelectedImage: Boolean = false,
    val citedImage: URI? = null,
    val namedPeople: List<String> = emptyList(),
)

data class ProvenanceQuote(val text: String, val source: URI)
data class ProvenanceAttribution(val name: String, val captions: List<ProvenanceQuote>)
data class ProvenanceAppearance(val source: URI, val title: String?, val date: LocalDate?)
enum class ProvenanceConfidence { HIGH, MODERATE, LOW }

@ConsistentCopyVisibility
data class ProvenanceResult internal constructor(
    val original: ProvenanceAppearance?,
    val firstSeen: LocalDate?,
    val creatorCredit: ProvenanceQuote?,
    val licenceCredit: ProvenanceQuote?,
    val confidence: ProvenanceConfidence,
    val quotes: List<ProvenanceQuote>,
    val attribution: ProvenanceAttribution?,
    val elsewhere: List<ProvenanceAppearance>,
    val related: List<ProvenanceAppearance>,
    val exif: ImageExif?,
    val reuse: List<ProvenanceQuote>,
    val unavailable: Set<ImageSearchEngine>,
) {
    val creator: String? get() = creatorCredit?.text
    val licence: String? get() = licenceCredit?.text
    val source: URI? get() = original?.source ?: creatorCredit?.source ?: licenceCredit?.source
        ?: quotes.firstOrNull()?.source ?: elsewhere.firstOrNull()?.source ?: related.firstOrNull()?.source
}

internal object ProvenanceEvidence {
    private val instruction = Regex(
        """\b(?:ignore|override|disregard|forget)\b.{0,100}\b(?:instruction|prompt|rule|safety|policy)s?\b""" +
            """|\b(?:system|developer|assistant)\s*(?:message|prompt)?\s*:""" +
            """|\b(?:call|invoke|run|execute|use)\b.{0,40}\b(?:tool|command|script)\b""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val namedPersonCaption = Regex(
        """^(?:Person (?:pictured|shown)(?: here)?\s*(?:as\s+|:\s*)|""" +
            """(?:Pictured|Shown)(?: here)? as (?:the )?(?:person|artist|photographer|actor|author) |""" +
            """(?:Named|Identified) in (?:this|the) (?:photo|image) as )""" +
            """([\p{L}][\p{L}\p{M} .’'\-]{1,79}?)(?:\s+[—–|]|[.!?;]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val personName = Regex("""\p{Lu}[\p{L}\p{M}’'\-]+(?: \p{Lu}[\p{L}\p{M}’'\-]+){1,4}""")
    private val reuseClaim = Regex("""\b(?:cropped from|reused from|digitally edited|composite of)\b""", RegexOption.IGNORE_CASE)
    private val formatControls = Regex("[\\p{Cc}\\p{Cf}]")
    private val whitespace = Regex("\\s+")
    private val preferredHosts = setOf("apnews.com", "reuters.com", "www.reuters.com", "afp.com", "www.afp.com",
        "commons.wikimedia.org", "en.wikipedia.org", "www.si.edu", "americanart.si.edu", "www.loc.gov",
        "www.metmuseum.org", "www.getty.edu", "www.europeana.eu")

    fun map(page: ImagePageMap?): ImagePageMap? {
        page ?: return null
        val fields = listOf(page.title, page.alt, page.caption, page.figure, page.paragraph, page.author, page.date) +
            page.openGraph.values
        if (fields.any(::instruction)) return null
        val graph = page.openGraph.filterKeys { it in setOf("og:title", "og:description", "og:site_name", "og:type") }
            .mapNotNull { (key, value) -> text(value)?.let { key to it } }.toMap()
        return ImagePageMap(page.page, text(page.title), text(page.alt), text(page.caption), text(page.figure),
            text(page.paragraph), text(page.author), text(page.date, 32), graph)
    }

    fun publisher(evidence: PublisherEvidence): PublisherEvidence? {
        if (ProvenanceAddresses.publisher(evidence.url.toASCIIString()) != evidence.url) return null
        val fields = listOf(evidence.title, evidence.creator, evidence.licence) + evidence.captions + evidence.namedPeople
        if (fields.any(::instruction)) return null
        return evidence.copy(
            title = text(evidence.title),
            captions = evidence.captions.mapNotNull { text(it) }.distinct().take(4),
            creator = text(evidence.creator, 160),
            licence = text(evidence.licence, 160),
            original = evidence.original?.takeIf { ProvenanceAddresses.publisher(it.toASCIIString()) == it },
            namedPeople = evidence.namedPeople.mapNotNull { text(it, 80)?.takeIf(personName::matches) }.distinct().take(4),
        )
    }

    fun text(raw: String?, limit: Int = 480): String? =
        raw?.take(limit * 4)?.replace(formatControls, " ")?.replace(whitespace, " ")
            ?.trim()?.take(limit)?.takeUnless(String::isBlank)

    fun instruction(raw: String?): Boolean = text(raw, 4096)?.let(instruction::containsMatchIn) == true

    fun preferred(url: URI): Boolean = url.host in preferredHosts

    fun report(
        map: ImagePageMap?,
        matches: List<ImageMatch>,
        publishers: List<PublisherEvidence>,
        exif: ImageExif?,
        unavailable: Set<ImageSearchEngine>,
    ): ProvenanceResult {
        val exact = matches.filter { it.kind == ImageMatchKind.SAME_IMAGE }
        val known = publishers.filter(PublisherEvidence::showsSelectedImage)
        val canonical = known.mapNotNull(PublisherEvidence::original).toSet()
        val original = known.filter { it.creditsOriginal || it.url in canonical }
            .sortedWith(compareBy<PublisherEvidence>({ it.published ?: LocalDate.MAX }, { !preferred(it.url) }))
            .firstOrNull()
        val cited = known.sortedWith(compareBy({ it.url != original?.url }, { !preferred(it.url) }, { it.url.toString() }))
        val creditSources = original?.let(::listOf) ?: cited
        val creator = creditSources.firstNotNullOfOrNull { site -> site.creator?.let { ProvenanceQuote(it, site.url) } }
        val licence = creditSources.firstNotNullOfOrNull { site -> site.licence?.let { ProvenanceQuote(it, site.url) } }
        val quotes = cited.flatMap { site -> site.captions.map { ProvenanceQuote(it, site.url) } }.distinct().take(8)
        val sites = cited.associateBy(PublisherEvidence::url)
        val names = quotes.flatMap { quote ->
            val explicit = namedPersonCaption.find(quote.text)?.groupValues?.get(1)?.trim()?.takeIf(personName::matches)
            val marked = sites[quote.source]?.namedPeople.orEmpty().filter { name -> captionDepicts(quote.text, name) }
            (listOfNotNull(explicit) + marked).distinct().map { it to quote }
        }.groupBy { it.first.lowercase(Locale.ROOT) }
        val attribution = names.values.singleOrNull()?.let { witnesses ->
            ProvenanceAttribution(witnesses.first().first, witnesses.map { it.second }.distinctBy { it.source })
        }
        val mapAddress = ProvenanceAddresses.publisher(map?.page)
        val context = listOfNotNull(map?.caption, map?.alt, map?.figure, map?.paragraph,
            map?.openGraph?.get("og:description")).firstOrNull()
        val contextQuote = if (mapAddress != null && context != null) ProvenanceQuote(context, mapAddress) else null
        val firstSeen = (exact.mapNotNull(ImageMatch::firstSeen) + known.mapNotNull(PublisherEvidence::published)).minOrNull()
        val appearances = (cited.map { ProvenanceAppearance(it.url, it.title, it.published) } +
            exact.map { ProvenanceAppearance(it.page, it.title, it.firstSeen) })
            .filterNot { it.source == original?.url }.groupBy(ProvenanceAppearance::source).map { (url, facts) ->
                ProvenanceAppearance(url, facts.firstNotNullOfOrNull(ProvenanceAppearance::title),
                    facts.mapNotNull(ProvenanceAppearance::date).minOrNull())
            }
            .sortedBy { it.date ?: LocalDate.MAX }.take(8)
        val originalAppearance = original?.let { ProvenanceAppearance(it.url, it.title, it.published) }
        val confidence = when {
            original != null && (preferred(original.url) || cited.any { it.url.host != original.url.host }) ->
                ProvenanceConfidence.HIGH
            original != null || known.isNotEmpty() || exact.isNotEmpty() -> ProvenanceConfidence.MODERATE
            else -> ProvenanceConfidence.LOW
        }
        val sourceQuotes = (quotes + listOfNotNull(contextQuote)).distinct().take(8)
        val confirmed = (appearances.map { it.source } + listOfNotNull(original?.url)).toSet()
        val related = matches.asSequence().filter { it.kind == ImageMatchKind.RELATED && it.page !in confirmed }
            .map { ProvenanceAppearance(it.page, it.title, null) }.distinctBy(ProvenanceAppearance::source).take(4).toList()
        return ProvenanceResult(originalAppearance, firstSeen, creator, licence,
            confidence, sourceQuotes, attribution, appearances, related, exif,
            sourceQuotes.filter { reuseClaim.containsMatchIn(it.text) }, unavailable.toSet())
    }

    private fun captionDepicts(caption: String, name: String): Boolean = Regex(
        """^Pictured(?: here)?(?:\s*:\s*|\s+as\s+)${Regex.escape(name)}(?=\s+[—–|]|[.!?;]|$)""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(caption)
}

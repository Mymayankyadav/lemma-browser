// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.Context
import java.net.URI
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.GuardedDocuments

/** Production runs expose the owner consent state rather than the underlying upload action. */
class GuardedProvenance(context: Context, audit: AuditDestination) {
    private val network = ProvenanceNetwork(io, audit.sink)
    private val reader = ProvenanceDocumentReader(GuardedDocuments(context, audit), network)

    fun run(input: ProvenanceInput): ProvenanceRun = ProvenanceRun(input, reader, LensUpload(network::upload))

    private companion object {
        val io = Executors.newFixedThreadPool(2)
    }
}

/** The browser's isolated document reader applies the exact, GET-only NetworkGuard lease. */
private class ProvenanceDocumentReader(
    private val documents: GuardedDocuments,
    private val network: ProvenanceNetwork,
) : ProvenanceDocuments {

    override fun search(engine: ImageSearchEngine, address: URI): CompletableFuture<List<ImageMatch>> {
        if (!engine.owns(address)) return unavailable()
        val image = engine.imageParameter(address)
        val config = JSONObject().put("imageProvenance", "matches").put("engine", engine.name)
            .put("image", image?.toString()).put("timeoutMs", 6_000)
        return read(address, config).map { data ->
            val matches = data.getJSONArray("matches")
            (0 until minOf(8, matches.length())).mapNotNull { index ->
                val match = matches.getJSONObject(index)
                val page = ProvenanceAddresses.publisher(match.string("page")) ?: return@mapNotNull null
                val same = match.optBoolean("sameImage")
                ImageMatch(page, if (same) ImageMatchKind.SAME_IMAGE else ImageMatchKind.RELATED,
                    match.string("title"), match.string("date").date(),
                    ProvenanceAddresses.image(match.string("matchedImage")))
            }
        }
    }

    override fun readPublisher(
        address: URI,
        imageCandidates: Set<URI>,
    ): CompletableFuture<PublisherEvidence?> {
        // The current document guard cannot bind an arbitrary hostname to its screened public peer.
        // Keep other match links as owner actions until the guard can enforce that binding.
        if (ProvenanceAddresses.publisher(address.toASCIIString()) != address || !ProvenanceEvidence.preferred(address) ||
            ProvenancePageReview.quarantined(address, emptyList())) {
            return CompletableFuture.completedFuture(null)
        }
        return network.publicHost(address.host).bind { public ->
            if (!public) return@bind CompletableFuture.completedFuture(null)
            val config = JSONObject().put("imageProvenance", "publisher")
                .put("images", JSONArray(imageCandidates.map(URI::toASCIIString))).put("timeoutMs", 6_000)
            read(address, config).map { evidence ->
                if (ProvenancePageReview.quarantined(address, evidence.optJSONArray("review").provenanceReviewElements())) {
                    return@map null
                }
                val quotes = evidence.getJSONArray("captions")
                val people = evidence.optJSONArray("namedPeople") ?: JSONArray()
                val original = ProvenanceAddresses.publisher(evidence.string("original"))?.takeUnless { it == address }
                val creator = evidence.string("creator")
                val licence = evidence.string("license")
                val shown = ProvenanceAddresses.image(evidence.string("shownImage"))?.takeIf { it in imageCandidates }
                val showsImage = shown != null
                PublisherEvidence(address, evidence.string("title"),
                    (0 until minOf(quotes.length(), 4)).mapNotNull { quotes.opt(it) as? String },
                    evidence.string("published").date(), creator, licence, original,
                    creditsOriginal = showsImage && original == null && evidence.optBoolean("claimsOriginal"),
                    showsSelectedImage = showsImage,
                    citedImage = shown,
                    namedPeople = (0 until minOf(people.length(), 4)).mapNotNull { people.opt(it) as? String })
            }
        }
    }

    private fun read(address: URI, config: JSONObject): CompletableFuture<JSONObject> =
        documents.read(PROFILE, address.toASCIIString(), config).map { it.getJSONObject("provenance") }

    private fun <T> unavailable() = CompletableFuture<T>().apply {
        completeExceptionally(IllegalStateException("Image search unavailable"))
    }

    private fun JSONObject.string(name: String): String? = (opt(name) as? String)?.takeUnless(String::isBlank)

    private fun String?.date(): LocalDate? {
        if (this == null) return null
        return runCatching { LocalDate.parse(take(10)) }.getOrNull()
            ?: listOf("MMM d, uuuu", "MMMM d, uuuu").firstNotNullOfOrNull { pattern ->
                runCatching { LocalDate.parse(trim(), DateTimeFormatter.ofPattern(pattern, Locale.US)) }.getOrNull()
            }
    }

    private companion object {
        const val PROFILE = "ai:public"
    }
}

private fun <T, R> CompletableFuture<T>.map(transform: (T) -> R): CompletableFuture<R> =
    thenApply(transform).also { mapped ->
        mapped.whenComplete { _, _ -> if (mapped.isCancelled) cancel(false) }
    }

private fun <T, R> CompletableFuture<T>.bind(next: (T) -> CompletableFuture<R>): CompletableFuture<R> {
    val upstream = this
    val result = CompletableFuture<R>()
    result.whenComplete { _, _ -> if (result.isCancelled) upstream.cancel(false) }
    upstream.whenComplete { value, failed ->
        if (!result.isDone) {
            if (failed != null) result.completeExceptionally(failed)
            else try {
                val downstream = next(value)
                result.whenComplete { _, _ -> if (result.isCancelled) downstream.cancel(false) }
                downstream.whenComplete { reply, failure ->
                    if (failure == null) result.complete(reply) else result.completeExceptionally(failure)
                }
            } catch (failure: RuntimeException) {
                result.completeExceptionally(failure)
            }
        }
    }
    return result
}

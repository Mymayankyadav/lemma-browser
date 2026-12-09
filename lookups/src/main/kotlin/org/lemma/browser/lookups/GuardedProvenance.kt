// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.Context
import android.os.Bundle
import java.net.InetAddress
import java.net.URI
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.GuardChannel
import org.lemma.browser.guard.GuardedDocuments
import org.lemma.browser.guard.NetworkAudit
import org.lemma.browser.guard.NetworkAuditPhase
import org.lemma.browser.rules.Origin

/** Production runs expose the owner consent state rather than the underlying upload action. */
class GuardedProvenance(
    context: Context,
    audit: AuditDestination,
    publisherPolicy: ProvenancePublisherPolicy? = null,
) {
    private val policy = publisherPolicy
    private val uploadService = ProvenanceServiceClient(context, audit)
    private val reader = ProvenanceDocumentReader(
        GuardedDocuments(context, audit.forReads(policy, provider = true)),
        ProvenanceServiceClient(context, audit.forReads(policy, provider = false)), policy,
    )

    fun run(input: ProvenanceInput): ProvenanceRun =
        ProvenanceRun(input, reader, ProvenanceLensUpload(uploadService, policy))
}

/** Revalidate revocation even if the reader was still binding or starting Gecko after initial admission. */
private fun AuditDestination.forReads(policy: ProvenancePublisherPolicy?, provider: Boolean): AuditDestination {
    val route = UUID.nameUUIDFromBytes("provenance-read/$provider/$key".toByteArray(Charsets.UTF_8))
    return AuditDestination("b37-$route", NetworkAudit { event ->
        if (event.phase == NetworkAuditPhase.PRE_RELEASE) {
            val origin = event.destination?.let(Origin::parse)
            check(event.method == "GET" && origin != null && policy?.permits(origin, provider) == true)
        }
        sink.record(event)
    })
}

private class ProvenanceDocumentReader(
    private val documents: GuardedDocuments,
    private val peers: ProvenanceServiceClient,
    policy: ProvenancePublisherPolicy?,
) : ProvenanceDocuments {
    private val rules = ProvenanceReadGate(policy,
        publicDns = { host -> CompletableFuture.supplyAsync({ InetAddress.getAllByName(host).toList() }, io) },
        publisherSafe = { address -> !ProvenancePageReview.quarantined(address, emptyList()) })

    override fun verifyImage(address: URI): CompletableFuture<Boolean> =
        rules.read(address, { rules.allowsImage(address) }) { addresses ->
            peerRead("image", address, addresses, JSONObject()) { rules.allowsImage(address) }.map { it.optBoolean("reachable") }
        }.map { it == true }

    override fun search(engine: ImageSearchEngine, address: URI): CompletableFuture<List<ImageMatch>> {
        val lensRedirect = engine == ImageSearchEngine.GOOGLE_LENS && address.host == "lens.google.com" &&
            address.rawPath == "/uploadbyurl"
        fun redirectAllowed(raw: String): Boolean {
            val result = ProvenanceAddresses.document(raw) ?: return false
            return result.host == LENS_RESULTS.host && result.rawPath == LENS_RESULTS.rawPath &&
                rules.allowsEngine(ImageSearchEngine.GOOGLE_LENS, result)
        }
        val allowed = { rules.allowsEngine(engine, address) }
        return rules.read(address, allowed) {
            val image = engine.imageParameter(address)
            val config = JSONObject().put("imageProvenance", "matches").put("engine", engine.name)
                .put("image", image?.toString()).put("timeoutMs", 6_000)
            val redirect = if (lensRedirect && rules.allowsEngine(ImageSearchEngine.GOOGLE_LENS, LENS_RESULTS)) LENS_ROUTE else null
            documents.read(PROFILE, address.toASCIIString(), config, redirect,
                omitCookies = true, allowRedirect = ::redirectAllowed).map {
                it.getJSONObject("provenance")
            }
        }.map { response ->
            val data = checkNotNull(response) { "Image search unavailable" }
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

    override fun allowsPublisher(address: URI): Boolean = rules.allowsPublisher(address)

    override fun readPublisher(address: URI, imageCandidates: Set<URI>): CompletableFuture<PublisherEvidence?> =
        rules.read(address, { rules.allowsPublisher(address) }) { addresses ->
            val config = JSONObject().put("imageProvenance", "publisher")
                .put("images", JSONArray(imageCandidates.map(URI::toASCIIString))).put("timeoutMs", 6_000)
            peerRead("publisher", address, addresses, config) { rules.allowsPublisher(address) }.map { response ->
                val evidence = response.getJSONObject("provenance")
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

    private fun peerRead(
        kind: String, address: URI, peersForRead: List<InetAddress>, config: JSONObject, allowed: () -> Boolean,
    ): CompletableFuture<JSONObject> {
        val input = Bundle().apply {
            putString("address", address.toASCIIString())
            putByteArray("peer", peersForRead.first().address)
            putString("extraction", config.toString())
            putBinder("readRule", GuardChannel { code, _ ->
                if (code != GuardChannel.EVALUATE) null else Bundle().apply { putBoolean("allowed", allowed()) }
            })
        }
        return peers.execute(kind, input)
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
        const val LENS_ROUTE = "https://www.google.com/search"
        val LENS_RESULTS: URI = URI.create("$LENS_ROUTE?udm=26")
        const val PROFILE = "ai:public"
        val io = Executors.newFixedThreadPool(2)
    }
}

private fun <T, R> CompletableFuture<T>.map(transform: (T) -> R): CompletableFuture<R> =
    thenApply(transform).also { mapped ->
        mapped.whenComplete { _, _ -> if (mapped.isCancelled) cancel(false) }
    }

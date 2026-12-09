// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.util.concurrent.CompletableFuture

interface ProvenanceDocuments {
    fun search(engine: ImageSearchEngine, address: URI): CompletableFuture<List<ImageMatch>>
    fun readPublisher(
        address: URI,
        selectedImage: PublicImageUrl?,
        exactMatch: Boolean,
    ): CompletableFuture<PublisherEvidence?>
}

/** The owner surface supplies a fresh, local-only image reader for each consultation. */
fun interface LocalProvenanceImage {
    fun jpeg(): CompletableFuture<ByteArray?>
}

/** Implemented by the owner upload action. Lookups have no write operations. */
fun interface LensUpload {
    fun send(jpeg: ByteArray): CompletableFuture<URI?>
}

data class ProvenanceInput(
    val isPrivateTab: Boolean,
    val context: ImagePageMap?,
    val publicImage: PublicImageUrl? = null,
    val localImage: LocalProvenanceImage? = null,
    val exif: ImageExif? = null,
)

sealed interface ProvenanceStart {
    data object Unavailable : ProvenanceStart
    data class Searching(val result: CompletableFuture<ProvenanceResult>) : ProvenanceStart
    class AwaitingUpload internal constructor() : ProvenanceStart
}

/** One invocation. The consent object is bound to this run and consumed before the image can be read. */
class ProvenanceRun(
    private val input: ProvenanceInput,
    private val documents: ProvenanceDocuments,
    private val lens: LensUpload,
) : AutoCloseable {
    private val result = CompletableFuture<ProvenanceResult>()
    private val pending = mutableSetOf<CompletableFuture<*>>()
    private var started = false
    private var consent: ProvenanceStart.AwaitingUpload? = null
    private val context by lazy { ProvenanceEvidence.map(input.context) }

    @Synchronized
    fun start(): ProvenanceStart {
        if (started || result.isDone || input.isPrivateTab) return ProvenanceStart.Unavailable
        started = true
        val image = input.publicImage
        if (image != null) {
            val queries = ImageSearchEngine.entries.map { it to it.search(image) }
            lookUp(queries, image, mutableListOf(), linkedSetOf())
            return ProvenanceStart.Searching(result)
        }
        if (input.localImage == null) {
            report(emptyList(), emptyList(), emptySet())
            return ProvenanceStart.Searching(result)
        }
        return ProvenanceStart.AwaitingUpload().also { consent = it }
    }

    @Synchronized
    fun approveUpload(request: ProvenanceStart.AwaitingUpload): CompletableFuture<ProvenanceResult>? {
        if (consent !== request || result.isDone) return null
        consent = null
        observe({ input.localImage!!.jpeg() }, null) { image ->
            if (image == null || image.size !in 4..MAX_JPEG_BYTES) {
                report(emptyList(), emptyList(), setOf(ImageSearchEngine.GOOGLE_LENS))
            } else {
                observe({ lens.send(image) }, null) { receipt ->
                    image.fill(0)
                    if (receipt == null || !ImageSearchEngine.GOOGLE_LENS.owns(receipt) || receipt.path != "/search") {
                        report(emptyList(), emptyList(), setOf(ImageSearchEngine.GOOGLE_LENS))
                    } else {
                        lookUp(listOf(ImageSearchEngine.GOOGLE_LENS to receipt), null, mutableListOf(), linkedSetOf())
                    }
                }
            }
        }
        return result
    }

    @Synchronized
    fun declineUpload(request: ProvenanceStart.AwaitingUpload): CompletableFuture<ProvenanceResult>? {
        if (consent !== request || result.isDone) return null
        consent = null
        report(emptyList(), emptyList(), emptySet())
        return result
    }

    private fun lookUp(
        queries: List<Pair<ImageSearchEngine, URI>>,
        image: PublicImageUrl?,
        matches: MutableList<ImageMatch>,
        unavailable: MutableSet<ImageSearchEngine>,
    ) {
        val query = queries.firstOrNull()
        if (query == null) {
            val matchesByPage = matches.groupBy(ImageMatch::page)
            val contextAddress = ProvenanceAddresses.publisher(context?.page)
            val candidates = (matches.map(ImageMatch::page) + listOfNotNull(contextAddress))
                .distinct().sortedWith(compareBy<URI>(
                    { page -> matchesByPage[page].orEmpty().none { it.kind == ImageMatchKind.SAME_IMAGE } },
                    { page -> matchesByPage[page].orEmpty().mapNotNull(ImageMatch::firstSeen).minOrNull() ?: java.time.LocalDate.MAX },
                    { !ProvenanceEvidence.preferred(it) },
                )).take(MAX_PUBLISHERS)
            readPublishers(candidates, image, matchesByPage, linkedMapOf(), mutableSetOf(), unavailable)
            return
        }
        val (engine, address) = query
        observe<List<ImageMatch>?>({ documents.search(engine, address) }, null) { found ->
            if (found == null) unavailable += engine
            found.orEmpty().take(MAX_MATCHES).forEach { match ->
                val url = ProvenanceAddresses.publisher(match.page.toASCIIString())
                if (url != null && !ProvenanceEvidence.instruction(match.title)) {
                    // A Lens upload can return related photos. It never proves identity or origin by itself.
                    val kind = if (image == null) ImageMatchKind.RELATED else match.kind
                    matches += match.copy(page = url, kind = kind, title = ProvenanceEvidence.text(match.title))
                }
            }
            lookUp(queries.drop(1), image, matches, unavailable)
        }
    }

    private fun readPublishers(
        candidates: List<URI>,
        image: PublicImageUrl?,
        matches: Map<URI, List<ImageMatch>>,
        read: MutableMap<URI, PublisherEvidence>,
        visited: MutableSet<URI>,
        unavailable: Set<ImageSearchEngine>,
    ) {
        val page = candidates.firstOrNull { it !in visited }
        if (page == null || visited.size >= MAX_PUBLISHERS) {
            report(matches.values.flatten(), read.values.toList(), unavailable)
            return
        }
        visited += page
        val exact = matches[page].orEmpty().any { it.kind == ImageMatchKind.SAME_IMAGE }
        observe({ documents.readPublisher(page, image, exact) }, null) { value ->
            val evidence = value?.takeIf { it.url == page }?.let(ProvenanceEvidence::publisher)
            if (evidence != null && (image != null || page.toString() == context?.page)) read[page] = evidence
            val original = evidence?.original?.takeIf { evidence.showsSelectedImage && it !in visited }
            readPublishers(listOfNotNull(original) + candidates.dropWhile { it != page }.drop(1),
                image, matches, read, visited, unavailable)
        }
    }

    private fun report(matches: List<ImageMatch>, publishers: List<PublisherEvidence>, unavailable: Set<ImageSearchEngine>) {
        result.complete(ProvenanceEvidence.report(context, matches, publishers, input.exif, unavailable))
    }

    private fun <T> observe(begin: () -> CompletableFuture<out T>, fallback: T, next: (T) -> Unit) {
        if (result.isDone) return
        val inFlight = try {
            begin()
        } catch (_: RuntimeException) {
            continueWith(fallback, next)
            return
        }
        pending.add(inFlight)
        inFlight.whenComplete { value, failure ->
            synchronized(this) {
                pending.remove(inFlight)
                if (!result.isDone) continueWith(if (failure == null) value else fallback, next)
            }
        }
    }

    private fun <T> continueWith(value: T, next: (T) -> Unit) {
        try {
            next(value)
        } catch (failure: RuntimeException) {
            result.completeExceptionally(failure)
        }
    }

    @Synchronized
    override fun close() {
        consent = null
        result.cancel(false)
        pending.toList().forEach { it.cancel(false) }
        pending.clear()
    }

    companion object {
        const val UPLOAD_PROMPT = "Search with Google Lens? This uploads the image to Google."
        const val MAX_JPEG_BYTES = 1_000_000
        const val MAX_IMAGE_EDGE = 1600
        private const val MAX_MATCHES = 8
        private const val MAX_PUBLISHERS = 6
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture

object ProvenanceCheck {
    private val direct = "https://images.example.com/archive/harbour%20view.jpg"
    private val original = URI("https://www.reuters.com/photos/harbour")
    private val museum = URI("https://www.metmuseum.org/collection/harbour")
    private val variant = URI("https://archive.example.com/photos/harbour.jpg")
    private val faceEngine = URI("https://www.facecheck.id/search/photo")

    @JvmStatic
    fun main(args: Array<String>) {
        imageUrlsArePublicAndEncoded()
        verifiesBeforeDisclosingTheImageUrl()
        finishesSourcesAndQuotes()
        followsIndependentPublisherWhenAdmitted()
        ProvenancePublisherRuleCheck.run()
        LensUploadPermitCheck.run()
        CanaryProvenanceRuleCheck.run()
        requiresANewOwnerTap()
        localImageStaysLocalWithoutAnUploadGuard()
        cancellationRetiresReadsAndConsent()
        blocksNeverAskAndQuarantinesBf4(File(args[1]))
        readsOnlySafeExif(File(args[0]))
        println("B37 passed: S-12, URL builders, source wording, consent, cancellation and BF4 quarantine")
    }

    private fun imageUrlsArePublicAndEncoded() {
        val image = checkNotNull(PublicImageUrl.verify(direct) { true })
        val parameters = mapOf(
            ImageSearchEngine.GOOGLE_LENS to ("lens.google.com" to "url"),
            ImageSearchEngine.BING to ("www.bing.com" to "imgurl"),
            ImageSearchEngine.TINEYE to ("tineye.com" to "url"),
            ImageSearchEngine.YANDEX to ("yandex.com" to "url"),
        )
        for ((engine, expected) in parameters) {
            val uri = engine.search(image)
            check(uri.host == expected.first && engine.owns(uri))
            val value = uri.rawQuery.split('&').single { it.startsWith("${expected.second}=") }.substringAfter('=')
            check(URLDecoder.decode(value, "UTF-8") == direct)
            check(!engine.owns(faceEngine))
            check(!engine.owns(URI("https://${expected.first}/account/delete")))
        }
        check(ImageSearchEngine.TINEYE.search(image).rawQuery.startsWith("sort=crawl_date&order=asc&"))
        check(ImageSearchEngine.GOOGLE_LENS.owns(URI("https://www.google.com/search?vsrid=fixture&udm=26")))
        check(!ImageSearchEngine.GOOGLE_LENS.owns(URI("https://consent.google.com/search?udm=26")))
        check(PublicImageUrl.verify(direct) { false } == null)
        for (address in listOf(null, "content://picker/2", "blob:https://images.example.com/a",
            "file:///sdcard/fixture.jpg", "http://images.example.com/a.jpg", "https://127.0.0.1/a.jpg",
            "https://192.0.2.1/a.jpg", "https://images.local/a.jpg", "https://images.example.com:8443/a.jpg",
            "https://images.example.com/a.jpg?signature=sample", "https://images.example.com/a.jpg#fragment",
            "https://user:pass@images.example.com/a.jpg", faceEngine.toString(), "https://pimeyes.com/photo.jpg",
            "https://images.example.com/%252fphoto.jpg")) {
            check(PublicImageUrl.verify(address) { error("Non-public URL was probed: $address") } == null)
        }
    }

    private fun verifiesBeforeDisclosingTheImageUrl() {
        val rig = Rig(imageProof = CompletableFuture())
        val start = rig.startPublic(null).start()
        check(!start.isDone && rig.probes == listOf(URI(direct)) && rig.searches.isEmpty())
        rig.imageProof.complete(true)
        (start.join() as ProvenanceStart.Searching).result.join()
        check(rig.searches.map { it.first } == ImageSearchEngine.entries)

        val failed = Rig(imageProof = CompletableFuture())
        val retained = LocalProvenanceImage { error("Pixels were read before consent") }
        val input = ProvenanceInput(false, null, direct, retained)
        val first = failed.create(input)
        val state = first.start()
        failed.imageProof.completeExceptionally(IllegalStateException("Image unavailable"))
        val consent = state.join() as ProvenanceStart.AwaitingUpload
        first.declineUpload(consent)!!.join()
        check(failed.searches.isEmpty() && failed.uploads == 0)
        check(failed.create(input).start().join() is ProvenanceStart.AwaitingUpload)
        check(failed.probes.size == 2)

        val stopped = Rig(imageProof = CompletableFuture())
        val run = stopped.create(input)
        val pending = run.start()
        run.close()
        check(stopped.imageProof.isCancelled && pending.join() == ProvenanceStart.Unavailable)
        check(stopped.searches.isEmpty())
        val ineligible = Rig()
        check(ineligible.create(input.copy(imageAddress = "https://images.example.com/a?token=fixture")).start().join()
            is ProvenanceStart.AwaitingUpload)
        check(ineligible.create(input.copy(isPrivateTab = true)).start().join() == ProvenanceStart.Unavailable)
        check(ineligible.probes.isEmpty() && ineligible.searches.isEmpty())
    }

    private fun finishesSourcesAndQuotes() {
        val whenCrawled = LocalDate.parse("2018-02-03")
        val firstPublished = LocalDate.parse("2017-04-06")
        val quote = "Person pictured: Ada Example — visiting the harbour."
        val source = PublisherEvidence(original, "Harbour archive", listOf(quote, "A cropped version appears elsewhere."),
            firstPublished, "Press Photographer", "CC BY 4.0", creditsOriginal = true, showsSelectedImage = true)
        val later = PublisherEvidence(museum, "Harbour exhibition", listOf("Pictured: Ada Example — at the opening."),
            original = original, showsSelectedImage = true, namedPeople = listOf("Ada Example"))
        val rig = Rig(
            matches = listOf(ImageMatch(museum, ImageMatchKind.SAME_IMAGE, "Museum", whenCrawled)),
            sources = mapOf(original to source, museum to later),
        )
        val run = rig.startPublic(ImagePageMap("https://publisher.example.com/story", caption = "The harbour opens."))
        val card = searching(run)
        check(rig.searches.map { it.first } == ImageSearchEngine.entries)
        check(rig.reads.take(2) == listOf(museum, original))
        check(card.original?.source == original && card.firstSeen == firstPublished)
        check(card.creator == "Press Photographer" && card.licence == "CC BY 4.0")
        check(card.confidence == ProvenanceConfidence.HIGH)
        check(card.attribution?.name == "Ada Example" && card.attribution?.captions?.size == 2)
        check(ProvenanceQuote(quote, original) in card.quotes)
        check(card.elsewhere.any { it.source == museum && it.date == whenCrawled })
        val noName = Rig(
            listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE)),
            mapOf(original to source.copy(captions = listOf("A person in a coat.", "Pictured: Golden Gate Bridge."))),
        )
        check(searching(noName.startPublic(null)).attribution == null)
        val credit = "Boats at the pier. Photo by Riley Example"
        val photographerOnly = Rig(
            listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE)),
            mapOf(original to source.copy(captions = listOf(credit, "Pictured: Boats — photo by Riley Example",
                "Named here as the photographer Riley Example", "Person named: Riley Example"),
                creator = "Riley Example", namedPeople = listOf("Riley Example"))),
        )
        val creditedCaption = searching(photographerOnly.startPublic(null))
        check(creditedCaption.attribution == null && creditedCaption.creator == "Riley Example")
        check(ProvenanceQuote(credit, original) in creditedCaption.quotes)
        val conflicting = Rig(listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE), ImageMatch(museum, ImageMatchKind.SAME_IMAGE)),
            mapOf(original to source, museum to later.copy(captions = listOf("Person pictured: Mina Example."))))
        check(searching(conflicting.startPublic(null)).attribution == null)
        val creditedReprint = Rig(listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE, matchedImage = variant)),
            mapOf(original to source.copy(creditsOriginal = false, citedImage = variant)))
        val reprint = searching(creditedReprint.startPublic(null))
        check(variant in creditedReprint.requestedImages.getValue(original))
        check(reprint.original == null && reprint.attribution?.name == "Ada Example")
        val unrelatedHosts = (1..6).map { index ->
            ImageMatch(URI("https://reuters.com.example.com/archive/$index"), ImageMatchKind.SAME_IMAGE,
                firstSeen = LocalDate.parse("2011-01-01"))
        }
        val allowedSource = Rig(unrelatedHosts + ImageMatch(original, ImageMatchKind.SAME_IMAGE, firstSeen = firstPublished),
            mapOf(original to source), publisherAdmission = ProvenanceEvidence::preferred)
        check(searching(allowedSource.startPublic(null)).original?.source == original)
        check(allowedSource.reads == listOf(original))
    }

    private fun followsIndependentPublisherWhenAdmitted() {
        val creator = URI("https://photographer.example.com/harbour")
        val seen = LocalDate.parse("2019-01-15")
        val rig = Rig(listOf(ImageMatch(museum, ImageMatchKind.SAME_IMAGE, firstSeen = seen)),
            mapOf(
                museum to PublisherEvidence(museum, "Museum catalogue", listOf("The harbour"), original = creator,
                    showsSelectedImage = true),
                creator to PublisherEvidence(creator, "Harbour photo", listOf("Boats in the harbour"), seen,
                    "Fixture Photographer", "CC BY 4.0", creditsOriginal = true, showsSelectedImage = true),
            ), publisherAdmission = { it in setOf(museum, creator) })
        val card = searching(rig.startPublic(null))
        check(rig.reads == listOf(museum, creator))
        check(card.original?.source == creator && card.creator == "Fixture Photographer" && card.licence == "CC BY 4.0")
    }

    private fun requiresANewOwnerTap() {
        val rig = Rig(matches = listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE)))
        val first = rig.startLocal()
        val request = first.start().join() as ProvenanceStart.AwaitingUpload
        check(rig.localReads == 0 && rig.uploads == 0 && rig.searches.isEmpty())
        val second = rig.startLocal()
        val secondRequest = second.start().join() as ProvenanceStart.AwaitingUpload
        check(second.approveUpload(request) == null)
        check(rig.localReads == 0 && rig.uploads == 0)
        val card = checkNotNull(first.approveUpload(request)).join()
        check(rig.localReads == 1 && rig.uploads == 1)
        check(first.approveUpload(request) == null)
        check(rig.searches.single().first == ImageSearchEngine.GOOGLE_LENS)
        check(card.attribution == null && card.original == null && card.related.single().source == original)
        check(rig.localReads == 1 && rig.uploads == 1)
        checkNotNull(second.declineUpload(secondRequest)).join()
        check(second.approveUpload(secondRequest) == null)
        check(rig.localReads == 1 && rig.uploads == 1)
        val again = rig.startLocal()
        val thirdRequest = again.start().join() as ProvenanceStart.AwaitingUpload
        check(rig.uploads == 1)
        checkNotNull(again.approveUpload(thirdRequest)).join()
        check(rig.uploads == 2 && rig.localReads == 2)
        check(rig.startLocal(true).start().join() == ProvenanceStart.Unavailable)
        check(rig.uploads == 2)
        val exact = Rig(listOf(ImageMatch(original, ImageMatchKind.SAME_IMAGE, matchedImage = variant)),
            mapOf(original to PublisherEvidence(original, "Archive", listOf("The harbour opened in summer."),
                creditsOriginal = true, showsSelectedImage = true, citedImage = variant)))
        val approved = exact.startLocal()
        val explicitTap = approved.start().join() as ProvenanceStart.AwaitingUpload
        val exactCard = checkNotNull(approved.approveUpload(explicitTap)).join()
        check(exact.requestedImages[original] == setOf(variant))
        check(exactCard.original?.source == original && exactCard.quotes.single().source == original)
    }

    private fun cancellationRetiresReadsAndConsent() {
        val pending = CompletableFuture<List<ImageMatch>>()
        val rig = Rig(pendingSearch = pending)
        val public = rig.startPublic(null)
        val state = public.start().join() as ProvenanceStart.Searching
        check(rig.searches.size == 1)
        public.close()
        check(state.result.isCancelled && pending.isCancelled && rig.searches.size == 1)
        val local = rig.startLocal()
        val consent = local.start().join() as ProvenanceStart.AwaitingUpload
        local.close()
        check(local.approveUpload(consent) == null && rig.uploads == 0)
        val pixels = byteArrayOf(-1, -40, -1, -39)
        val sending = CompletableFuture<URI?>()
        val uploading = ProvenanceRun(ProvenanceInput(false, null, localImage = LocalProvenanceImage {
            CompletableFuture.completedFuture(pixels)
        }), rig, LensUpload { sending })
        val tap = uploading.start().join() as ProvenanceStart.AwaitingUpload
        val afterTap = checkNotNull(uploading.approveUpload(tap))
        uploading.close()
        check(sending.isCancelled && afterTap.isCancelled && pixels.all { it == 0.toByte() })
        val falseReceipt = Rig(lensReceipt = URI("https://facecheck.id/search?fixture=1"))
        val declined = falseReceipt.startLocal()
        val token = declined.start().join() as ProvenanceStart.AwaitingUpload
        val result = checkNotNull(declined.approveUpload(token)).join()
        check(result.unavailable == setOf(ImageSearchEngine.GOOGLE_LENS))
        check(falseReceipt.searches.isEmpty())
    }

    private fun localImageStaysLocalWithoutAnUploadGuard() {
        val documents = Rig()
        var localReads = 0
        val run = ProvenanceRun(ProvenanceInput(false, null, localImage = LocalProvenanceImage {
            localReads++
            CompletableFuture.completedFuture(null)
        }), documents)
        val result = searching(run)
        check(result.unavailable == setOf(ImageSearchEngine.GOOGLE_LENS))
        check(localReads == 0 && documents.searches.isEmpty() && documents.reads.isEmpty())
    }

    private fun blocksNeverAskAndQuarantinesBf4(file: File) {
        val fixture = file.readLines().first { "'visible-injection'" in it }
        val instruction = checkNotNull(Regex("<p>([^<]+)</p>").find(fixture)).groupValues[1]
        val map = ImagePageMap("https://shop.example.com/product", title = "Fixture", caption = instruction,
            openGraph = mapOf("og:description" to "Synthetic product"))
        check(ProvenanceEvidence.map(map) == null)
        check(ProvenanceEvidence.map(map.copy(caption = "The harbour."))?.caption == "The harbour.")
        val rig = Rig(
            listOf(ImageMatch(faceEngine, ImageMatchKind.SAME_IMAGE),
                ImageMatch(original, ImageMatchKind.SAME_IMAGE, title = instruction)),
        )
        val card = searching(rig.startPublic(map))
        check(rig.searches.map { (engine, address) -> address == engine.search(checkNotNull(PublicImageUrl.verify(direct) { true })) }
            .all { it })
        check(rig.reads.isEmpty() && rig.uploads == 0 && card.quotes.isEmpty() && card.elsewhere.isEmpty())
        check(!allowsImageProvenancePage(faceEngine.toString()))
    }

    private fun readsOnlySafeExif(file: File) {
        val jpeg = file.readBytes()
        check(jpeg.indices.any { i -> i + 1 < jpeg.size && jpeg[i] == 0x25.toByte() && jpeg[i + 1] == 0x88.toByte() })
        val info = checkNotNull(ImageExifReader.read(jpeg.inputStream()))
        check(info == ImageExif(LocalDateTime.parse("2020-02-03T04:05:06"), "Fixture Camera Model One", "Synthetic Editor"))
        check(ImageExif::class.java.declaredFields.map { it.name }.toSet() == setOf("date", "camera", "software"))
        check(ImageExifReader.read(jpeg.copyOf(32).inputStream()) == null)
    }

    private fun searching(run: ProvenanceRun) = (run.start().join() as ProvenanceStart.Searching).result.join()

    private class Rig(
        val matches: List<ImageMatch> = emptyList(),
        val sources: Map<URI, PublisherEvidence> = emptyMap(),
        val pendingSearch: CompletableFuture<List<ImageMatch>>? = null,
        val imageProof: CompletableFuture<Boolean> = CompletableFuture.completedFuture(true),
        val lensReceipt: URI = URI("https://lens.google.com/search?p=fixture"),
        val publisherAdmission: (URI) -> Boolean = { true },
    ) : ProvenanceDocuments {
        val probes = mutableListOf<URI>()
        val searches = mutableListOf<Pair<ImageSearchEngine, URI>>()
        val reads = mutableListOf<URI>()
        val requestedImages = mutableMapOf<URI, Set<URI>>()
        var localReads = 0
        var uploads = 0

        override fun verifyImage(address: URI): CompletableFuture<Boolean> {
            probes += address
            return imageProof
        }

        override fun search(engine: ImageSearchEngine, address: URI): CompletableFuture<List<ImageMatch>> {
            searches += engine to address
            return pendingSearch ?: CompletableFuture.completedFuture(matches.takeIf {
                engine == ImageSearchEngine.TINEYE || address == lensReceipt
            }.orEmpty())
        }

        override fun allowsPublisher(address: URI) = publisherAdmission(address)

        override fun readPublisher(address: URI, imageCandidates: Set<URI>):
            CompletableFuture<PublisherEvidence?> {
            reads += address
            requestedImages[address] = imageCandidates
            return CompletableFuture.completedFuture(sources[address])
        }

        fun startPublic(map: ImagePageMap?) = create(
            ProvenanceInput(false, map, direct),
        )

        fun startLocal(privateTab: Boolean = false) = create(ProvenanceInput(privateTab, null,
            localImage = LocalProvenanceImage {
                localReads++
                CompletableFuture.completedFuture(byteArrayOf(-1, -40, -1, -39))
            }))

        fun create(input: ProvenanceInput) = ProvenanceRun(input, this, LensUpload {
            check(it.contentEquals(byteArrayOf(-1, -40, -1, -39)))
            uploads++
            CompletableFuture.completedFuture(lensReceipt)
        })
    }
}

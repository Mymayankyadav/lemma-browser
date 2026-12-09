// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.InetAddress
import java.net.URI
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.CompletableFuture
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.SiteGrant
import org.lemma.browser.rules.SiteGrantDuration
import org.lemma.browser.rules.SiteGroup
import org.lemma.browser.sample.CanaryPhoneEnrollment
import org.lemma.browser.sample.CanaryProvenanceRules
import org.lemma.browser.sample.CanarySitePolicy
import org.lemma.browser.sample.CanarySiteProof

internal object CanaryProvenanceRuleCheck {
    private val image = URI("https://upload.wikimedia.org/images/fixture.jpg")
    private val reprint = URI("https://commons.wikimedia.org/wiki/Fixture")
    private val creator = URI("https://photographer.example.com/gallery/harbour")

    fun run() {
        var setting = ""
        val local = checkNotNull(CanaryProvenanceRules.bind("owner", "phone", "session") { CanarySitePolicy(setting) })
        val lens = origin("https://lens.google.com")
        check(local.permits(origin(image)) && local.permits(origin(reprint)))
        check(!local.permits(origin(creator))) { "An independent site needs an owner grant" }
        check(local.permits(lens, provider = true) && local.permitsLensUploadAfterTap())
        setting = "https://lens.google.com https://commons.wikimedia.org"
        check(!local.permits(lens, provider = true) && !local.permitsLensUploadAfterTap())
        check(!local.permits(origin(reprint)) && local.permits(origin(image)))
        setting = "unreadable owner rule"
        check(!local.permits(origin(image))) { "Malformed owner state must fail closed" }
        followsGrantedCreator()
    }

    private fun followsGrantedCreator() {
        val rulesKey = keyPair()
        val approvalKey = keyPair()
        val base64 = Base64.getEncoder()
        val enrollment = CanaryPhoneEnrollment("owner", "phone", "session", "rules",
            base64.encodeToString(rulesKey.public.encoded), "approval", base64.encodeToString(approvalKey.public.encoded))
        val defaults = RuleDefaults.bundled()
        val now = 1_700_000_000L
        val clock = Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)
        fun grant(id: String, address: URI): CanarySiteProof {
            val statement = SiteGrant(id, "owner", "phone", origin(address), SiteGroup.REFERENCE,
                SiteGrantDuration.Session("session"), now, now + 300, defaults.revision)
            return CanarySiteProof(base64.encodeToString(statement.signingBytes()), sign(rulesKey, statement.signingBytes()),
                sign(approvalKey, statement.approvalSigningBytes("approval")))
        }
        val grants = listOf(grant("image-grant", image), grant("reprint-grant", reprint), grant("artist-grant", creator))
        var state = CanarySitePolicy(enrollment = enrollment, grants = grants)
        val binding = checkNotNull(CanaryProvenanceRules.bind("unused", "unused", "unused", clock) { state })
        val dns = mutableListOf<String>()
        val gate = ProvenanceReadGate(binding, { host ->
            dns += host
            CompletableFuture.completedFuture(listOf(InetAddress.getByAddress(byteArrayOf(93, 1, 2, 3))))
        }, { true })
        val reads = mutableListOf<URI>()
        val documents = object : ProvenanceDocuments {
            override fun verifyImage(address: URI) =
                gate.read(address, { gate.allowsImage(address) }) { CompletableFuture.completedFuture(true) }
                    .thenApply { it == true }

            override fun search(engine: ImageSearchEngine, address: URI) =
                gate.read(address, { gate.allowsEngine(engine, address) }) {
                    CompletableFuture.completedFuture(listOf(ImageMatch(reprint, ImageMatchKind.SAME_IMAGE)))
                }.thenApply { it.orEmpty() }

            override fun allowsPublisher(address: URI) = gate.allowsPublisher(address)

            override fun readPublisher(address: URI, imageCandidates: Set<URI>) =
                gate.read(address, { gate.allowsPublisher(address) }) {
                    check(image in imageCandidates)
                    reads += address
                    CompletableFuture.completedFuture(when (address) {
                        reprint -> PublisherEvidence(reprint, "Reprint", emptyList(), original = creator,
                            showsSelectedImage = true, citedImage = image)
                        creator -> PublisherEvidence(creator, "Harbour", emptyList(), creator = "Fixture Studio",
                            licence = "CC BY", creditsOriginal = true, showsSelectedImage = true, citedImage = image)
                        else -> error("Unplanned publisher")
                    })
                }
        }
        fun search(): ProvenanceResult {
            val run = ProvenanceRun(ProvenanceInput(false, null, image.toString()), documents)
            return run.use { (it.start().join() as ProvenanceStart.Searching).result.join() }
        }
        val found = search()
        check(found.original?.source == creator && found.creator == "Fixture Studio" && found.licence == "CC BY")
        check(reads == listOf(reprint, creator))
        state = state.copy(revokedIds = setOf("artist-grant"))
        reads.clear()
        dns.clear()
        check(search().original == null)
        check(reads == listOf(reprint) && creator.host !in dns) { "Revocation must win before DNS and BF3" }
        state = state.copy(revokedIds = emptySet(), blockedOrigins = origin(creator).value)
        check(!gate.allowsPublisher(creator)) { "The site's live denial wins over both signatures" }
        state = state.copy(blockedOrigins = "", grants = grants.dropLast(1) + grants.last().copy(
            approvalSignature = grants.first().approvalSignature))
        check(!gate.allowsPublisher(creator)) { "A valid rules signature alone cannot grant a publisher" }
        state = state.copy(enrollment = null, grants = emptyList())
        check(!gate.allowsImage(image)) { "Removing a pinned enrollment retires its active session" }
    }

    private fun origin(uri: URI) = origin("https://${uri.host}")
    private fun origin(value: String) = checkNotNull(Origin.parse(value))
    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    private fun sign(key: KeyPair, message: ByteArray): String = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(message)
        Base64.getEncoder().encodeToString(sign())
    }
}

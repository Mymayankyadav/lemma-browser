// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.RuleScope
import org.lemma.browser.rules.ScopedRule

internal object ProvenancePublisherRuleCheck {
    private val reference = URI("https://archive.example.com/harbour")
    private val transaction = URI("https://account.example.com/story")
    private val unlisted = URI("https://unlisted.example.com/story")
    private val image = URI("https://archive.example.com/harbour.jpg")
    private val creator = URI("https://studio.creator.com/catalogue/harbour")
    private val peer = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
    private val referenceOrigin = origin(reference)
    private val transactionOrigin = origin(transaction)
    private val unlistedOrigin = origin(unlisted)
    private val defaults = RuleDefaults.parse(
        checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { it.readText() }.trimEnd() +
            "\n  ${referenceOrigin.value}: reference\n  ${transactionOrigin.value}: transaction\n  ${origin(creator).value}: general\n",
    )

    fun run() {
        val referenceRules = binding(referenceOrigin)
        val transactionRules = binding(transactionOrigin)
        val unlistedRules = binding(unlistedOrigin)
        val rules = mutableMapOf(referenceOrigin to referenceRules, transactionOrigin to transactionRules,
            unlistedOrigin to unlistedRules)
        var onRulesRead: (() -> Unit)? = null
        val policy = ProvenancePublisherPolicy(RuleEngine(defaults)) { origin ->
            onRulesRead?.invoke()
            rules[origin]
        }
        var dnsCalls = 0
        var guardedReads = 0
        var dns = CompletableFuture.completedFuture(listOf(peer))
        val gate = ProvenanceReadGate(policy, {
            dnsCalls++
            dns
        }, { true })
        fun read(address: URI, reader: () -> CompletableFuture<String?>) =
            gate.read(address, { gate.allowsPublisher(address) }) { reader() }
        val guardedRead: () -> CompletableFuture<String?> = {
            guardedReads++
            CompletableFuture.completedFuture("fixture publisher document")
        }

        check(read(transaction, guardedRead).join() == null) { "Ask-every-time requires a separate approval" }
        check(read(unlisted, guardedRead).join() == null) { "An unlisted origin requires a valid grant" }
        rules[referenceOrigin] = referenceRules.copy(approvedInSession = false)
        check(read(reference, guardedRead).join() == null)
        rules[referenceOrigin] = transactionRules
        check(read(reference, guardedRead).join() == null) { "A rule for a different destination is insufficient" }
        rules[referenceOrigin] = referenceRules.copy(request = referenceRules.request.copy(action = ActionClass.UPLOAD))
        check(read(reference, guardedRead).join() == null)
        rules[referenceOrigin] = referenceRules.copy(request = referenceRules.request.copy(preset = Preset.STANDARD))
        check(read(reference, guardedRead).join() == null)
        val siteBlock = ScopedRule(referenceRules.request.ownerId, referenceOrigin, ActionClass.READ,
            RuleScope.SITE, null, Decision.BLOCKED)
        rules[referenceOrigin] = referenceRules.copy(siteRule = siteBlock)
        check(read(reference, guardedRead).join() == null) { "A site denial takes precedence over session approval" }
        check(dnsCalls == 0 && guardedReads == 0)

        rules[referenceOrigin] = referenceRules
        check(read(reference, guardedRead).join() == "fixture publisher document")
        check(dnsCalls == 1 && guardedReads == 1)

        dns = CompletableFuture()
        val inFlight = read(reference, guardedRead)
        check(!inFlight.isDone && dnsCalls == 2 && guardedReads == 1)
        rules[referenceOrigin] = referenceRules.copy(approvedInSession = false)
        dns.complete(listOf(peer))
        check(inFlight.join() == null && guardedReads == 1) { "A session revoked during DNS cannot release a GET" }

        rules[referenceOrigin] = referenceRules
        dns = CompletableFuture()
        val cancelled = read(reference, guardedRead)
        onRulesRead = { cancelled.cancel(false) }
        dns.complete(listOf(peer))
        check(cancelled.isCancelled && guardedReads == 1) { "Stop during the last rule check cannot release a GET" }
        onRulesRead = null

        val noRules = ProvenanceReadGate(null, { error("A missing policy must deny before DNS") }, { true })
        check(noRules.read(reference, { noRules.allowsPublisher(reference) }) { guardedRead() }.join() == null)
        check(guardedReads == 1)

        // A qualified independent creator has the same read path as the first publisher.
        rules[origin(creator)] = binding(origin(creator))
        dns = CompletableFuture.completedFuture(listOf(peer))
        check(read(creator, guardedRead).join() == "fixture publisher document")
        rules[origin(creator)] = binding(origin(creator)).copy(siteRule = block(origin(creator)))
        check(read(creator, guardedRead).join() == null)
        check(guardedReads == 2)

        rules[referenceOrigin] = referenceRules.copy(siteRule = siteBlock)
        val beforeImage = dnsCalls
        check(gate.read(image, { gate.allowsImage(image) }) { guardedRead() }.join() == null)
        check(beforeImage == dnsCalls)
        rules[referenceOrigin] = referenceRules
        check(gate.read(image, { gate.allowsImage(image) }) { guardedRead() }.join() != null)
        dns = CompletableFuture.completedFuture(listOf(peer, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        check(gate.read(image, { gate.allowsImage(image) }) { guardedRead() }.join() == null)

        val public = checkNotNull(PublicImageUrl.verify(image.toString()) { true })
        dns = CompletableFuture.completedFuture(listOf(peer))
        for (engine in ImageSearchEngine.entries) {
            val query = engine.search(public)
            val origin = origin(query)
            rules[origin] = binding(origin)
            val beforeEngine = guardedReads
            check(gate.read(query, { gate.allowsEngine(engine, query) }) { guardedRead() }.join() != null)
            rules[origin] = binding(origin).copy(siteRule = block(origin))
            val beforeDenial = dnsCalls
            check(gate.read(query, { gate.allowsEngine(engine, query) }) { guardedRead() }.join() == null)
            check(dnsCalls == beforeDenial && guardedReads == beforeEngine + 1) { "Denied provider reached DNS or BF3" }
        }
        val redirect = URI("https://www.google.com/search?udm=26")
        rules[origin(redirect)] = binding(origin(redirect))
        check(gate.allowsEngine(ImageSearchEngine.GOOGLE_LENS, redirect))
        rules[origin(redirect)] = binding(origin(redirect)).copy(siteRule = block(origin(redirect)))
        check(!gate.allowsEngine(ImageSearchEngine.GOOGLE_LENS, redirect))
        check(!gate.allowsEngine(ImageSearchEngine.GOOGLE_LENS, reference))

        fun proof(url: String = image.toString(), remote: String = "93.184.216.34", status: Int = 200,
                  mime: String = "image/jpeg", cached: Boolean = false) =
            acceptsProvenanceResponse(image.toString(), peer.address, url, remote, status, mime, cached, image = true)
        check(proof() && !proof(remote = "127.0.0.1") && !proof(remote = "93.184.216.35"))
        check(!proof(remote = "example.com") && !proof(url = creator.toString()) && !proof(cached = true))
        check(!proof(status = 302) && !proof(mime = "text/html"))
        check(acceptsProvenanceResponse(creator.toString(), peer.address, creator.toString(), "93.184.216.34", 200,
            "text/html", false, image = false))
        check(!acceptsProvenanceResponse(creator.toString(), peer.address, creator.toString(), "10.0.0.1", 200,
            "text/html", false, image = false))
    }

    private fun block(origin: Origin) = ScopedRule("owner", origin, ActionClass.READ, RuleScope.SITE, null, Decision.BLOCKED)

    private fun binding(origin: Origin) = ProvenancePublisherPolicy.Rules(
        RuleRequest("owner", "phone", "session", defaults.revision, origin, ActionClass.READ, Preset.READ_ONLY),
        approvedInSession = true,
    )

    private fun origin(uri: URI): Origin = checkNotNull(Origin.parse("https://${uri.host}"))
}

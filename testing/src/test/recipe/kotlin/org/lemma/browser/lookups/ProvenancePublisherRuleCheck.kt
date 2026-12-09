// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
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
    private val referenceOrigin = origin(reference)
    private val transactionOrigin = origin(transaction)
    private val unlistedOrigin = origin(unlisted)
    private val defaults = RuleDefaults.parse(
        checkNotNull(RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml"))
            .bufferedReader().use { it.readText() }.trimEnd() +
            "\n  ${referenceOrigin.value}: reference\n  ${transactionOrigin.value}: transaction\n",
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
        var dns = CompletableFuture.completedFuture(true)
        val gate = ProvenancePublisherGate(policy, { true }, {
            dnsCalls++
            dns
        })
        val guardedRead: () -> CompletableFuture<String?> = {
            guardedReads++
            CompletableFuture.completedFuture("fixture publisher document")
        }

        check(gate.read(transaction, guardedRead).join() == null) { "Ask-every-time requires a separate approval" }
        check(gate.read(unlisted, guardedRead).join() == null) { "An unlisted origin requires a valid grant" }
        rules[referenceOrigin] = referenceRules.copy(approvedInSession = false)
        check(gate.read(reference, guardedRead).join() == null)
        rules[referenceOrigin] = transactionRules
        check(gate.read(reference, guardedRead).join() == null) { "A rule for a different destination is insufficient" }
        rules[referenceOrigin] = referenceRules.copy(request = referenceRules.request.copy(action = ActionClass.UPLOAD))
        check(gate.read(reference, guardedRead).join() == null)
        rules[referenceOrigin] = referenceRules.copy(request = referenceRules.request.copy(preset = Preset.STANDARD))
        check(gate.read(reference, guardedRead).join() == null)
        val siteBlock = ScopedRule(referenceRules.request.ownerId, referenceOrigin, ActionClass.READ,
            RuleScope.SITE, null, Decision.BLOCKED)
        rules[referenceOrigin] = referenceRules.copy(siteRule = siteBlock)
        check(gate.read(reference, guardedRead).join() == null) { "A site denial takes precedence over session approval" }
        check(dnsCalls == 0 && guardedReads == 0)

        rules[referenceOrigin] = referenceRules
        check(gate.read(reference, guardedRead).join() == "fixture publisher document")
        check(dnsCalls == 1 && guardedReads == 1)

        dns = CompletableFuture()
        val inFlight = gate.read(reference, guardedRead)
        check(!inFlight.isDone && dnsCalls == 2 && guardedReads == 1)
        rules[referenceOrigin] = referenceRules.copy(approvedInSession = false)
        dns.complete(true)
        check(inFlight.join() == null && guardedReads == 1) { "A session revoked during DNS cannot release a GET" }

        rules[referenceOrigin] = referenceRules
        dns = CompletableFuture()
        val cancelled = gate.read(reference, guardedRead)
        onRulesRead = { cancelled.cancel(false) }
        dns.complete(true)
        check(cancelled.isCancelled && guardedReads == 1) { "Stop during the last rule check cannot release a GET" }
        onRulesRead = null

        val noRules = ProvenancePublisherGate(null, { true }, { error("A missing policy must deny before DNS") })
        check(noRules.read(reference, guardedRead).join() == null && guardedReads == 1)
    }

    private fun binding(origin: Origin) = ProvenancePublisherPolicy.Rules(
        RuleRequest("owner", "phone", "session", defaults.revision, origin, ActionClass.READ, Preset.READ_ONLY),
        approvedInSession = true,
    )

    private fun origin(uri: URI): Origin = checkNotNull(Origin.parse("https://${uri.host}"))
}

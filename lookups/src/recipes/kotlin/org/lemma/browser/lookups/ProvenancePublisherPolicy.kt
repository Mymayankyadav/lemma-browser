// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.util.concurrent.CompletableFuture
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import org.lemma.browser.rules.SignedSiteGrant

/** The trusted host supplies current, thread-safe read rules for each publisher destination. */
class ProvenancePublisherPolicy(
    private val engine: RuleEngine,
    private val currentRules: (Origin) -> Rules?,
) {
    data class Rules(
        val request: RuleRequest,
        val approvedInSession: Boolean = false,
        val siteRule: ScopedRule? = null,
        val sessionRule: ScopedRule? = null,
        val relaxation: SignedRelaxation? = null,
        val grants: List<SignedSiteGrant> = emptyList(),
        val revokedGrantIds: Set<String> = emptySet(),
    )

    internal fun permits(origin: Origin): Boolean {
        if (!engine.requestable(origin)) return false
        val rules = currentRules(origin) ?: return false
        val request = rules.request
        if (request.origin != origin || request.action != ActionClass.READ || request.preset != Preset.READ_ONLY) {
            return false
        }
        return when (engine.evaluate(request, rules.siteRule, rules.sessionRule, rules.relaxation, rules.grants,
            rules.revokedGrantIds)) {
            Decision.ALLOW -> true
            Decision.SESSION_ONLY -> rules.approvedInSession
            else -> false
        }
    }
}

/** The rules are consulted before DNS and again before releasing an exact document to BF3. */
internal class ProvenancePublisherGate(
    private val policy: ProvenancePublisherPolicy?,
    private val supportedDestination: (URI) -> Boolean,
    private val publicDns: (String) -> CompletableFuture<Boolean>,
) {
    fun allows(address: URI): Boolean {
        val effectivePolicy = policy ?: return false
        if (ProvenanceAddresses.publisher(address.toASCIIString()) != address ||
            !supportedDestination(address)) return false
        val origin = Origin.parse("https://${address.host}") ?: return false
        return runCatching { effectivePolicy.permits(origin) }.getOrDefault(false)
    }

    fun <T> read(address: URI, guardedRead: () -> CompletableFuture<T?>): CompletableFuture<T?> {
        if (!allows(address)) return CompletableFuture.completedFuture(null)
        val admission = Any()
        var cancelled = false
        val result = object : CompletableFuture<T?>() {
            override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                synchronized(admission) { cancelled = true }
                return super.cancel(mayInterruptIfRunning)
            }
        }
        val dns = publicDns(address.host)
        result.whenComplete { _, _ -> if (result.isCancelled) dns.cancel(false) }
        dns.whenComplete { public, failure ->
            if (result.isDone) return@whenComplete
            if (failure != null || public != true || !allows(address)) {
                result.complete(null)
            } else {
                try {
                    // Cancellation and handing the document to the guard share one admission point.
                    val request = synchronized(admission) {
                        if (cancelled || result.isDone) null else guardedRead()
                    } ?: return@whenComplete
                    result.whenComplete { _, _ -> if (result.isCancelled) request.cancel(false) }
                    request.whenComplete { value, readFailure ->
                        if (readFailure == null) result.complete(value) else result.completeExceptionally(readFailure)
                    }
                } catch (readFailure: RuntimeException) {
                    result.completeExceptionally(readFailure)
                }
            }
        }
        return result
    }
}

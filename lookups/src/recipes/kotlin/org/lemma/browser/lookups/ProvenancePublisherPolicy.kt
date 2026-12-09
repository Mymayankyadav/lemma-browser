// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.InetAddress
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

/** Trusted, live owner rules. The lookup and the one-use owner upload have distinct action classes. */
class ProvenancePublisherPolicy(
    private val engine: RuleEngine,
    private val currentRules: (Origin, ActionClass) -> Rules?,
) {
    constructor(engine: RuleEngine, readRules: (Origin) -> Rules?) :
        this(engine, { origin, action -> if (action == ActionClass.READ) readRules(origin) else null })

    data class Rules(
        val request: RuleRequest,
        val approvedInSession: Boolean = false,
        val siteRule: ScopedRule? = null,
        val sessionRule: ScopedRule? = null,
        val relaxation: SignedRelaxation? = null,
        val grants: List<SignedSiteGrant> = emptyList(),
        val revokedGrantIds: Set<String> = emptySet(),
    )

    internal fun permits(origin: Origin, provider: Boolean = false): Boolean {
        val rules = binding(origin, ActionClass.READ, Preset.READ_ONLY) ?: return false
        val decision = if (provider) {
            engine.evaluateImageProviderRead(rules.request, rules.siteRule, rules.sessionRule, rules.relaxation)
        } else {
            engine.evaluate(rules.request, rules.siteRule, rules.sessionRule, rules.relaxation, rules.grants,
                rules.revokedGrantIds)
        }
        return decision == Decision.ALLOW || decision == Decision.SESSION_ONLY && rules.approvedInSession
    }

    internal fun permitsLensUploadAfterTap(): Boolean {
        val lens = checkNotNull(Origin.parse("https://lens.google.com"))
        if (!permits(lens, provider = true)) return false
        val rules = binding(lens, ActionClass.UPLOAD, Preset.STANDARD)
            ?: return false
        return when (engine.evaluateLensUploadAfterTap(rules.request, rules.siteRule, rules.sessionRule)) {
            Decision.ALLOW, Decision.ASK_EVERY_TIME -> true
            Decision.SESSION_ONLY -> rules.approvedInSession
            else -> false
        }
    }

    private fun binding(origin: Origin, action: ActionClass, preset: Preset): Rules? {
        if (!engine.requestable(origin)) return null
        val rules = currentRules(origin, action) ?: return null
        return rules.takeIf { it.request.origin == origin && it.request.action == action && it.request.preset == preset }
    }
}

/** A fixed provider is the only kind of read that can use D31's installed provider permission. */
internal class ProvenanceReadGate(
    private val policy: ProvenancePublisherPolicy?,
    private val publicDns: (String) -> CompletableFuture<List<InetAddress>>,
    private val publisherSafe: (URI) -> Boolean,
) {
    fun allowsPublisher(address: URI) = ProvenanceAddresses.publisher(address.toASCIIString()) == address &&
        publisherSafe(address) && permits(address, false)

    fun allowsImage(address: URI) = ProvenanceAddresses.image(address.toASCIIString()) == address && permits(address, false)

    fun allowsEngine(engine: ImageSearchEngine, address: URI) = engine.owns(address) && permits(address, true)

    private fun permits(address: URI, provider: Boolean): Boolean {
        val origin = Origin.parse("https://${address.host}") ?: return false
        return runCatching { policy?.permits(origin, provider) == true }.getOrDefault(false)
    }

    /** Recheck after DNS, at the point that dispatches the exact request to BF3. */
    fun <T> read(address: URI, allows: () -> Boolean, guardedRead: (List<InetAddress>) -> CompletableFuture<T?>):
        CompletableFuture<T?> {
        if (!allows()) return CompletableFuture.completedFuture(null)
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
        dns.whenComplete { peers, failure ->
            if (result.isDone) return@whenComplete
            if (failure != null || peers.isNullOrEmpty() || !peers.all { isPublicPeer(it.address) } || !allows()) {
                result.complete(null)
            } else {
                try {
                    val request = synchronized(admission) {
                        if (cancelled || result.isDone) null else guardedRead(peers)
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

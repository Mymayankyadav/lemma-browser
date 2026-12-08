// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.Preset
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation
import org.lemma.browser.rules.SignedSiteGrant
import java.net.URI
import java.util.concurrent.CompletableFuture

/** Current trusted phone policy, including the existing approval for this exact action and session. */
data class PublicResearchRuleInputs(
    val request: RuleRequest,
    val site: ScopedRule? = null,
    val session: ScopedRule? = null,
    val relaxation: SignedRelaxation? = null,
    val grants: List<SignedSiteGrant> = emptyList(),
    val revokedGrantIds: Set<String> = emptySet(),
    val approvedInSetup: Boolean = false,
)

/**
 * Research cannot grant itself site access. The host supplies its installed engine and fresh
 * authenticated, thread-safe snapshots, just as it does for Drive. A preference or Start tap is
 * not an approval. Evaluation runs on the controller thread, the document worker and Binder workers.
 */
class PublicResearchAccess(
    private val engine: RuleEngine,
    private val readRoutes: PublicResearchReadRoutes,
    private val inputs: (Origin, ActionClass) -> PublicResearchRuleInputs?,
) {
    fun siteOrigin(raw: String): String? = PublicResearchPolicy.siteOrigin(raw)?.takeIf {
        engine.requestable(requireNotNull(Origin.parse(it)))
    }

    fun sourceUrl(raw: String): String? = PublicResearchPolicy.sourceUrl(raw)?.takeIf {
        val uri = URI.create(it)
        engine.requestable(requireNotNull(Origin.parse("${uri.scheme}://${uri.rawAuthority}")))
    }

    fun allows(raw: String): Boolean = try {
        val url = sourceUrl(raw)
        val uri = url?.let(URI::create)
        val origin = uri?.let { Origin.parse("${it.scheme}://${it.rawAuthority}") }
        if (origin == null || !readRoutes.admits(url)) false else {
            val navigate = rules(origin, ActionClass.NAVIGATE)
            val read = rules(origin, ActionClass.READ)
            navigate != null && read != null &&
                read.request.copy(action = ActionClass.NAVIGATE) == navigate.request &&
                permitted(navigate) && permitted(read)
        }
    } catch (_: RuntimeException) {
        false
    }

    internal fun route(url: String): PublicResearchReadRoute? = readRoutes.route(url)

    /** Authorize before IO and again before releasing a result; cancellation reaches the reader. */
    fun <T> read(raw: String, reader: (String) -> CompletableFuture<T>): CompletableFuture<T> {
        val url = sourceUrl(raw)
        if (url == null || !allows(url)) return denied()
        val loading = try { reader(url) } catch (error: RuntimeException) {
            return CompletableFuture<T>().also { it.completeExceptionally(error) }
        }
        val result = CompletableFuture<T>()
        loading.whenComplete { document, failure ->
            when {
                failure != null -> result.completeExceptionally(failure)
                !allows(url) -> result.completeExceptionally(SecurityException("Research source is no longer authorized"))
                else -> result.complete(document)
            }
        }
        result.whenComplete { _, _ -> if (result.isCancelled) loading.cancel(false) }
        return result
    }

    private fun rules(origin: Origin, action: ActionClass) = inputs(origin, action)?.takeIf {
        it.request.origin == origin && it.request.action == action && it.request.preset == Preset.READ_ONLY
    }

    private fun permitted(rules: PublicResearchRuleInputs): Boolean = when (engine.evaluate(
        rules.request, rules.site, rules.session, rules.relaxation, rules.grants, rules.revokedGrantIds,
    )) {
        Decision.ALLOW -> true
        Decision.SESSION_ONLY -> rules.approvedInSetup
        Decision.ASK_EVERY_TIME, Decision.PASSKEY, Decision.BLOCKED -> false
    }

    private fun <T> denied() = CompletableFuture<T>().also {
        it.completeExceptionally(SecurityException("Research source is not authorized for navigation and reading"))
    }
}

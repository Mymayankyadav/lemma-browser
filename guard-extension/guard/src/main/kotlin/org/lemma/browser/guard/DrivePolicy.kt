// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.rules.ActionClass
import org.lemma.browser.rules.Decision
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.rules.RuleRequest
import org.lemma.browser.rules.ScopedRule
import org.lemma.browser.rules.SignedRelaxation

private val methodToken = Regex("[A-Z]{1,16}")
private val gatewayName = Regex("[a-z0-9-]+(?:[.][a-z0-9-]+)+")

/** Exact destination, including its query if present. A rule covers a single HTTP method. */
data class RequestRoute(val method: String, val url: String) {
    init {
        require(methodToken.matches(method)) { "Invalid HTTP method" }
        require(networkOrigin(url, setOf("https", "http")) != null) { "Invalid request route" }
    }
}

data class GuardedRoute(val request: RequestRoute, val action: ActionClass)

/** The host supplies its active session, trusted route classifications and installed B11 policy. */
class DrivePolicy(
    private val rules: RuleEngine,
    private val session: RuleRequest,
    safeRequests: Collection<RequestRoute> = emptyList(),
    guardedRequests: Collection<GuardedRoute> = emptyList(),
    extraGatewayHosts: Collection<String> = emptyList(),
    private val siteRule: (ActionClass) -> ScopedRule? = { null },
    private val sessionRule: (ActionClass) -> ScopedRule? = { null },
    private val relaxation: (ActionClass) -> SignedRelaxation? = { null },
) {
    internal val site = session.origin.value
    private val safe = safeRequests.toSet()
    private val guarded = guardedRequests.associateBy { it.request }
    private val gateways = extraGatewayHosts.toSet()

    init {
        require(safe.size <= 128 && guarded.size <= 128 && gateways.size <= 128) { "Too many guard entries" }
        require(guardedRequests.size == guarded.size) { "Duplicate guarded route" }
        require(gateways.all { it.length <= 253 && gatewayName.matches(it) }) { "Invalid gateway host" }
    }

    internal fun configuration() = JSONObject()
        .put("site", site)
        .put("safe", JSONArray(safe.map { route(it) }))
        .put("guarded", JSONArray(guarded.values.map { route(it.request).put("action", it.action.wireName) }))
        .put("gatewayHosts", JSONArray(gateways.toList()))

    internal fun evaluate(initiator: String?, destination: String?, wireAction: String?): Decision {
        if (initiator != site || destination != site) return Decision.BLOCKED
        val action = ActionClass.entries.firstOrNull { it.wireName == wireAction } ?: return Decision.BLOCKED
        return rules.evaluate(session.copy(action = action), siteRule(action), sessionRule(action), relaxation(action))
    }

    private fun route(route: RequestRoute) = JSONObject().put("method", route.method).put("url", route.url)
}

internal fun networkOrigin(raw: String, schemes: Set<String>): String? {
    if (raw.length !in 1..4096 || raw.any { it !in '!'..'~' || it == '\\' }) return null
    val uri = try {
        URI(raw)
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    val host = uri.host ?: return null
    if (uri.scheme !in schemes || uri.rawUserInfo != null || uri.rawFragment != null ||
        uri.port !in -1..65535 || uri.port == 0 || uri.normalize() != uri
    ) return null
    return "${uri.scheme}://${host}" + if (uri.port == -1) "" else ":${uri.port}"
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.StepContext
import org.lemma.browser.agent.classify.ClassifiedAction
import org.lemma.browser.agent.classify.DriveClassifier
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Shared by setup, the run controller and the B20 guarded lookup entry point. */
object PublicResearchPolicy {
    private val rules by lazy { RuleEngine(RuleDefaults.bundled()) }
    private val classifier = DriveClassifier()
    private val pathSeparator = Regex("%(?:2f|5c|25)", RegexOption.IGNORE_CASE)
    private val percent = Regex("%([a-fA-F0-9]{2})")
    private val credentials = setOf(
        "access_token", "api_key", "apikey", "auth", "authorization", "code", "oauth_token", "otp",
        "password", "pin", "refresh_token", "session", "session_id", "sid", "signature", "token",
    )
    private val writeKeys = setOf("add_to_cart", "charge", "checkout", "delete", "remove", "submit", "unsubscribe")
    private val writeValues = setOf("add", "charge", "delete", "patch", "post", "put", "remove", "send", "submit", "update")
    private val actionKeys = setOf("action", "method", "op", "operation")

    fun siteOrigin(raw: String): String? {
        val candidate = raw.trim()
        val uri = parse(if ("://" in candidate) candidate else "https://$candidate") ?: return null
        if (uri.rawPath !in setOf("", "/") || uri.rawQuery != null || uri.rawFragment != null) return null
        return origin(uri)?.value
    }

    fun sourceUrl(raw: String): String? {
        val uri = parse(raw.trim()) ?: return null
        val sourceOrigin = origin(uri) ?: return null
        val rawPath = uri.rawPath.ifEmpty { "/" }
        if (pathSeparator.containsMatchIn(rawPath) || uri.path.any(Char::isISOControl)) return null
        val rawQuery = uri.rawQuery
        if (rawQuery != null && (uri.query.any(Char::isISOControl) || rawQuery.split('&', ';').any(::unsafeParameter))) {
            return null
        }

        val path = canonicalPercent(rawPath)
        val query = rawQuery?.let(::canonicalPercent)?.replace("'", "%27")
        val canonical = try {
            URI(sourceOrigin.value + path + (query?.let { "?$it" } ?: "")).normalize()
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        if (canonical.path.split('/').any { it == "." || it == ".." }) return null
        val step = DriveStep.Navigate(canonical)
        if (classifier.classify(StepContext(step, "research", canonical, canonical)) != ClassifiedAction.NAVIGATE) return null
        return canonical.toASCIIString().takeIf { it.length <= 2_048 }
    }

    private fun canonicalPercent(value: String): String = percent.replace(value) { part ->
        val char = part.groupValues[1].toInt(16).toChar()
        if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~") char.toString()
        else part.value.uppercase(Locale.ROOT)
    }

    private fun unsafeParameter(parameter: String): Boolean {
        val name = decode(parameter.substringBefore('='))
        if (name in credentials || name in writeKeys) return true
        return name in actionKeys && decode(parameter.substringAfter('=', "")) in writeValues
    }

    private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        .lowercase(Locale.ROOT).replace('-', '_')

    private fun parse(raw: String): URI? {
        if (raw.length !in 1..2_048 || raw.any { it !in '!'..'~' || it == '\\' }) return null
        return try {
            URI(raw)
        } catch (_: java.net.URISyntaxException) {
            null
        }
    }

    private fun origin(uri: URI): Origin? {
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.port !in -1..65_535 ||
            uri.port == 0
        ) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
        if (host.endsWith(".localhost") || host.endsWith(".local")) return null
        val port = if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
        return Origin.parse("https://$host$port")?.takeIf(rules::requestable)
    }
}

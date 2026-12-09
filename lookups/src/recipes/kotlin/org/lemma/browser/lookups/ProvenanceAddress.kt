// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.lemma.browser.rules.Origin
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine

/** Public reverse-image search accepts only an anonymously verified, unparameterized HTTPS image. */
class PublicImageUrl private constructor(val uri: URI) {
    companion object {
        fun canVerify(address: String?): Boolean = ProvenanceAddresses.image(address) != null

        fun verify(address: String?, anonymouslyReachable: (URI) -> Boolean): PublicImageUrl? {
            val uri = ProvenanceAddresses.image(address) ?: return null
            return uri.takeIf(anonymouslyReachable)?.let(::PublicImageUrl)
        }
    }
}

/** Origin check for the owner-visible surface. Receiving a local map never authorizes a request. */
fun allowsImageProvenancePage(address: String?): Boolean {
    val uri = runCatching { URI(address ?: return false) }.getOrNull() ?: return false
    if (uri.scheme !in setOf("http", "https") || uri.rawUserInfo != null) return false
    val host = uri.host?.lowercase(java.util.Locale.ROOT)?.trimEnd('.') ?: return false
    val origin = Origin.parse("https://$host")
    return origin == null || ProvenanceAddresses.requestable(origin)
}

enum class ImageSearchEngine(private val endpoint: String, private val parameter: String) {
    GOOGLE_LENS("https://lens.google.com/uploadbyurl", "url"),
    BING("https://www.bing.com/images/searchbyimage?cbir=sbi", "imgurl"),
    TINEYE("https://tineye.com/search?sort=crawl_date&order=asc", "url"),
    YANDEX("https://yandex.com/images/search?rpt=imageview", "url");

    fun search(image: PublicImageUrl): URI {
        val encoded = URLEncoder.encode(image.uri.toASCIIString(), StandardCharsets.UTF_8.name())
        val separator = if ('?' in endpoint) '&' else '?'
        return URI.create("$endpoint$separator$parameter=$encoded")
    }

    internal fun owns(uri: URI): Boolean {
        if (ProvenanceAddresses.document(uri.toASCIIString()) != uri) return false
        return when (this) {
            GOOGLE_LENS -> uri.host == "lens.google.com" && uri.path in setOf("/uploadbyurl", "/search") ||
                uri.host == "www.google.com" && uri.path == "/search" &&
                uri.rawQuery.orEmpty().split('&').contains("udm=26")
            BING -> uri.host == "www.bing.com" && uri.path in setOf("/images/searchbyimage", "/images/search")
            TINEYE -> uri.host == "tineye.com" && TINEYE_PATH.matches(uri.path)
            YANDEX -> uri.host == "yandex.com" && uri.path == "/images/search"
        }
    }

    internal fun imageParameter(uri: URI): URI? = uri.rawQuery.orEmpty().split('&')
        .firstOrNull { it.substringBefore('=') == parameter }
        ?.substringAfter('=')?.let { java.net.URLDecoder.decode(it, StandardCharsets.UTF_8.name()) }
        ?.let(ProvenanceAddresses::image)

    companion object {
        private val TINEYE_PATH = Regex("/search(?:/[a-zA-Z0-9_-]{1,100})?")
    }
}

internal object ProvenanceAddresses {
    private val rules by lazy { RuleEngine(RuleDefaults.bundled()) }
    private val nonPublicSuffixes = setOf("example", "internal", "invalid", "lan", "local", "localhost", "onion", "test")
    private val ambiguousPath = Regex("%(?:0[0-9a-f]|1[0-9a-f]|25|2e|2f|5c|7f)", RegexOption.IGNORE_CASE)

    fun requestable(origin: Origin): Boolean = rules.requestable(origin)

    fun document(raw: String?): URI? {
        if (raw == null || raw.length !in 1..2048 || raw.any { it !in '!'..'~' || it == '\\' }) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.rawFragment != null || uri.port != -1 ||
            host.substringAfterLast('.') in nonPublicSuffixes || uri.normalize() != uri ||
            ambiguousPath.containsMatchIn(uri.rawPath.orEmpty())
        ) return null
        val origin = Origin.parse("https://$host") ?: return null
        if (uri.rawAuthority != host || !requestable(origin)) return null
        // Gecko normalizes a bare origin to '/' before its exact-URL guard compares the request.
        return if (uri.rawPath.isNullOrEmpty()) URI("https://$host/${uri.rawQuery?.let { "?$it" }.orEmpty()}") else uri
    }

    fun image(raw: String?): URI? = document(raw?.takeIf { it.length <= 720 })
        ?.takeIf { it.rawQuery == null && it.rawPath != "/" }

    // Publisher links from evidence cannot carry image/credential tokens or cross into account and write flows.
    fun publisher(raw: String?): URI? = document(raw)?.takeIf {
        it.rawQuery == null && it.path.split('/').none { part -> part.lowercase() in blockedPublisherSegments }
    }

    private val blockedPublisherSegments = setOf(
        "account", "admin", "api", "cart", "checkout", "delete", "login", "logout", "pay", "payment", "register", "signin",
        "signup", "subscribe", "unsubscribe", "upload",
    )
}

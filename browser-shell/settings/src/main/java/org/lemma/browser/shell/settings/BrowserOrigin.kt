// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import java.net.IDN
import java.net.InetAddress
import java.net.URI
import java.util.Collections
import java.util.Locale
import org.lemma.browser.shell.features.geckoWebAddress
import org.lemma.browser.shell.webAddress

/** A web origin including its scheme and any non-default port. Paths and credentials cannot become exceptions. */
class BrowserOrigin private constructor(val scheme: String, val host: String, val port: Int?) {
    val value: String = buildString {
        append(scheme).append("://")
        if (':' in host) append('[').append(host).append(']') else append(host)
        if (port != null) append(':').append(port)
    }

    override fun equals(other: Any?): Boolean = other is BrowserOrigin && value == other.value
    override fun hashCode(): Int = value.hashCode()
    override fun toString(): String = value

    companion object {
        fun parse(raw: String?): BrowserOrigin? = parse(raw) { host -> geckoWebAddress("https://$host")?.host }

        /** The injected encoder lets JVM tests exercise the parser; production uses Gecko's UTS46 rules. */
        internal fun parse(raw: String?, encodeDisplayHost: (String) -> String?): BrowserOrigin? {
            val uri = raw?.let { runCatching { URI(it.trim()) }.getOrNull() } ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            val defaultPort = when (scheme) {
                "http" -> 80
                "https" -> 443
                else -> return null
            }
            val authority = uri.rawAuthority ?: return null
            if (authority.any { it == '@' || it == '%' }) return null
            val ipv6 = authority.startsWith('[')
            val rawHost = if (ipv6) authority.substringAfter('[').substringBefore(']')
                else authority.substringBefore(':')
            val portSuffix = if (ipv6) authority.substringAfter(']', "") else authority.removePrefix(rawHost)
            val port = if (portSuffix.isEmpty()) null else {
                if (!portSuffix.startsWith(':')) return null
                val digits = portSuffix.drop(1)
                if (digits.isEmpty() || digits.any { it !in '0'..'9' }) return null
                digits.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            }
            val host = if (ipv6) ipv6Host(rawHost) else domainHost(rawHost, encodeDisplayHost)
            val origin = BrowserOrigin(scheme, host ?: return null, port?.takeUnless { it == defaultPort })
            // The permission bridge uses java.net.URI.getHost too. Reject unsupported hosts before
            // they can enter preferences and trigger an exception from a synchronous UI observer.
            return origin.takeIf { webAddress(it.value) != null }
        }

        /** A bare hostname entered in the HTTPS-Only editor means its default HTTP origin. */
        fun fromExceptionInput(raw: String, defaultScheme: String = "http"): BrowserOrigin? {
            val input = raw.trim()
            return if ("://" in input) parse(input)
            else input.takeIf { it.none { char -> char in "/?#@" } }?.let { parse("$defaultScheme://$it") }
        }

        private fun domainHost(raw: String, encodeDisplayHost: (String) -> String?): String? {
            // java.net.IDN implements transitional IDNA2003 (straße becomes strasse). Only use its
            // ASCII syntax checks after the same nontransitional encoder used for Gecko display URLs.
            val encoded = if (raw.any { it.code >= 128 }) encodeDisplayHost(raw) ?: return null else raw
            if (encoded.any { it.code >= 128 }) return null
            val ascii = runCatching { IDN.toASCII(encoded, IDN.USE_STD3_ASCII_RULES) }.getOrNull()
                ?.lowercase(Locale.ROOT)?.takeUnless { it.isEmpty() || it == "." || it.length > 254 }
                ?: return null
            val labels = ascii.removeSuffix(".").split('.')
            val last = labels.last()
            // Reject ambiguous numeric host spellings that a browser may reinterpret as IPv4.
            if (last.all { it in '0'..'9' } || last.matches(hexNumber)) {
                return labels.takeIf { it.size == 4 && it.all { label ->
                    label.toIntOrNull()?.let { number -> number in 0..255 && label == number.toString() } == true
                } }?.joinToString(".")
            }
            return ascii
        }

        private fun ipv6Host(raw: String): String? {
            if (':' !in raw || !raw.matches(ipv6Literal)) return null
            // URI has already checked the bracketed address syntax. This numeric conversion cannot resolve DNS.
            val bytes = runCatching { InetAddress.getByName(raw).address }.getOrNull() ?: return null
            val ipv6 = if (bytes.size == 4) ByteArray(10) + byteArrayOf(-1, -1) + bytes else bytes
            val groups = ipv6.toList().chunked(2).map { (high, low) ->
                ((high.toInt() and 0xff) shl 8) or (low.toInt() and 0xff)
            }
            val longest = groups.indices.filter { groups[it] == 0 }
                .map { start -> start to groups.drop(start).takeWhile { it == 0 }.size }
                .maxByOrNull { it.second }
            fun hex(pieces: List<Int>) = pieces.joinToString(":") { it.toString(16) }
            return if (longest == null || longest.second == 1) hex(groups)
                else "${hex(groups.take(longest.first))}::${hex(groups.drop(longest.first + longest.second))}"
        }

        private val hexNumber = Regex("0x[0-9a-f]*")
        private val ipv6Literal = Regex("[0-9a-fA-F:.]+")
    }
}

/** Immutable exact origins. A rule never matches sibling hosts, a different scheme, or another port. */
class OriginExceptions private constructor(origins: Set<BrowserOrigin>) {
    val origins: Set<BrowserOrigin> = Collections.unmodifiableSet(origins)

    operator fun contains(origin: BrowserOrigin): Boolean = origin in origins
    fun containsUrl(url: String?): Boolean = BrowserOrigin.parse(url)?.let { it in origins } == true
    fun add(origin: BrowserOrigin): OriginExceptions = OriginExceptions(origins + origin)
    fun remove(origin: BrowserOrigin): OriginExceptions = OriginExceptions(origins - origin)

    override fun equals(other: Any?): Boolean = other is OriginExceptions && origins == other.origins
    override fun hashCode(): Int = origins.hashCode()

    companion object {
        val EMPTY = OriginExceptions(emptySet())

        internal fun read(values: Iterable<*>, scheme: String?): OriginExceptions = OriginExceptions(
            values.mapNotNullTo(linkedSetOf()) { raw ->
                BrowserOrigin.parse(raw as? String)?.takeIf { scheme == null || it.scheme == scheme }
            },
        )
    }
}

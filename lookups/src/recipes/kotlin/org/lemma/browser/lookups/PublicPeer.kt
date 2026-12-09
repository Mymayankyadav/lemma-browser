// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

/** Used on the resolved answers and on the actual connection peer. */
internal fun isPublicPeer(bytes: ByteArray): Boolean {
    if (bytes.size != 4 && bytes.size != 16) return false
    val a = bytes[0].toInt() and 0xff
    val b = bytes[1].toInt() and 0xff
    val c = bytes[2].toInt() and 0xff
    if (bytes.size == 4) return a !in setOf(0, 10, 127) && a < 224 &&
        !(a == 100 && b in 64..127 || a == 169 && b == 254 || a == 172 && b in 16..31 ||
            a == 192 && (b == 168 || b == 0 && c in setOf(0, 2) || b == 88 && c == 99) ||
            a == 198 && (b in 18..19 || b == 51 && c == 100) || a == 203 && b == 0 && c == 113)
    val d = bytes[3].toInt() and 0xff
    return a in 0x20..0x3f && !(a == 0x20 && (b == 2 || b == 1 && (c <= 1 || c == 0x0d && d == 0xb8)))
}

/** The browser's actual connected peer must be the one selected before guard admission. */
internal fun acceptsProvenanceResponse(
    address: String, pinned: ByteArray, url: String?, peer: String?, status: Int, mime: String?, cached: Boolean,
    image: Boolean,
): Boolean {
    if (url != address || status !in 200..299 || cached || !isPublicPeer(pinned) || peer == null) return false
    // Reject names before InetAddress sees them. Resolving a hostname here could create another unchecked request.
    val actual = when {
        ipv4Literal.matches(peer) -> {
            val octets = peer.split('.').map(String::toInt)
            if (octets.any { it > 255 }) return false
            ByteArray(4) { octets[it].toByte() }
        }
        ':' in peer && ipv6Literal.matches(peer) ->
            runCatching { java.net.InetAddress.getByName(peer).address }.getOrNull() ?: return false
        else -> return false
    }
    return actual.contentEquals(pinned) && if (image) mime in imageTypes else mime == "text/html"
}

private val ipv4Literal = Regex("""[0-9]{1,3}(?:\.[0-9]{1,3}){3}""")
private val ipv6Literal = Regex("""[a-fA-F0-9:]{2,39}""")
private val imageTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif",
    "image/apng", "image/bmp", "image/svg+xml", "image/x-icon", "image/vnd.microsoft.icon")

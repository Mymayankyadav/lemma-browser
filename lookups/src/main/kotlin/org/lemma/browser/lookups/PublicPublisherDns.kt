// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import java.net.InetAddress

/** Early DNS rejection for the guarded reader's fixed public reference origins. */
internal fun hasPublicPublisherDns(host: String): Boolean = runCatching {
    val addresses = InetAddress.getAllByName(host)
    addresses.isNotEmpty() && addresses.all { isPublic(it.address) }
}.getOrDefault(false)

private fun isPublic(bytes: ByteArray): Boolean {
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

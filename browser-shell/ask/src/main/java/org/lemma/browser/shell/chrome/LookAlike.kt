// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import java.net.IDN
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import org.lemma.browser.shell.history.HistoryAddressVisits
import org.lemma.browser.shell.webAddress

/** Local evidence for the warning sheet. Unknown history cannot support a claim about past visits. */
internal data class NameEvidence(
    val similarHost: String? = null,
    val similarVisits: Long = 0,
    val visited: Boolean? = null,
)

/** Compare only host names. A resemblance explains a warning and grants no navigation authority. */
internal object LookAlike {
    private class Visits(var count: Long = 0, var latest: Long = Long.MIN_VALUE)
    private val marks = Regex("\\p{M}+")
    private val forms = mapOf(
        'а' to 'a', 'α' to 'a', 'с' to 'c', 'ϲ' to 'c', 'е' to 'e', 'ε' to 'e',
        'і' to 'i', 'ι' to 'i', 'ј' to 'j', 'κ' to 'k', 'к' to 'k', '1' to 'l',
        '0' to 'o', 'ο' to 'o', 'о' to 'o', 'р' to 'p', 'ρ' to 'p', 'ѕ' to 's',
        'τ' to 't', 'υ' to 'u', 'ν' to 'v', 'х' to 'x', 'χ' to 'x', 'у' to 'y',
    )

    /** Supply the complete Personal shortcutVisits query, not the limited DNS suggestion list. */
    fun check(address: String?, privateMode: Boolean, history: () -> List<HistoryAddressVisits>?): NameEvidence {
        if (privateMode) return NameEvidence()
        val wanted = address?.let(::site) ?: return NameEvidence()
        val rows = history() ?: return NameEvidence()
        val bySite = mutableMapOf<String, Visits>()
        var complete = true
        for (row in rows) {
            val name = site(row.address)
            if (name == null || row.visits <= 0) {
                complete = false
                continue
            }
            val visits = bySite.getOrPut(name) { Visits() }
            if (row.visits > Long.MAX_VALUE - visits.count) return NameEvidence()
            visits.count += row.visits
            visits.latest = maxOf(visits.latest, row.latestVisit)
        }
        val visited = if (wanted in bySite) true else if (complete) false else null
        val target = shape(wanted)
        val match = bySite.asSequence().filter { (name, _) ->
            name != wanted && resembles(target, shape(name))
        }.minWithOrNull(
            compareByDescending<Map.Entry<String, Visits>> { it.value.count }
                .thenByDescending { it.value.latest }.thenBy { it.key },
        )
        return NameEvidence(match?.key, match?.value?.count ?: 0, visited)
    }

    /** A display URL can contain a Unicode host. Reject ambiguous conversions and credentials.
     * Return ASCII for display so a page title, directional mark or path cannot pose as the name. */
    private fun site(address: String): String? {
        val host = webAddress(address)?.host ?: run {
            val uri = runCatching { URI(address) }.getOrNull() ?: return null
            val authority = uri.rawAuthority?.takeUnless { '@' in it } ?: return null
            val raw = authority.substringBefore(':').lowercase(Locale.ROOT)
            if (raw.all { it.code < 128 }) return null
            val ascii = runCatching { IDN.toASCII(raw, IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return null
            if (IDN.toUnicode(ascii) != Normalizer.normalize(raw, Normalizer.Form.NFC)) return null
            webAddress(uri.scheme + "://" + ascii + authority.drop(raw.length))?.host ?: return null
        }
        val name = host.lowercase(Locale.ROOT).removeSuffix(".")
        if (name.length !in 3..253 || ':' in name || '.' !in name || name.substringAfterLast('.').all(Char::isDigit))
            return null
        return if (name.startsWith("www.") && name.count { it == '.' } > 1) name.drop(4) else name
    }

    private fun shape(name: String): String {
        val decoded = if ("xn--" in name) IDN.toUnicode(name).lowercase(Locale.ROOT) else name
        val plain = Normalizer.normalize(decoded, Normalizer.Form.NFKD).replace(marks, "")
        return buildString { plain.forEach { append(forms[it] ?: it) } }
            .replace("rn", "m").replace("vv", "w")
    }

    private fun resembles(first: String, second: String): Boolean {
        if (first == second) return true
        val a = first.substringBeforeLast('.')
        val b = second.substringBeforeLast('.')
        if (a == b) return true
        if (first.substringAfterLast('.') != second.substringAfterLast('.')) return false
        if (a.removeSuffix("-login") == b || b.removeSuffix("-login") == a) return true
        if (a.substringBeforeLast('.', "") != b.substringBeforeLast('.', "")) return false
        return oneEdit(a.substringAfterLast('.'), b.substringAfterLast('.'))
    }

    private fun oneEdit(a: String, b: String): Boolean {
        val at = a.commonPrefixWith(b).length
        return when (a.length - b.length) {
            1 -> a.drop(at + 1) == b.drop(at)
            -1 -> b.drop(at + 1) == a.drop(at)
            0 -> a.drop(at + 1) == b.drop(at + 1) ||
                at + 1 < a.length && a[at] == b[at + 1] && a[at + 1] == b[at] && a.drop(at + 2) == b.drop(at + 2)
            else -> false
        }
    }
}

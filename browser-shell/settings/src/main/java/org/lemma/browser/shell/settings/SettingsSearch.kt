// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import java.text.Normalizer
import java.util.Locale

internal class SettingsSearch(query: CharSequence) {
    private val terms = words(query)

    fun matches(title: String, group: String, value: String, keywords: List<String> = emptyList()): Boolean {
        if (terms.isEmpty()) return true
        val vocabulary = (listOf(title, group, value) + keywords).flatMap(::words)
        return terms.all { term -> vocabulary.any { item -> item.startsWith(term) } }
    }

    private fun words(text: CharSequence): List<String> = Normalizer.normalize(text, Normalizer.Form.NFKD)
        .lowercase(Locale.ROOT)
        .replace(combiningMarks, "")
        .split(wordBoundary)
        .filter(String::isNotEmpty)

    private companion object {
        val combiningMarks = Regex("\\p{M}+")
        val wordBoundary = Regex("[^\\p{L}\\p{N}]+")
    }
}

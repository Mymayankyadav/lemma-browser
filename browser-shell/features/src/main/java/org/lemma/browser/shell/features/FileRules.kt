// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import java.util.Locale

internal enum class Fit { OK, WRONG_KIND, TOO_LARGE, UNKNOWN }

internal class FileRules(requested: List<String>, val largest: Long?) {
    val kinds = requested.map { it.trim().lowercase(Locale.ROOT) }.filter(String::isNotEmpty).distinct()

    fun accepts(name: String, mime: String): Boolean {
        val type = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
        return kinds.isEmpty() || kinds.any { kind ->
            when {
                kind == "*/*" -> true
                kind.startsWith('.') -> name.endsWith(kind, ignoreCase = true)
                kind.endsWith("/*") -> type.startsWith(kind.dropLast(1))
                else -> kind == type
            }
        }
    }

    fun check(name: String, mime: String, size: Long): Fit = when {
        !accepts(name, mime) -> Fit.WRONG_KIND
        size < 0 -> Fit.UNKNOWN
        largest != null && size > largest -> Fit.TOO_LARGE
        else -> Fit.OK
    }

    fun <T> fittingFirst(files: List<T>, check: (T) -> Fit): List<T> =
        files.sortedBy { check(it) != Fit.OK }
}

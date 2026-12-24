// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** Only the two versions from a verified replacement on the selected Personal tab may be compared. */
internal object TaskFileInputs {
    fun replacement(prior: DecisionRequest, live: DriveTaskSnapshot?, now: Instant): DecisionRequest? {
        if (live == null || prior.profile != TabProfileKind.PERSONAL ||
            live.liveTabs.lastOrNull()?.ref != prior.tabRef || prior.fileRef.isNullOrBlank() ||
            !name(prior.file) || (prior.fileVersion ?: 0) <= 0) return null
        return DecisionBinding.replacement(prior, live, now)?.takeIf {
            it.fileRef == prior.fileRef && name(it.file) && (it.fileVersion ?: 0) > checkNotNull(prior.fileVersion)
        }
    }

    fun matches(pair: DriveVersionPair, prior: DecisionRequest, next: DecisionRequest): Boolean {
        fun valid(input: DriveFileVersion, request: DecisionRequest) =
            name(input.name) && input.name == request.file && input.version > 0 &&
                input.version == request.fileVersion && ((input.text == null) != (input.pdf == null))
        return valid(pair.before, prior) && valid(pair.after, next) &&
            pair.before.version < pair.after.version && (pair.before.pdf == null) == (pair.after.pdf == null)
    }

    fun sourceMatches(line: DriveSourceLine, source: DriveFileVersion): Boolean =
        name(line.file) && source.name == line.file && source.version > 0 && line.page > 0 &&
            ((source.pdf != null && source.text == null) ||
                (source.text != null && source.pdf == null && line.page == 1))

    fun sources(lines: List<DriveSourceLine>) = lines.filter {
        it.text.isNotBlank() && name(it.file) && it.page > 0
    }

    private fun name(value: String?): Boolean = !value.isNullOrBlank() &&
        value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
}

internal data class ComparedLine(val before: String?, val after: String?)

/** Align additions and removals by common lines. Large changes stay complete without a quadratic allocation. */
internal fun compareLines(before: String, after: String): List<ComparedLine> {
    fun split(text: String) = if (text.isEmpty()) emptyList() else text.lines()
    val a = split(before)
    val b = split(after)
    return buildList {
        var i = 0
        var j = 0
        fun same() { add(ComparedLine(a[i++], b[j++])) }
        while (i < a.size && j < b.size && a[i] == b[j]) same()
        var endA = a.size
        var endB = b.size
        while (endA > i && endB > j && a[endA - 1] == b[endB - 1]) {
            endA--
            endB--
        }
        fun gap(x: Int, y: Int) {
            while (i < x || j < y)
                add(ComparedLine(if (i < x) a[i++] else null, if (j < y) b[j++] else null))
        }
        val start = i
        val width = endB - j + 1
        val cells = (endA - i + 1L) * width
        if (i < endA && j < endB && cells <= 2_000_000) {
            val count = IntArray(cells.toInt())
            fun at(x: Int, y: Int) = (x - start) * width + y - start
            for (x in endA - 1 downTo i) for (y in endB - 1 downTo j) {
                count[at(x, y)] = if (a[x] == b[y]) 1 + count[at(x + 1, y + 1)]
                    else maxOf(count[at(x + 1, y)], count[at(x, y + 1)])
            }
            var x = i
            var y = j
            while (x < endA && y < endB) {
                if (a[x] == b[y]) {
                    gap(x, y)
                    same()
                    x++
                    y++
                } else if (count[at(x + 1, y)] >= count[at(x, y + 1)]) x++ else y++
            }
        }
        gap(endA, endB)
        while (i < a.size) same()
    }
}

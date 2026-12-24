// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.max

/** Only a fact leaves the read. The caller supplies the local calendar day once for the entire group. */
internal object PageFact {
    private val closing = Regex("""\b(?:deadline|closing\s+date|closes|close\s+on|apply\s+by|last\s+day|due|until)\b""", RegexOption.IGNORE_CASE)
    private val months = Month.entries.flatMap { month ->
        listOf(TextStyle.FULL, TextStyle.SHORT).map { month.getDisplayName(it, Locale.ENGLISH).lowercase() to month }
    }.toMap() + ("sept" to Month.SEPTEMBER)
    private val monthNames = months.keys.joinToString("|")
    private val date = Regex(
        """(?<![\p{L}\d])(?:(\d{4})-(\d{2})-(\d{2})|(\d{1,2})([./])(\d{1,2})\5(\d{4})|(?:(\d{1,2})\s+($monthNames)|($monthNames)\s+(\d{1,2}))(?:,?\s+(\d{4}))?)(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private const val MONEY = """(?:\p{Sc}|INR|Rs\.?|USD|EUR|GBP|JPY|AUD|CAD|CHF|CNY|HKD|NZD|SGD|AED|PKR|BDT|ZAR)"""
    private const val NUMBER = """\d+(?:[,.]\d+)*"""
    private val price = Regex("""(?<![\p{L}\d])(?:$MONEY\s*$NUMBER|$NUMBER\s*$MONEY)(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val number = Regex("""(?<![\p{L}\d])$NUMBER(?![\p{L}\d])""")
    private val word = Regex("""[\p{L}\p{N}]+""")
    data class Candidate(val span: IntRange, val value: String)

    private fun parse(match: MatchResult, today: LocalDate): LocalDate? {
        val parts = match.groupValues
        fun day(year: Int, month: Int, date: Int) =
            runCatching { LocalDate.of(year, month, date) }.getOrNull()?.takeIf { year > 0 }
        if (parts[1].isNotEmpty()) return day(parts[1].toInt(), parts[2].toInt(), parts[3].toInt())
        if (parts[4].isNotEmpty()) return day(parts[7].toInt(), parts[6].toInt(), parts[4].toInt())
        val month = months[(parts[9] + parts[10]).lowercase()]?.value ?: return null
        val n = (parts[8] + parts[11]).toInt()
        parts[12].toIntOrNull()?.let { return day(it, month, n) }
        for (year in today.year..today.year + 8) {
            day(year, month, n)?.takeIf { it >= today }?.let { return it }
        }
        return null
    }

    fun value(text: String, what: String, near: String?, today: LocalDate): String? =
        find(text, what, near, today)?.value

    fun find(text: String, what: String, near: String?, today: LocalDate): Candidate? {
        if (what == "price") return price.find(text)?.let { Candidate(it.range, it.value) }
        val anchor = when (what) {
            "date" -> closing
            "word" -> if (near.isNullOrBlank()) return null else
                Regex("""(?<![\p{L}\d])${Regex.escape(near.trim())}(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
            else -> return null
        }
        val markers = anchor.findAll(text).iterator()
        var after = if (markers.hasNext()) markers.next().range else return null
        var last: IntRange? = null
        val values = date.findAll(text).mapNotNull { match ->
            parse(match, today)?.let { Candidate(match.range, it.toString()) }
        }.toMutableList()
        if (what == "word") {
            // A number inside a date or currency amount must not hide the complete fact.
            values += price.findAll(text).map { Candidate(it.range, it.value) }
            values += number.findAll(text).map { Candidate(it.range, it.value) }
            values.sortWith(compareBy<Candidate> { it.span.first }.thenByDescending { it.span.last })
        }
        var best: Candidate? = null
        var distance = 81
        var consumed = -1
        for ((span, value) in values) {
            if (span.first <= consumed) continue
            consumed = span.last
            while (after.last < span.first) {
                last = after
                if (!markers.hasNext()) break
                after = markers.next().range
            }
            val before = last?.let { span.first - it.last - 1 } ?: Int.MAX_VALUE
            val next = if (after.first > span.last) after.first - span.last - 1 else Int.MAX_VALUE
            val gap = minOf(before, next)
            if (gap < distance) {
                distance = gap
                best = Candidate(span, value)
            }
        }
        return best
    }

    /** Sorted, fixed-size word fingerprints keep repetitions but discard the text and word order. */
    fun signature(text: String): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val values = word.findAll(text).map { ByteBuffer.wrap(digest.digest(it.value.lowercase().toByteArray())).long }
            .toList().sorted()
        return ByteBuffer.allocate(values.size * 8).apply { values.forEach { putLong(it) } }.array()
    }

    fun changed(before: ByteArray, after: ByteArray): Boolean {
        val left = ByteBuffer.wrap(before).asLongBuffer()
        val right = ByteBuffer.wrap(after).asLongBuffer()
        val count = max(left.remaining(), right.remaining())
        var same = 0
        while (left.hasRemaining() && right.hasRemaining()) {
            val a = left[left.position()]
            val b = right[right.position()]
            if (a == b) same++
            if (a <= b) left.get()
            if (a >= b) right.get()
        }
        return (count - same) * 100 > count * 2
    }
}

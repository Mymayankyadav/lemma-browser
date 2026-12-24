// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import java.text.BreakIterator
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** Only the sentence naming the date becomes the task title. No model or page request. */
internal data class AnswerDate(val day: LocalDate, val sentence: String) {
    fun words(today: LocalDate): String = if (today.year == day.year && today.month == day.month) {
        "the " + ordinal(day.dayOfMonth)
    } else {
        day.dayOfMonth.toString() + " " + day.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }

    companion object {
        private val months = Month.values().associateBy { it.name.take(3) }
        private val month = Month.values().joinToString("|", "(?:", "|Sept)") {
            if (it == Month.MAY) it.name else it.name.take(3) + "(?:" + it.name.drop(3) + ")?"
        }
        private const val number = """[0-9]{1,2}(?:st|nd|rd|th)?"""
        private const val year = """(?:,?\s+([0-9]{4}))?"""
        private val date = Regex(
            """(?<![\p{L}\p{N}_/])(?:([0-9]{4}-[0-9]{2}-[0-9]{2})|""" +
                "($number)\\s+(?:of\\s+)?($month)\\.?$year|" +
                "($month)\\.?\\s+($number)$year|" +
                "(?:on|by|the|until|before)\\s+([0-9]{1,2}(?:st|nd|rd|th))(?!\\s+(?:of\\s+)?$month\\b)|" +
                """(tomorrow|today|yesterday))\b""",
            RegexOption.IGNORE_CASE
        )
        private val weekday = Regex(
            """\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
            RegexOption.IGNORE_CASE
        )
        private val several = Regex(
            """(?<![0-9]-)\b$number\s*(?:[–—-]|and|or|to|through)\s*(?:the\s+)?$number\b""",
            RegexOption.IGNORE_CASE
        )
        private val ambiguous = Regex("""\b[0-9]{1,2}/[0-9]{1,2}(?:/[0-9]{2,4})?\b""")
        private val link = Regex("""\b(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
        private val last = Regex("""\b(?:last|previous|every|each)\s+$""", RegexOption.IGNORE_CASE)

        fun find(text: String, today: LocalDate = LocalDate.now()): AnswerDate? {
            // Ignore dates inside links without moving the sentence offsets.
            val prose = link.replace(text) { " ".repeat(it.value.length) }
            if (several.containsMatchIn(prose) || ambiguous.containsMatchIn(prose)) return null
            var day: LocalDate? = null
            var at: Int? = null
            for (match in date.findAll(prose)) {
                val named = parse(match.groupValues, today) ?: return null
                if (day != null && named != day) return null
                day = named
                if (at == null) at = match.range.first
            }
            for (match in weekday.findAll(prose)) {
                val name = DayOfWeek.valueOf(match.value.uppercase(Locale.ROOT))
                if (last.containsMatchIn(prose.substring(0, match.range.first))) return null
                // A weekday can disambiguate a named day. By itself it does not name a week.
                if (day?.dayOfWeek != name) return null
            }
            val due = day ?: return null
            if (due <= today || due > today.plusYears(1)) return null
            val offset = at ?: return null
            val sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH).apply { setText(text) }
            val start = sentences.preceding(offset + 1).coerceAtLeast(0)
            val end = sentences.following(offset).takeUnless { it == BreakIterator.DONE } ?: text.length
            return AnswerDate(due, text.substring(start, end).trim())
        }

        private fun parse(parts: List<String>, today: LocalDate): LocalDate? {
            try {
                if (parts[1].isNotEmpty()) return LocalDate.parse(parts[1])
                if (parts[9].isNotEmpty()) return if (parts[9].equals("tomorrow", true)) today.plusDays(1) else null
                val token = parts[2].ifEmpty { parts[6] }.ifEmpty { parts[8] }
                val day = token.takeWhile(Char::isDigit).toInt()
                if (token.last().isLetter() && !token.equals(ordinal(day), true)) return null
                val monthName = parts[3].ifEmpty { parts[5] }
                val month = if (monthName.isEmpty()) today.month
                    else months[monthName.take(3).uppercase(Locale.ROOT)] ?: return null
                // Never transform an already-past day into next year's deadline.
                val year = parts[4].ifEmpty { parts[7] }.toIntOrNull() ?: today.year
                return LocalDate.of(year, month, day)
            } catch (_: DateTimeException) {
                return null
            }
        }

        private fun ordinal(day: Int): String = day.toString() + when {
            day in 11..13 -> "th"
            day % 10 == 1 -> "st"
            day % 10 == 2 -> "nd"
            day % 10 == 3 -> "rd"
            else -> "th"
        }
    }
}

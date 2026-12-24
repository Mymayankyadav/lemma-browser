// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.lemma.browser.shell.history.HistoryDao
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.history.ReadingPosition
import org.lemma.browser.shell.history.minutesLeft
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

internal data class ReadingShelf(
    val unread: List<ReadingListEntry>,
    val read: List<ReadingListEntry>,
    val progress: Map<String, ReadingPosition>,
    val thisMonth: Int,
    val minutes: Int?,
)

internal fun HistoryDao.readingShelf(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): ReadingShelf {
    val positions = readingPositions().associateBy { it.address }
    val (finished, unread) = readingList(false, "").partition { (positions[it.address]?.percent ?: 0) >= 90 }
    val read = (readingList(true, "") + finished).sortedByDescending { it.savedAt }
    val month = YearMonth.from(now.atZone(zone))
    val count = read.count { row ->
        val at = row.readAt ?: positions[row.address]?.lastAt ?: return@count false
        YearMonth.from(Instant.ofEpochMilli(at).atZone(zone)) == month
    }
    val remaining = unread.mapNotNull { entry ->
        positions[entry.address]?.let { minutesLeft(it.words, it.percent) }
    }
    return ReadingShelf(unread, read, positions, count, remaining.takeIf { it.isNotEmpty() }?.sum())
}

private val token = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*""")

/** Only whole words in local titles participate. No title or address goes to a service here. */
internal fun stepPages(unread: List<ReadingListEntry>, topic: List<String>): List<ReadingListEntry> {
    val words = topic.take(12).flatMap { token.findAll(it).map { match -> match.value.lowercase() } }.toSet()
    if (words.isEmpty()) return emptyList()
    return unread.filter { entry ->
        token.findAll(entry.title).any { it.value.lowercase() in words }
    }
}

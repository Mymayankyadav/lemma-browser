// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.history

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

internal enum class ReadState { NOT_OPENED, BEGUN, HALF, NEARLY, READ }

internal fun readState(percent: Int?): ReadState = when {
    percent == null -> ReadState.NOT_OPENED
    percent < 25 -> ReadState.BEGUN
    percent < 75 -> ReadState.HALF
    percent < 90 -> ReadState.NEARLY
    else -> ReadState.READ
}

/** A document can be retired between the initial admission and the deferred write. */
internal inline fun writePersonalReading(privatePage: Boolean, privateSession: Boolean, write: () -> Unit) {
    if (!privatePage && !privateSession) write()
}

/** Keep confirmed scrolling across visits. Missing evidence must not become a negative assertion. */
internal fun mergedScroll(previous: ReadingPosition?, observed: Boolean?): Boolean? = when {
    previous == null -> observed
    observed == true || previous.scrolled == true -> true
    observed == null || previous.scrolled == null -> null
    else -> false
}

/** Round once, after discounting the portion the owner has seen. */
internal fun minutesLeft(words: Int, percent: Int): Int? {
    if (words < 150) return null
    return ((words.toLong() * (100 - percent.coerceIn(0, 100)) + 19_999) / 20_000).toInt().coerceAtLeast(1)
}

internal data class VisitMonth(val month: YearMonth, val start: Long, val endExclusive: Long)

internal fun visitMonth(now: Instant, zone: ZoneId): VisitMonth {
    val date = now.atZone(zone)
    val month = YearMonth.from(date).let { if (date.dayOfMonth <= 3) it.minusMonths(1) else it }
    fun start(value: YearMonth) = value.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return VisitMonth(month, start(month), start(month.plusMonths(1)))
}

internal data class SiteReadCount(val count: Int, val since: YearMonth)

internal fun siteReadCount(positions: List<ReadingPosition>, site: String, zone: ZoneId): SiteReadCount? {
    val read = positions.filter { readState(it.percent) == ReadState.READ && readingSite(it.address) == site }
    if (read.size < 2) return null
    val earliest = Instant.ofEpochMilli(read.minOf { it.firstAt })
    return SiteReadCount(read.size, YearMonth.from(earliest.atZone(zone)))
}

internal fun readingSite(address: String): String? = runCatching {
    val uri = java.net.URI(address)
    uri.takeIf { it.scheme?.lowercase() in setOf("http", "https") }?.host?.lowercase()?.trimEnd('.')?.removePrefix("www.")
}.getOrNull()

internal data class OftenVisited(val site: String, val address: String, val visits: Long)

internal fun oftenVisited(rows: List<HistoryAddressVisits>, places: Set<String>): List<OftenVisited> {
    val pinned = places.mapTo(mutableSetOf()) { readingSite(it) ?: it.lowercase().removePrefix("www.") }
    return rows.groupBy { readingSite(it.address) }.mapNotNull { (site, group) ->
        if (site == null || site in pinned) return@mapNotNull null
        val count = group.sumOf { it.visits }
        if (count < 3) return@mapNotNull null
        val best = group.sortedWith(compareByDescending<HistoryAddressVisits> { it.visits }
            .thenByDescending { it.latestVisit }.thenBy { it.address }).first()
        OftenVisited(site, best.address, count)
    }.sortedWith(compareByDescending<OftenVisited> { it.visits }.thenBy { it.site }).take(3)
}

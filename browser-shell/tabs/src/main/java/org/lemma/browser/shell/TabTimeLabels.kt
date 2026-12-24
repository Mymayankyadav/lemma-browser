// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal enum class TabGroupAgeKind { TODAY, YESTERDAY, WEEKDAY, DATE, MONTH }

/** The UI supplies the localized wording and the group's ordinary or trail prefix. */
internal data class TabGroupAge(val kind: TabGroupAgeKind, val date: LocalDate)

internal enum class ClosedTabsWindowKind { TODAY, THIS_MORNING, YESTERDAY }

internal data class ClosedTabsWindow(
    val kind: ClosedTabsWindowKind,
    val fromInclusive: Long,
    val untilExclusive: Long,
) {
    fun contains(closedAt: Long?): Boolean =
        closedAt != null && closedAt >= fromInclusive && closedAt < untilExclusive
}

/** Calendar labels use the phone's time zone, not rolling groups of 24 hours. */
internal object TabTimeLabels {
    fun groupAge(
        madeAt: Long?,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): TabGroupAge? {
        if (madeAt == null || madeAt > nowMillis) return null
        val date = Instant.ofEpochMilli(madeAt).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(date, today)
        val kind = when {
            days == 0L -> TabGroupAgeKind.TODAY
            days == 1L -> TabGroupAgeKind.YESTERDAY
            days < 7L -> TabGroupAgeKind.WEEKDAY
            days < 60L -> TabGroupAgeKind.DATE
            else -> TabGroupAgeKind.MONTH
        }
        return TabGroupAge(kind, date)
    }

    fun restoreWindow(
        closedAt: Iterable<Long?>,
        nowMillis: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): ClosedTabsWindow? {
        val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val today = now.toLocalDate()
        val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val known = closedAt.mapNotNull { it?.takeIf { time -> time <= nowMillis } }
        val hasToday = known.any { it >= todayStart }
        if (!hasToday) {
            val yesterday = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            return ClosedTabsWindow(ClosedTabsWindowKind.YESTERDAY, yesterday, todayStart)
                .takeIf { window -> known.any(window::contains) }
        }
        val window = if (now.toLocalTime() < LocalTime.NOON) {
            // Freeze the choice at the displayed instant; later closures are a separate action.
            ClosedTabsWindow(ClosedTabsWindowKind.TODAY, todayStart, nowMillis + 1)
        } else {
            val noon = today.atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli()
            ClosedTabsWindow(ClosedTabsWindowKind.THIS_MORNING, todayStart, noon)
        }
        return window.takeIf { selected -> known.any(selected::contains) }
    }
}

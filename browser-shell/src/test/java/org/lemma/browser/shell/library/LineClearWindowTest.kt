// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class LineClearWindowTest {
    @Test fun todayBeginsAtLocalMidnightWhileLegacyLastDayStillMeansTwentyFourHours() {
        val now = Instant.parse("2026-12-23T06:30:00Z").toEpochMilli()
        val today = LineClearRange.TODAY.window(now, ZoneId.of("Asia/Kolkata"))
        assertEquals(Instant.parse("2026-12-22T18:30:00Z").toEpochMilli(), today.since)
        assertEquals(now, today.until)
        assertEquals(now - 86_400_000L, ClearDataRange.LAST_24_HOURS.window(now).since)
    }

    @Test fun localMidnightUsesTheClockChangeOnThatDay() {
        val now = Instant.parse("2026-03-08T16:00:00Z").toEpochMilli()
        val today = LineClearRange.TODAY.window(now, ZoneId.of("America/New_York"))
        assertEquals(Instant.parse("2026-03-08T05:00:00Z").toEpochMilli(), today.since)
        assertEquals(now, today.until)
    }

    @Test fun deletionUsesTheWindowCountedBeforeConfirmationEvenWhenClockHasAdvanced() {
        val counted = ClearDataWindow(100, 200)
        var erased: ClearDataWindow? = null
        var reads = 0
        val engine = ClearDataEngine(mapOf(ClearDataType.HISTORY to ClearDataOperation { window, complete ->
            erased = window
            complete(Result.success(2))
        }), now = { reads++; 999L })
        var report: ClearDataResult? = null
        engine.clearWindow(ClearDataRange.LAST_HOUR, counted, setOf(ClearDataType.HISTORY)) { report = it.getOrThrow() }
        assertEquals(counted, erased)
        assertEquals(0, reads)
        assertEquals(2, report!!.removedRows[ClearDataType.HISTORY])
    }
}

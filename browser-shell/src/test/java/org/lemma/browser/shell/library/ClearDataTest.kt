// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import org.junit.Assert.*
import org.junit.Test

class ClearDataTest {
    private val now = 1_800_000_000_000L

    @Test fun rangesIncludeBoundaryMinuteAndExcludeFuture() {
        val spans = mapOf(ClearDataRange.LAST_15_MINUTES to 900_000L,
            ClearDataRange.LAST_HOUR to 3_600_000L, ClearDataRange.LAST_24_HOURS to 86_400_000L,
            ClearDataRange.LAST_7_DAYS to 604_800_000L)
        spans.forEach { (range, span) ->
            val window = range.window(now)
            assertFalse(now - span - 1 in window)
            assertTrue(now - span in window)
            assertTrue(now in window)
            assertFalse(now + 1 in window)
        }
        assertTrue(Long.MIN_VALUE in ClearDataRange.ALL_TIME.window(now))
        assertTrue(Long.MAX_VALUE in ClearDataRange.ALL_TIME.window(now))
    }

    @Test fun shortRangeNeverCallsOrClaimsWholeSiteDeletion() {
        val touched = mutableListOf<ClearDataType>()
        val operations = ClearDataType.values().associateWith { type ->
            ClearDataOperation { _, done -> touched.add(type); done(Result.success(1)) }
        }
        var result: ClearDataResult? = null
        ClearDataEngine(operations) { now }.clearData(ClearDataRange.LAST_15_MINUTES,
            ClearDataType.values().toSet()) { result = it.getOrThrow() }
        assertEquals(listOf(ClearDataType.TABS, ClearDataType.HISTORY, ClearDataType.DOWNLOADS), touched)
        assertEquals(touched.toSet(), result!!.cleared)
        assertEquals(setOf(ClearDataType.COOKIES, ClearDataType.CACHE, ClearDataType.SITE_PERMISSIONS), result!!.allTimeOnly)
        assertEquals(setOf(ClearDataType.HISTORY), ClearDataPolicy.defaults(ClearDataRange.LAST_HOUR))
    }

    @Test fun allTimeMayClearSelectedGeckoTypesOnly() {
        val touched = mutableListOf<ClearDataType>()
        val operations = ClearDataType.values().associateWith { type ->
            ClearDataOperation { _, done -> touched.add(type); done(Result.success(0)) }
        }
        ClearDataEngine(operations).clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.COOKIES)) {
            assertTrue(it.getOrThrow().successful)
        }
        assertEquals(listOf(ClearDataType.COOKIES), touched)
    }

    @Test fun asynchronousStoresShareOneClockSnapshotAndDoNotClaimFailedWork() {
        val windows = mutableListOf<ClearDataWindow>()
        var clock = now
        var finishHistory: ((Result<Int>) -> Unit)? = null
        val engine = ClearDataEngine(mapOf(
            ClearDataType.HISTORY to ClearDataOperation { window, done -> windows.add(window); finishHistory = done },
            ClearDataType.DOWNLOADS to ClearDataOperation { window, done -> windows.add(window); done(Result.failure(IllegalStateException())) },
        )) { clock }
        var result: ClearDataResult? = null
        engine.clearData(ClearDataRange.LAST_HOUR, setOf(ClearDataType.HISTORY, ClearDataType.DOWNLOADS)) {
            result = it.getOrThrow()
        }
        clock += 60_000
        assertNull(result)
        finishHistory!!(Result.success(3))
        assertEquals(listOf(ClearDataRange.LAST_HOUR.window(now), ClearDataRange.LAST_HOUR.window(now)), windows)
        assertEquals(setOf(ClearDataType.HISTORY), result!!.cleared)
        assertEquals(3, result!!.removedRows[ClearDataType.HISTORY])
        assertEquals(setOf(ClearDataType.DOWNLOADS), result!!.failures.keys)
    }

    @Test fun oneDeleteCannotOverlapAnotherAndCallbackIsAcceptedOnce() {
        var complete: ((Result<Int>) -> Unit)? = null
        val engine = ClearDataEngine(mapOf(ClearDataType.HISTORY to ClearDataOperation { _, done -> complete = done }))
        var completions = 0
        engine.clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.HISTORY)) { completions++ }
        engine.clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.HISTORY)) { assertTrue(it.isFailure) }
        complete!!(Result.success(2))
        complete!!(Result.success(2))
        assertEquals(1, completions)
    }
}

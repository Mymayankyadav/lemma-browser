// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

/** One clock snapshot bounds the entire operation, including asynchronous store writes. */
enum class ClearDataRange(private val durationMillis: Long?) {
    LAST_15_MINUTES(15 * 60_000L),
    LAST_HOUR(60 * 60_000L),
    LAST_24_HOURS(24 * 60 * 60_000L),
    LAST_7_DAYS(7 * 24 * 60 * 60_000L),
    ALL_TIME(null);

    fun window(now: Long): ClearDataWindow {
        val duration = durationMillis ?: return ClearDataWindow(Long.MIN_VALUE, Long.MAX_VALUE)
        val since = if (now < Long.MIN_VALUE + duration) Long.MIN_VALUE else now - duration
        return ClearDataWindow(since, now)
    }
}

data class ClearDataWindow(val since: Long, val until: Long) {
    init { require(since <= until) }
    operator fun contains(timestamp: Long): Boolean = timestamp >= since && timestamp <= until
}

enum class ClearDataType { HISTORY, COOKIES, CACHE, TABS, SITE_PERMISSIONS, DOWNLOADS }

object ClearDataPolicy {
    /** Gecko does not expose time-bounded deletion for these data types. */
    private val fullOnly = setOf(ClearDataType.COOKIES, ClearDataType.CACHE, ClearDataType.SITE_PERMISSIONS)

    fun available(range: ClearDataRange, type: ClearDataType): Boolean =
        range == ClearDataRange.ALL_TIME || type !in fullOnly

    fun allTimeOnly(range: ClearDataRange, types: Set<ClearDataType>): Set<ClearDataType> =
        types.filterNot { available(range, it) }.toSet()

    fun allowed(range: ClearDataRange, types: Set<ClearDataType>): Set<ClearDataType> =
        types.filter { available(range, it) }.toSet()

    fun defaults(range: ClearDataRange): Set<ClearDataType> =
        allowed(range, setOf(ClearDataType.HISTORY, ClearDataType.COOKIES, ClearDataType.CACHE))
}

data class ClearDataResult(
    val cleared: Set<ClearDataType>,
    val failures: Map<ClearDataType, String>,
    val allTimeOnly: Set<ClearDataType>,
    val removedRows: Map<ClearDataType, Int> = emptyMap(),
) {
    val successful: Boolean get() = failures.isEmpty() && allTimeOnly.isEmpty()
}

/** Callback contract keeps the deletion policy independently testable from Android and Gecko. */
fun interface ClearDataOperation {
    fun clear(window: ClearDataWindow, finished: (Result<Int>) -> Unit)
}

class ClearDataEngine(
    private val operations: Map<ClearDataType, ClearDataOperation>,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var active = false

    fun clearData(range: ClearDataRange, types: Set<ClearDataType>, finished: (Result<ClearDataResult>) -> Unit) =
        perform(range, types, null, finished)

    /** The Line confirmation uses the exact window whose counts the owner saw. */
    internal fun clearWindow(range: ClearDataRange, window: ClearDataWindow, types: Set<ClearDataType>,
        finished: (Result<ClearDataResult>) -> Unit) = perform(range, types, window, finished)

    private fun perform(range: ClearDataRange, types: Set<ClearDataType>, frozen: ClearDataWindow?,
        finished: (Result<ClearDataResult>) -> Unit) {
        synchronized(this) {
            if (active) {
                finished(Result.failure(IllegalStateException("Browsing data deletion is already running")))
                return
            }
            active = true
        }
        val window = frozen ?: range.window(now())
        val refused = ClearDataPolicy.allTimeOnly(range, types)
        val allowed = ClearDataPolicy.allowed(range, types)
        // Close requested tabs first: a live page can accumulate fresh cookies/cache after deletion.
        val pending = listOf(ClearDataType.TABS, ClearDataType.HISTORY, ClearDataType.DOWNLOADS,
            ClearDataType.COOKIES, ClearDataType.CACHE, ClearDataType.SITE_PERMISSIONS).filter { it in allowed }
        val cleared = linkedSetOf<ClearDataType>()
        val failures = linkedMapOf<ClearDataType, String>()
        val counts = linkedMapOf<ClearDataType, Int>()
        fun next(index: Int) {
            if (index == pending.size) {
                synchronized(this) { active = false }
                finished(Result.success(ClearDataResult(cleared.toSet(), failures.toMap(), refused, counts.toMap())))
                return
            }
            val type = pending[index]
            val operation = operations[type]
            if (operation == null) {
                failures[type] = "This data store is unavailable"
                next(index + 1)
                return
            }
            val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
            val complete: (Result<Int>) -> Unit = { result ->
                if (delivered.compareAndSet(false, true)) {
                    result.fold(
                        onSuccess = { count -> cleared.add(type); counts[type] = count },
                        onFailure = { failures[type] = "Could not delete this data. Try again." },
                    )
                    next(index + 1)
                }
            }
            try { operation.clear(window, complete) }
            catch (error: Exception) { complete(Result.failure(error)) }
        }
        next(0)
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.tabs

import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef

/** Native host IDs, never owner-entered task prose, URLs or page text. Times use elapsed realtime. */
data class DriveObservationBinding(
    val taskId: String,
    val stepId: String,
    val resourceId: String,
    val generation: Long,
    val tab: DriveTabBinding,
    val expiresAtMillis: Long,
) {
    init {
        require(listOf(taskId, stepId, resourceId).all { it.isNotBlank() && it.length <= 256 })
        require(generation >= 0 && tab.tabVersion > 0 && expiresAtMillis > 0)
    }
}

/** Host callbacks are UI-thread only. Checks are side-effect free and can run more than once. */
interface DriveObservationHost {
    /** Immutable identity of the Drive task mounted by the native host for this seat. */
    val taskId: String
    fun workflowsEnabled(): Boolean = false

    /** Return null unless this exact step owns the visible Watch, runtime capability and read grant. */
    fun current(): DriveObservationBinding?

    /** Notify synchronously on cancellation, revocation, flag loss or any change of active step. */
    fun onInvalidated(listener: () -> Unit): AutoCloseable

    /** The host must separately admit this exact action. Native decisions and the guard still apply. */
    fun permitsAction(binding: DriveObservationBinding, step: DriveStep): Boolean = false

    /** Transfer exact-work authorization only after Kit proves a matching reference in a fresh review. */
    fun bindRenewed(binding: DriveObservationBinding, original: DriveStep, renewed: DriveStep): Boolean = false
}

/** Only public, non-secret state already present on the redacted page map. */
enum class DriveObservedState(val field: String) {
    CHECKED("checked"), SELECTED("selected"), PRESSED("pressed"), EXPANDED("expanded"), DISABLED("disabled")
}

enum class DriveSignalKind { PAGE_READY, SELECTOR, VALUE_CHANGE, MEDIA_READY, INVALIDATED }

enum class DriveInvalidation {
    UNAVAILABLE, REBOUND, STOPPED, EXPIRED, TIMED_OUT, READ_LIMIT, STALE, CANCELLED
}

sealed class DriveWait(val kind: DriveSignalKind) {
    data object PageReady : DriveWait(DriveSignalKind.PAGE_READY)

    /** Exact semantic selector, evaluated only inside the guarded page map. */
    class Selector(val role: String, val name: String) : DriveWait(DriveSignalKind.SELECTOR) {
        init { require(role.isNotBlank() && role.length <= 64 && name.isNotBlank() && name.length <= 512) }
    }

    /** Establish a baseline in this wait. A different element cannot satisfy the transition. */
    class ValueChange(val selector: Selector, val state: DriveObservedState) : DriveWait(DriveSignalKind.VALUE_CHANGE)

    /** The B36 media ID. Ready means clear, direct media metadata is available at the requested position. */
    class MediaReady(val elementId: String, val atSeconds: Long? = null) : DriveWait(DriveSignalKind.MEDIA_READY) {
        init {
            require(elementId.matches(Regex("pm:[0-9-]{5,40}:e[1-9][0-9]{0,10}")))
            require(atSeconds == null || atSeconds >= 0)
        }
    }
}

/** The selected tab's ID, profile and tab version are in [binding]. No DOM text or origin is returned. */
class DriveObservation internal constructor(
    val binding: DriveObservationBinding,
    val kind: DriveSignalKind,
    val sampledAtMillis: Long,
    val freshUntilMillis: Long,
    val sourceRevision: String?,
    val readCount: Int,
    val target: ElementRef? = null,
    val invalidation: DriveInvalidation? = null,
) {
    fun isFresh(nowMillis: Long) =
        invalidation == null && sampledAtMillis <= nowMillis && nowMillis < freshUntilMillis
}

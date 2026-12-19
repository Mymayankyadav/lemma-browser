// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.settle

/**
 * Pure settle-window tracker. The host must supply authoritative, document-bound
 * observations; a missing observation is never evidence of a quiet page.
 * All timestamps are from the same monotonic clock.
 */
internal class PageSettle(private val startedAt: Long) {
    enum class Status { WAITING, SETTLED, TIMED_OUT }

    data class Observation(
        val document: Long,
        val mutationRevision: Long,
        val requestRevision: Long,
        val requestsInFlight: Int,
    )

    private var previous: Observation? = null
    private var quietSince: Long? = null
    private var lastSampleAt = startedAt

    fun observe(now: Long, observation: Observation?): Status {
        require(now >= lastSampleAt)
        lastSampleAt = now
        if (now - startedAt >= CAP_MS) return Status.TIMED_OUT
        if (observation == null || observation.requestsInFlight != 0) {
            previous = null
            quietSince = null
            return Status.WAITING
        }
        if (previous != observation) {
            previous = observation
            quietSince = now
        }
        return if (now - checkNotNull(quietSince) >= QUIET_MS) Status.SETTLED else Status.WAITING
    }

    companion object {
        const val QUIET_MS = 500L
        const val CAP_MS = 8_000L
    }
}

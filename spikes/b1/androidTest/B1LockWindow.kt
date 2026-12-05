// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal fun checkB1OffscreenControl(
    ownerRun: Boolean, initialPixels: Boolean, timerAdvanced: Boolean, fixtureFrameArrived: Boolean,
) {
    if (ownerRun) return  // A quiet off-screen control is a measurement on the owner's device.
    check(initialPixels) { "Gecko did not deliver the fixture's pixels during off-screen setup" }
    check(timerAdvanced && fixtureFrameArrived) { "The off-screen surface did not receive further fixture frames and timer ticks" }
}

internal interface B1LockSample {
    val elapsedMs: Long
    val active: Boolean
    val screenOffAndLocked: Boolean
    val timerTicks: Int?
    val lastTimerAdvanceElapsedMs: Long?
    val deliveredFrames: Long
    val lastFrameElapsedMs: Long?
}

internal data class B1LockObservation<Sample : B1LockSample>(
    val terminal: Sample,
    val outcome: String,
    val start: Sample? = null,
    val end: Sample? = null,
    val lockedSamples: Int = 0,
    val lastTimerAdvanceMs: Long? = null,
    val lastFrameArrivalMs: Long? = null,
)

internal fun <Sample : B1LockSample> observeB1Lock(
    waitStartedMs: Long,
    waitMs: Long,
    windowMs: Long,
    snapshot: () -> Sample,
    pause: () -> Unit,
): B1LockObservation<Sample> {
    val waitDeadline = waitStartedMs + waitMs
    var terminal = snapshot()
    while (terminal.elapsedMs < waitDeadline && terminal.active && !terminal.screenOffAndLocked) {
        pause()
        terminal = snapshot()
    }
    if (terminal.elapsedMs > waitDeadline || !terminal.screenOffAndLocked || !terminal.active) {
        val outcome = if (terminal.elapsedMs <= waitDeadline && !terminal.active) "stopped" else "not-observed"
        return B1LockObservation(terminal, outcome)
    }

    val start = terminal
    val windowDeadline = start.elapsedMs + windowMs
    var end = start
    var lockedSamples = 1
    var lastTimerAdvanceMs: Long? = null
    var lastFrameArrivalMs: Long? = null
    while (terminal.elapsedMs < windowDeadline) {
        pause()
        terminal = snapshot()
        // Keep late and unlocked snapshots as diagnostics without extending the measured window.
        if (terminal.elapsedMs > windowDeadline || !terminal.active || !terminal.screenOffAndLocked) break

        val previousTicks = end.timerTicks
        val currentTicks = terminal.timerTicks
        val timerAt = terminal.lastTimerAdvanceElapsedMs
        val frameAt = terminal.lastFrameElapsedMs
        val measuredTimes = start.elapsedMs..terminal.elapsedMs
        if (previousTicks != null && currentTicks != null && currentTicks > previousTicks &&
            timerAt != null && timerAt in measuredTimes
        ) {
            lastTimerAdvanceMs = timerAt - start.elapsedMs
        }
        if (terminal.deliveredFrames > end.deliveredFrames && frameAt != null && frameAt in measuredTimes) {
            lastFrameArrivalMs = frameAt - start.elapsedMs
        }
        end = terminal
        lockedSamples++
    }

    val outcome = when {
        terminal.elapsedMs > windowDeadline -> "window-elapsed"
        !terminal.active -> "stopped"
        !terminal.screenOffAndLocked -> "screen-on-or-unlocked"
        else -> "window-elapsed"
    }
    return B1LockObservation(terminal, outcome, start, end, lockedSamples, lastTimerAdvanceMs, lastFrameArrivalMs)
}

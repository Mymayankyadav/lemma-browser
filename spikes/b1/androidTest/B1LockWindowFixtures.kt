// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal object B1LockWindowFixtures {
    private const val WAIT_MS = 30_000L
    private const val WINDOW_MS = 60_000L

    private data class Sample(
        override val elapsedMs: Long,
        override val active: Boolean = true,
        override val screenOffAndLocked: Boolean = true,
        override val timerTicks: Int? = 0,
        override val lastTimerAdvanceElapsedMs: Long? = null,
        override val deliveredFrames: Long = 0,
        override val lastFrameElapsedMs: Long? = null,
    ) : B1LockSample

    @JvmStatic
    fun checkObservation() {
        for (initialPixels in listOf(false, true)) {
            for (timerAdvanced in listOf(false, true)) {
                for (fixtureFrameArrived in listOf(false, true)) {
                    checkB1OffscreenControl(true, initialPixels, timerAdvanced, fixtureFrameArrived)
                    val automated = runCatching { checkB1OffscreenControl(false, initialPixels, timerAdvanced, fixtureFrameArrived) }
                    check(automated.isSuccess == (initialPixels && timerAdvanced && fixtureFrameArrived))
                }
            }
        }

        val lateLock = Sample(70_000)
        val missed = observe(Sample(0, screenOffAndLocked = false), lateLock)
        check(missed.outcome == "not-observed" && missed.start == null && missed.end == null &&
            missed.terminal == lateLock && missed.lockedSamples == 0) { "A delayed poll extended the lock wait" }

        val lastLocked = Sample(2000, timerTicks = 3, lastTimerAdvanceElapsedMs = 1700,
            deliveredFrames = 1, lastFrameElapsedMs = 1900)
        val late = Sample(91_000, timerTicks = 90, lastTimerAdvanceElapsedMs = 90_900,
            deliveredFrames = 55, lastFrameElapsedMs = 90_850)
        val overrun = observe(Sample(1000), lastLocked, late)
        check(overrun.outcome == "window-elapsed" && overrun.end == lastLocked && overrun.terminal == late &&
            overrun.lastTimerAdvanceMs == 700L && overrun.lastFrameArrivalMs == 900L && overrun.lockedSamples == 2) {
            "A delayed poll extended the locked measurement"
        }

        val earlyFrame = withFrameAt(1)
        val lateFrame = withFrameAt(59)
        for (observation in listOf(earlyFrame, lateFrame)) {
            check(observation.outcome == "window-elapsed" && observation.start?.elapsedMs == WAIT_MS &&
                observation.end?.elapsedMs == WAIT_MS + WINDOW_MS && observation.lockedSamples == 61 &&
                observation.lastTimerAdvanceMs == WINDOW_MS) { "An exact deadline sample was excluded" }
        }
        check(earlyFrame.lastFrameArrivalMs == 900L && lateFrame.lastFrameArrivalMs == 58_900L) {
            "Timer progress obscured the last frame arrival"
        }

        val unlocked = late.copy(elapsedMs = 3000, screenOffAndLocked = false)
        val woke = observe(Sample(1000), lastLocked, unlocked)
        check(woke.outcome == "screen-on-or-unlocked" && woke.end == lastLocked && woke.terminal == unlocked &&
            woke.lastTimerAdvanceMs == 700L && woke.lastFrameArrivalMs == 900L) { "Unlock telemetry entered the window" }

        val stopped = lastLocked.copy(active = false)
        check(observe(Sample(0, screenOffAndLocked = false), stopped).outcome == "stopped")
        val midWindowStop = observe(Sample(1000), stopped)
        check(midWindowStop.outcome == "stopped" && midWindowStop.lockedSamples == 1 &&
            midWindowStop.lastTimerAdvanceMs == null && midWindowStop.lastFrameArrivalMs == null) {
            "Stop telemetry entered the window"
        }

        val noProgress = observe(Sample(1000, timerTicks = null), Sample(61_000, timerTicks = null))
        check(noProgress.lastTimerAdvanceMs == null && noProgress.lastFrameArrivalMs == null)
        val sameMillisecond = observe(Sample(1000), Sample(61_000, timerTicks = 1, lastTimerAdvanceElapsedMs = 1000,
            deliveredFrames = 1, lastFrameElapsedMs = 1000))
        check(sameMillisecond.lastTimerAdvanceMs == 0L && sameMillisecond.lastFrameArrivalMs == 0L) {
            "Zero elapsed progress was mistaken for missing telemetry"
        }
    }

    private fun withFrameAt(second: Int): B1LockObservation<Sample> {
        val locked = (0..60).map { tick ->
            val elapsedMs = WAIT_MS + tick * 1000L
            val frameArrived = tick >= second
            Sample(elapsedMs, timerTicks = tick, lastTimerAdvanceElapsedMs = elapsedMs.takeIf { tick > 0 },
                deliveredFrames = if (frameArrived) 1L else 0L,
                lastFrameElapsedMs = (WAIT_MS + second * 1000L - 100).takeIf { frameArrived })
        }
        return observe(Sample(0, screenOffAndLocked = false), *locked.toTypedArray())
    }

    private fun observe(vararg samples: Sample): B1LockObservation<Sample> {
        val sequence = samples.iterator()
        val result = observeB1Lock(0, WAIT_MS, WINDOW_MS, sequence::next, pause = {})
        check(!sequence.hasNext()) { "Unused observation samples" }
        return result
    }
}

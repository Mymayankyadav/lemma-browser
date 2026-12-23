// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepResult
import org.lemma.browser.core.B48PointBoundaryFixture
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * B66 · the page's own two-second proof really runs out here: the reply that begins a capture is held for longer, as on
 * a slow device. The capture, its proof, the comparison and the input are the real ones.
 */
internal object B66PictureFixture {
    private const val PAGE = "http://127.0.0.1:8766/picture"
    private const val SLOW = 2_300L
    private const val UNAVAILABLE = "Element preview unavailable. You can only block this step."

    private fun page(ask: Boolean, activity: MainActivity, test: Instrumentation,
        body: (B48HardSitesFixture.Seat, B48PointBoundaryFixture) -> Unit) {
        B48HardSitesFixture.FramePage(8766, """
            <!doctype html><title>Slow picture</title><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body{margin:0}button{width:100%;height:30vh;font:18px system-ui}</style>
            <button type="button">Press here</button><p id="result">No input</p>
            <script>
              let presses = 0;
              document.addEventListener('click', () => document.querySelector('#result').textContent = 'Presses ' + ++presses, true);
            </script>
        """.trimIndent()).use {
            B48HardSitesFixture.Seat(activity, test, URI(PAGE), setOf(8766), ask = ask).use { seat ->
                seat.start()
                seat.awaitText("No input")
                val probe = test.onUi { B48PointBoundaryFixture(seat.browser, seat.extension) }
                try {
                    body(seat, probe)
                } finally {
                    test.onUi { probe.close() }
                }
            }
        }
    }

    private fun B48HardSitesFixture.Seat.awaitUi(message: String, timeout: Long = 20_000, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!test.onUi(ready)) {
            if (SystemClock.elapsedRealtime() >= deadline) fail(message)
            SystemClock.sleep(50)
        }
    }

    @JvmStatic
    fun point(activity: MainActivity, test: Instrumentation) = page(ask = false, activity, test) { seat, probe ->
        fun tap(): DriveStep.PointTap {
            val shot = seat.screenshot()
            return DriveStep.PointTap(shot.ref, ScreenPoint(shot.width / 2, shot.height / 7))
        }

        val browser = seat.browser
        seat.at("the picture before the press is lost every time")
        var step = tap()
        val prepared = test.onUi { browser.prepare(step) }.get(20, TimeUnit.SECONDS) ?: seat.fail("the point did not prepare")
        test.onUi { probe.holdPictures(after = SLOW) }
        seat.expect(!test.onUi { browser.perform(prepared) { true } }.get(20, TimeUnit.SECONDS)) { "pressed without a picture" }
        val code = test.onUi { browser.takeRefusal() }
        seat.expect(code == "stale_screenshot") { "expected stale_screenshot, got $code" }
        seat.expect(test.onUi { probe.pictures } == 3) { "three tries, not ${test.onUi { probe.pictures }}" }
        seat.expect(test.onUi { probe.dispatches } == 0) { "a point without its picture was pressed" }
        test.onUi { probe.holdPictures() }
        seat.expect(seat.hasText(checkNotNull(seat.read()), "No input")) { "input reached the page" }

        seat.at("each picture is lost once, then good")
        step = tap()
        test.onUi { probe.holdPictures(SLOW, 0L, SLOW) }
        seat.applied(step)
        // A slow device can lose another one by itself, so this is the least.
        seat.expect(test.onUi { probe.pictures } >= 4) { "two tries for each picture: ${test.onUi { probe.pictures }}" }
        seat.expect(test.onUi { probe.dispatches } == 1) { "exactly one press: ${test.onUi { probe.dispatches }}" }
        test.onUi { probe.holdPictures() }
        seat.awaitText("Presses 1")

        seat.at("the Owner takes over while the first try before the press runs")
        step = tap()
        test.onUi { probe.holdPictures(0L, after = SLOW) }
        val running = test.onUi { seat.runner.run(listOf(step)) }
        seat.awaitUi("the picture before the press never began") { probe.pictures == 2 }
        test.onUi { seat.runner.pause(PauseReason.TAKE_OVER) }
        val ended = running.get(10, TimeUnit.SECONDS).single()
        seat.expect(ended.outcome != StepOutcome.APPLIED) { "the step went on after Take over" }
        SystemClock.sleep(SLOW + 1_000L)
        seat.expect(test.onUi { probe.pictures } == 2) { "another picture was taken after Take over" }
        seat.expect(test.onUi { probe.dispatches } == 1) { "the page was pressed after Take over" }
    }

    @JvmStatic
    fun card(activity: MainActivity, test: Instrumentation) = page(ask = true, activity, test) { seat, probe ->
        fun begin(): CompletableFuture<List<StepResult>> {
            val step = DriveStep.Click(seat.ref(checkNotNull(seat.read()), "Press here"))
            return test.onUi { seat.runner.run(listOf(step)) }
        }

        seat.at("the card's picture is lost every time")
        test.onUi { probe.holdPictures(after = SLOW) }
        val blocked = begin()
        seat.awaitUi("the last try never began") {
            check(UNAVAILABLE !in seat.modeLabels() || probe.pictures == 3) { "the card gave up before its last try" }
            probe.pictures == 3
        }
        seat.awaitUi("the card never said that its picture is unavailable") { UNAVAILABLE in seat.modeLabels() }
        seat.awaitUi("Block must stay possible") { seat.cardChoice("Block") }
        seat.expect(test.onUi { !seat.cardChoice("Allow once") && !seat.cardPicture() }) { "a card without a picture must not allow" }
        test.onUi { seat.chooseMode("Block") }
        val outcome = blocked.get(10, TimeUnit.SECONDS).single().outcome
        seat.expect(outcome == StepOutcome.BLOCKED) { "Block ended $outcome" }
        seat.expect(test.onUi { probe.pictures } == 3) { "the number of tries is fixed: ${test.onUi { probe.pictures }}" }
        test.onUi { probe.holdPictures() }
        seat.awaitText("No input")

        seat.at("the card's picture is lost once, then good")
        test.onUi { probe.holdPictures(SLOW) }
        val allowed = begin()
        seat.awaitUi("the card never showed its picture") { seat.cardPicture() }
        seat.expect(test.onUi { probe.pictures } >= 2) { "a new try: ${test.onUi { probe.pictures }}" }
        seat.expect(test.onUi { UNAVAILABLE !in seat.modeLabels() }) { "the card shows both the picture and the words" }
        seat.awaitUi("Allow once must be possible with the picture") { seat.cardChoice("Allow once") }
        test.onUi { seat.chooseMode("Allow once") }
        val applied = allowed.get(20, TimeUnit.SECONDS).single()
        seat.expect(applied.outcome == StepOutcome.APPLIED) { "Allow once ended ${applied.outcome} (${applied.code})" }
        seat.awaitText("Presses 1")
    }
}

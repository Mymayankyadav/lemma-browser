// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.classify.ProviderOrigins
import org.lemma.browser.core.B48PointBoundaryFixture
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * B48 Part B · the point-step device cases that need a second origin. The canvas button (applied, `changed.content`) and
 * the stale screenshot after scrolling (`stale_screenshot`) run in [B48HardSitesFixture.canvas]; the third case is here:
 * a tap on a fixture frame from a second origin that a test-only provider list names pauses with `human_check`, and
 * nothing reaches the frame. The list is [ProviderOrigins.setTestHumanCheckOrigins]: loopback only, refused unless the
 * app is debuggable, and it can only add a hand-off.
 */
internal object B48PointFixture {
    private const val CHILD = "http://127.0.0.1:8766"

    @JvmStatic
    fun staleAtBrowserBoundary(activity: MainActivity, test: Instrumentation) =
        stalePoint(activity, test, duringValidation = false)

    @JvmStatic
    fun staleDuringValidation(activity: MainActivity, test: Instrumentation) =
        stalePoint(activity, test, duringValidation = true)

    private fun stalePoint(activity: MainActivity, test: Instrumentation, duringValidation: Boolean) {
        B48HardSitesFixture.FramePage(8766, """
            <!doctype html><title>Point boundary</title><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body{margin:0}button{width:100%;height:30vh;font:18px system-ui}</style>
            <button type="button">Press here</button><p id="result">No input</p>
            <script>
              for (const kind of ['pointerdown', 'touchstart', 'click']) {
                document.addEventListener(kind, () => document.querySelector('#result').textContent = 'Input received', true);
              }
            </script>
        """.trimIndent()).use {
            B48HardSitesFixture.Seat(activity, test, URI("$CHILD/point"), setOf(8766)).use { seat ->
                seat.start()
                seat.awaitText("No input")
                val browser = seat.browser
                val probe = test.onUi { B48PointBoundaryFixture(browser, seat.extension) }
                fun tap(): DriveStep.PointTap {
                    val shot = seat.screenshot()
                    return DriveStep.PointTap(shot.ref, ScreenPoint(shot.width / 2, shot.height / 7))
                }
                fun assertStale() {
                    val code = test.onUi { browser.takeRefusal() }
                    seat.expect(code == "stale_screenshot") { "expected stale_screenshot, got $code" }
                    seat.expect(test.onUi { probe.dispatches } == 0) { "a stale point was dispatched" }
                }
                try {
                    seat.at("prepare a valid point before invalidating its document")
                    val old = tap()
                    val prepared = test.onUi { browser.prepare(old) }.get(15, TimeUnit.SECONDS)
                        ?: seat.fail("point did not prepare before navigation")
                    if (duringValidation) {
                        seat.at("document detached while the last validation proof is pending")
                        test.onUi { probe.invalidateDuringValidation() }
                        val delivered = test.onUi { browser.perform(prepared) { true } }.get(15, TimeUnit.SECONDS)
                        seat.expect(test.onUi { probe.invalidations } == 1) { "did not reach input-validate" }
                        seat.expect(!delivered) { "dispatched after validation lost its document" }
                        assertStale()
                        return
                    }
                    seat.at("reload the same URL after a successful point preparation")
                    seat.applied(DriveStep.Reload)
                    seat.awaitText("No input")
                    val applied = test.onUi { browser.perform(prepared) { true } }.get(15, TimeUnit.SECONDS)
                    seat.expect(!applied) { "the old point survived reload" }
                    assertStale()
                    seat.expect(seat.hasText(checkNotNull(seat.read()), "No input")) { "input reached the new document" }

                    seat.at("reject the old screenshot at prepare as well")
                    seat.expect(test.onUi { browser.prepare(old) }.get(15, TimeUnit.SECONDS) == null) { "accepted stale shot" }
                    assertStale()

                    seat.at("document invalidated while point-prepare awaits its reply")
                    val fresh = tap()
                    val prior = test.onUi { browser.prepare(fresh) }.get(15, TimeUnit.SECONDS)
                        ?: seat.fail("point did not prepare before document invalidation")
                    test.onUi { probe.invalidateDuringPrepare() }
                    seat.expect(test.onUi { browser.prepare(fresh) }.get(15, TimeUnit.SECONDS) == null) { "accepted detached reply" }
                    seat.expect(test.onUi { probe.invalidations } == 1) { "did not reach point-prepare" }
                    assertStale()

                    seat.at("document epoch changed without a navigation callback")
                    val delivered = test.onUi { browser.perform(prior) { true } }.get(15, TimeUnit.SECONDS)
                    seat.expect(!delivered) { "the prior point survived document invalidation" }
                    assertStale()
                } finally {
                    test.onUi { probe.close() }
                }
            }
        }
    }

    @JvmStatic
    fun humanCheckFrame(activity: MainActivity, test: Instrumentation) {
        val debuggable = activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        check(ProviderOrigins.setTestHumanCheckOrigins(listOf(CHILD), debuggable)) { "the test-only provider list needs a debuggable app" }
        try {
            B48HardSitesFixture.FramePage(8766, """
                <!doctype html><title>Human check fixture</title><meta name="viewport" content="width=device-width, initial-scale=1">
                <style>body{font:18px system-ui;margin:8px} button{font:18px system-ui;padding:14px}</style>
                <button type="button" onclick="document.getElementById('result').textContent = 'Check clicked by script'">I am a person</button>
                <p id="result">Check pending</p>
            """.trimIndent()).use {
                B48HardSitesFixture.seat(activity, test, "/b48-booking.html", setOf(8765, 8766)) { s ->
                    s.at("the frame is mapped, and its own text is read")
                    val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "I am a person" } }
                    s.expect(s.hasText(map, "Check pending")) { "the frame's text is read" }

                    s.at("a tap on the frame by point pauses with the hand-off, never reaching the frame")
                    val shot = s.screenshot()
                    val tap = s.run(DriveStep.PointTap(shot.ref, ScreenPoint(shot.width / 2, (shot.height * 0.80).toInt()))).single()
                    s.expect(tap.outcome == StepOutcome.YOUR_TURN && tap.code == "human_check") {
                        "a point in a human-check frame pauses with human_check: ${tap.outcome} ${tap.code}"
                    }
                    s.expect(test.onUi { s.runner.state.mode } == DriveMode.YOUR_TURN) { "the Drive is the Owner's now" }
                    s.expect(s.hasText(s.read()!!, "Check pending")) { "the paused tap must not reach the frame" }

                    s.at("the Owner gives back, and a click on the frame's own control by ref pauses the same way")
                    s.expect(test.onUi(s.runner::giveBack)) { "the Owner can give the page back" }
                    val click = s.run(DriveStep.Click(s.ref(s.read()!!, "I am a person"))).single()
                    s.expect(click.outcome == StepOutcome.YOUR_TURN && click.code == "human_check") {
                        "a ref step in a human-check frame pauses with human_check: ${click.outcome} ${click.code}"
                    }
                    s.expect(s.hasText(s.read()!!, "Check pending")) { "the paused click must not reach the frame" }
                }
            }
        } finally {
            ProviderOrigins.clearTestHumanCheckOrigins()
        }
    }
}

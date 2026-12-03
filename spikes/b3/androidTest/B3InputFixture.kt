// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.graphics.PointF
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.json.JSONObject
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal class B3InputFixture private constructor(
    private val activity: Activity,
    private val instrumentation: Instrumentation,
) {
    companion object {
        private const val TAG = "LemmaB3"
        private const val FIXTURE_TEXT = "sample green"
        private const val PREFIX = "B3:"
        private const val FIXTURE_URL = "http://127.0.0.1:8765/b3-input.html"
        private const val WAIT_MS = 12_000L

        @JvmStatic
        fun run(activity: Activity, instrumentation: Instrumentation) {
            B3InputFixture(activity, instrumentation).exercise()
        }
    }

    private lateinit var view: GeckoView

    private fun exercise() {
        await("catalogue starts in a focused window", 180_000) {
            activity.title.toString().takeIf { it == "Lemma browser fixture" && activity.hasWindowFocus() }
        }
        view = onUi { checkNotNull(findGeckoView(activity.window.decorView)) }
        val fixtureLink = onUi {
            // The catalogue's dedicated fixture link has a fixed CSS origin at default zoom.
            val density = view.resources.displayMetrics.density
            PointF(70 * density, 197 * density)
        }
        tap("open-fixture", fixtureLink)
        // Catalogue entry is idempotent. Retry only while its settled title still reports the catalogue.
        SystemClock.sleep(1500)
        if (onUi { activity.title.toString() == "Lemma browser fixture" }) {
            tap("retry-open-fixture", fixtureLink)
        }
        val initial = frame("rendered fixture state") { it.dom.getBoolean("rendered") && it.event("script") != null }
        check(initial.event("script")?.getBoolean("trusted") == false) { "Script control must be untrusted" }
        check(initial.dom.getInt("taps") == 0 && !initial.dom.getBoolean("menu")) { "Fixture must start untouched" }
        check(onUi { commitConnection(initial) == null }) { "An unfocused editor must refuse input" }
        check(onUi { point(initial, "second") == null }) { "A closed choice must refuse input" }
        Log.i(TAG, "actor=fixture-test refused=unfocused-editor,closed-choice")

        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong())
        tap("tap-counter", requirePoint(initial, "target"))
        val tapped = frame("counter click") { it.dom.getInt("taps") == 1 && it.event("tap") != null }

        gesture("scroll-panel", requirePoint(tapped, "scroll", 0.82f), requirePoint(tapped, "scroll", 0.18f))
        val scrolled = frame("panel scrolled") { it.dom.getDouble("scroll") > 30 && it.event("scroll") != null }

        tap("open-choice", requirePoint(scrolled, "disclosure"))
        val open = frame("choice panel opened") { it.dom.getBoolean("menu") && it.event("menu") != null }
        tap("pick-green", requirePoint(open, "second"))
        val selected = frame("disclosed radio choice change") {
            it.dom.getString("choice") == "green" && it.event("select") != null
        }

        val dropdown = exerciseDropdown(selected)
        tap("focus-synthetic-field", requirePoint(dropdown, "field"))
        val focused = frame("synthetic field focused") { it.dom.getString("focus") == "field" }
        val connection = await("Gecko input connection available") { commitConnection(focused) }
        val handler = onUi { connection.handler ?: view.handler }
        Log.i(TAG, "actor=fixture-test command=commit-fixed-text route=owned-input-connection")
        val committed = FutureTask { connection.commitText(FIXTURE_TEXT, 1) }
        check(handler.post(committed))
        check(committed.get(5, TimeUnit.SECONDS)) { "Gecko rejected the fixture input connection command" }
        val typed = frame("fixture text changed") {
            it.dom.getString("value") == FIXTURE_TEXT && it.event("type") != null
        }
        check(typed.dom.getInt("taps") == 1)
        check(typed.dom.getString("choice") == "green")
        check(typed.dom.getDouble("scroll") > 30)
        check(typed.dom.getString("dropdown") == "green" && typed.dom.getInt("dropdownChanges") == 1)
        for ((operation, type) in mapOf(
            "tap" to "click", "scroll" to "scroll", "menu" to "click", "select" to "change", "type" to "input",
        )) {
            val observation = checkNotNull(typed.event(operation))
            check(observation.getString("type") == type)
            val trusted = observation.getBoolean("trusted")
            Log.i(TAG, "fixture_dom operation=$operation event=$type isTrusted=$trusted")
            check(trusted) { "Gecko reported isTrusted=false for the fixture $operation event" }
        }
        Log.i(TAG, "fixture_dom script_control_trusted=false taps=1 selected=green text_match=true scroll_css=${typed.dom.getDouble("scroll")}")
    }

    private fun exerciseDropdown(initial: Frame): Frame {
        check(initial.hasUnchangedDropdown())
        val session = onUi { checkNotNull(view.session) }
        val prompt = B3ChoiceFixture(activity, session) { currentFrame() != null && view.session === session }
        val previous = onUi { session.promptDelegate.also { session.promptDelegate = prompt } }
        try {
            tap("open-dropdown-for-cancel", requirePoint(initial, "dropdown"))
            await("focused fixture dropdown dialog") { Unit.takeIf { prompt.hasFocusedDialog() } }
            onUi { prompt.cancel() }
            val canceled = frame("unchanged dropdown after cancel") { ownedViewVisible() && it.hasUnchangedDropdown() }

            tap("open-dropdown-for-selection", requirePoint(canceled, "dropdown"))
            await("focused fixture dropdown dialog after reopening") { Unit.takeIf { prompt.hasFocusedDialog() } }
            onUi { prompt.chooseGreen() }
            val selected = frame("HTML dropdown value and change event") {
                ownedViewVisible() && it.dom.getString("dropdown") == "green" &&
                    it.dom.getInt("dropdownChanges") == 1 && it.event("dropdown")?.getString("type") == "change"
            }
            val trusted = checkNotNull(selected.event("dropdown")).getBoolean("trusted")
            Log.i(TAG, "fixture_dom operation=dropdown value=green changes=1 event=change isTrusted=$trusted")
            return selected
        } finally {
            onUi {
                prompt.close()
                session.promptDelegate = previous
            }
        }
    }

    private fun commitConnection(frame: Frame): InputConnection? {
        if (frame.dom.getString("focus") != "field" || !ownedViewVisible() || !view.isFocused) return null
        return view.onCreateInputConnection(EditorInfo())
    }

    private fun frame(description: String, matches: (Frame) -> Boolean): Frame = await(description) {
        currentFrame()?.takeIf(matches)
    }

    private fun currentFrame(): Frame? {
        val title = activity.title.toString()
        if (!title.startsWith(PREFIX)) return null
        return Frame(JSONObject(title.removePrefix(PREFIX))).takeIf {
            it.dom.getString("page") == "b3-input" && it.dom.getString("url") == FIXTURE_URL
        }
    }

    private class Frame(val dom: JSONObject) {
        fun event(operation: String): JSONObject? = dom.getJSONObject("events").optJSONObject(operation)

        fun hasUnchangedDropdown(): Boolean =
            dom.getString("dropdown") == "blue" && dom.getInt("dropdownChanges") == 0
    }

    private fun requirePoint(frame: Frame, element: String, fraction: Float = 0.5f): PointF = onUi {
        checkNotNull(point(frame, element, fraction)) {
            "Fixture rectangle unavailable for $element in ${view.width}x${view.height}: ${frame.dom}"
        }
    }

    private fun point(frame: Frame, element: String, fraction: Float = 0.5f): PointF? {
        if (!ownedViewVisible()) return null
        // Gecko can report a layout rectangle for a choice while its disclosure is closed.
        if (element == "second" && !frame.dom.getBoolean("menu")) return null
        val rect = frame.dom.getJSONObject("rects").getJSONArray(element)
        val bounds = RectF(rect.getDouble(0).toFloat(), rect.getDouble(1).toFloat(),
            rect.getDouble(2).toFloat(), rect.getDouble(3).toFloat())
        val width = frame.dom.getDouble("width").toFloat()
        val height = frame.dom.getDouble("height").toFloat()
        if (frame.dom.getDouble("scale") != 1.0 || frame.dom.getDouble("offsetX") != 0.0 ||
            frame.dom.getDouble("offsetY") != 0.0 || width <= 0 || height <= 0 || bounds.isEmpty ||
            bounds.left < 0 || bounds.top < 0 || bounds.right > width || bounds.bottom > height
        ) return null
        val pixelsPerCss = frame.dom.getDouble("density").toFloat()
        if (pixelsPerCss <= 0 || kotlin.math.abs(width * pixelsPerCss - view.width) > pixelsPerCss) return null
        return PointF(bounds.centerX() * pixelsPerCss, (bounds.top + bounds.height() * fraction) * pixelsPerCss)
    }

    private fun tap(label: String, location: PointF) = gesture(label, location, location)

    private fun gesture(label: String, start: PointF, end: PointF) {
        val down = onUi {
            check(ownedViewVisible() && pointInView(start) && pointInView(end)) { "Fixture view cannot receive $label" }
            Log.i(TAG, "actor=fixture-test command=$label route=owned-view view_px=${view.width}x${view.height} " +
                "start_px=${start.x},${start.y} end_px=${end.x},${end.y}")
            SystemClock.uptimeMillis().also { touch(it, MotionEvent.ACTION_DOWN, start) }
        }
        if (start != end) {
            // Deliver a short, fixed progression across the scroll panel using view-local coordinates.
            for (step in 1..6) {
                SystemClock.sleep(16)
                val progress = step / 6f
                val next = PointF(start.x + (end.x - start.x) * progress, start.y + (end.y - start.y) * progress)
                onUi { touch(down, MotionEvent.ACTION_MOVE, next) }
            }
        }
        SystemClock.sleep(20)
        onUi { touch(down, MotionEvent.ACTION_UP, end) }
    }

    private fun touch(down: Long, action: Int, point: PointF) {
        check(ownedViewVisible() && pointInView(point)) { "Fixture view lost focus or bounds during gesture" }
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
            point.x + location[0], point.y + location[1], 0)
        event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            check(view.dispatchTouchEvent(event)) { "The owned fixture view refused action $action" }
        } finally {
            event.recycle()
        }
    }

    private fun ownedViewVisible(): Boolean = view.isAttachedToWindow && view.isShown && view.hasWindowFocus()

    private fun pointInView(point: PointF): Boolean =
        point.x >= 0 && point.y >= 0 && point.x < view.width && point.y < view.height

    private fun findGeckoView(root: View): GeckoView? {
        if (root is GeckoView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) findGeckoView(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun <T> await(description: String, timeout: Long = WAIT_MS, sample: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            onUi(sample)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        val observed = onUi {
            if (::view.isInitialized) "view=${view.width}x${view.height} title=${activity.title}"
            else "title=${activity.title}"
        }
        error("Timed out waiting for $description. Last activity state: $observed")
    }

    private fun <T> onUi(action: () -> T): T {
        val task = FutureTask(action)
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}

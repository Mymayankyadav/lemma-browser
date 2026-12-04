// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.test.InstrumentationTestRunner
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal class B3InputFixture private constructor(
    private val activity: Activity,
    private val instrumentation: Instrumentation,
    private val physicalTouch: Boolean,
) {
    companion object {
        private const val TAG = "LemmaB3"
        private const val FIXTURE_TEXT = "sample green"
        private const val PREFIX = "B3:"
        private const val FIXTURE_URL = "http://127.0.0.1:8765/b3-input.html"
        private const val STARTUP_MS = 180_000L
        private const val WAIT_MS = 12_000L

        @JvmStatic
        @Suppress("DEPRECATION")
        fun run(activity: Activity, instrumentation: Instrumentation) {
            val extras = (instrumentation as? InstrumentationTestRunner)?.arguments
            val physicalTouch = extras?.getString("b3PhysicalTouch") == "true"
            B3InputFixture(activity, instrumentation, physicalTouch).exercise()
        }
    }

    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var touches: B3TouchFixture
    private var loadingUrl: String? = null
    private var loadedFixture = false

    private fun exercise() {
        val startupDeadline = SystemClock.elapsedRealtime() + STARTUP_MS
        await("catalogue starts in a focused window", STARTUP_MS) {
            activity.title.toString().takeIf { it == "Lemma browser fixture" && activity.hasWindowFocus() }
        }
        val previous = onUi {
            view = checkNotNull(findGeckoView(activity.window.decorView))
            session = checkNotNull(view.session)
            touches = B3TouchFixture(view)
            session.progressDelegate.also {
                session.progressDelegate = object : GeckoSession.ProgressDelegate {
                    override fun onPageStart(session: GeckoSession, url: String) {
                        loadingUrl = url
                        loadedFixture = false
                    }

                    override fun onPageStop(session: GeckoSession, success: Boolean) {
                        loadedFixture = success && loadingUrl == FIXTURE_URL
                    }
                }
            }
        }
        try {
            onUi { session.loadUri(FIXTURE_URL) }
            // Both navigations share the startup deadline. Input observations have their own timeout.
            val initial = frame("rendered fixture with script controls", startupDeadline - SystemClock.elapsedRealtime()) {
                it.dom.getBoolean("rendered") && it.dom.has("scriptControl")
            }
            exerciseLoadedFixture(initial)
        } finally {
            onUi {
                loadedFixture = false
                touches.close()
                session.progressDelegate = previous
            }
        }
    }

    private fun exerciseLoadedFixture(initial: Frame) {
        assertScriptControls(initial.dom.getJSONObject("scriptControl"))
        check(initial.dom.getJSONObject("events").length() == 0)
        check(initial.dom.getInt("taps") == 0 && initial.dom.getInt("windowClicks") == 0 &&
            !initial.dom.getBoolean("menu") && initial.dom.getString("value").isEmpty() &&
            initial.dom.getDouble("scroll") == 0.0 && initial.hasUnchangedDropdown()
        ) { "Fixture must start untouched" }

        val beforeRefusal = onUi { touches.count }
        check(onUi { queueFixedText() == null }) { "An unfocused editor must refuse input" }
        check(!gesture("closed-choice", initial, "second")) { "A closed choice must refuse input" }
        check(checkNotNull(initial.rectangle("offscreen-control")).right <= 0)
        check(!gesture("offscreen-control", initial, "offscreen-control")) { "An offscreen control must refuse input" }
        check(onUi { touches.count == beforeRefusal }) { "A refused gesture reached the owned view" }
        Log.i(TAG, "refused=unfocused-editor,closed-choice,offscreen-control")

        tap("tap-counter", initial, "target")
        val tapped = frame("counter click") { it.dom.getInt("taps") == 1 && it.event("tap") != null }
        val click = assertTrusted(tapped, "tap", "click", "target")
        checkClickPosition(click, checkNotNull(initial.rectangle("target")), atCentre = true)
        SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong())
        val windowTapped = exerciseWindowTouch(tapped)

        check(gesture("scroll-panel", windowTapped, "scroll", 0.82f, 0.18f))
        val scrolled = frame("panel scrolled") { it.dom.getDouble("scroll") > 30 && it.event("scroll") != null }
        assertTrusted(scrolled, "scroll", "scroll", "scroll", once = false)

        tap("open-choice", scrolled, "disclosure")
        val open = frame("choice panel opened") { it.dom.getBoolean("menu") && it.event("menu") != null }
        assertTrusted(open, "menu", "click", "disclosure")
        val beforeStale = onUi { touches.count }
        check(scrolled.rectangle("dropdown") != open.rectangle("dropdown"))
        check(onUi { resolveTarget(open, "dropdown") != null })
        check(!gesture("stale-dropdown", scrolled, "dropdown")) { "A stale rectangle must refuse input" }
        check(onUi { touches.count == beforeStale }) { "The stale rectangle reached the owned view" }
        Log.i(TAG, "refused=stale-dropdown-rectangle")

        tap("pick-green", exerciseDocumentScroll(open), "second")
        val selected = frame("disclosed radio choice change") {
            it.dom.getString("choice") == "green" && it.event("select") != null
        }
        assertTrusted(selected, "select", "change", "radio-green")
        val dropdown = exerciseDropdown(selected)

        tap("focus-synthetic-field", dropdown, "field")
        frame("synthetic field focused") { it.dom.getString("focus") == "field" }
        val committed = await("Gecko input connection available") { queueFixedText() }
        try {
            check(committed.get(5, TimeUnit.SECONDS)) { "Gecko rejected the fixture input connection command" }
        } finally {
            committed.cancel(false)
        }
        val typed = frame("fixture text changed") {
            it.dom.getString("value") == FIXTURE_TEXT && it.event("type") != null
        }
        for ((operation, type, target) in listOf(
            Triple("tap", "click", "target"),
            Triple("windowTouch", "click", "window-control"),
            Triple("scroll", "scroll", "scroll"),
            Triple("menu", "click", "disclosure"),
            Triple("select", "change", "radio-green"),
            Triple("dropdown", "change", "dropdown"),
            Triple("type", "input", "field"),
        )) {
            assertTrusted(typed, operation, type, target, once = operation != "scroll" && operation != "type")
        }
        check(typed.dom.getInt("taps") == 1 && typed.dom.getInt("windowClicks") == 1 &&
            typed.dom.getString("choice") == "green" && typed.dom.getDouble("scroll") > 30 &&
            typed.dom.getString("dropdown") == "green" && typed.dom.getInt("dropdownChanges") == 1
        ) { "A later action changed a previous operation's fixture result" }
        Log.i(TAG, "fixture_dom taps=1 windowClicks=1 selected=green text_match=true scroll_css=${typed.dom.getDouble("scroll")}")
    }

    private fun exerciseDocumentScroll(before: Frame): Frame {
        check(onUi { resolveTarget(before, "field") != null })
        onUi { scrollDocumentTo(41.0) }
        val scrolled = frame("document scroll moved the field") {
            it.documentScroll != before.documentScroll && it.rectangle("field") != before.rectangle("field") &&
                session.matchesDocumentScroll(it.documentScroll)
        }
        val deliveries = onUi { touches.count }
        check(!gesture("stale-field-after-document-scroll", before, "field"))
        check(onUi { touches.count == deliveries }) { "The stale field received native input after document scroll" }
        // Reproduce the case where the compositor has scrolled and Android still has the old title.
        val (delegate, refreshedTitle) = onUi {
            (session.contentDelegate to activity.title).also {
                session.contentDelegate = null
                activity.title = PREFIX + before.dom.toString()
            }
        }
        try {
            check(!gesture("stale-field-before-title-refresh", before, "field"))
            check(onUi { touches.count == deliveries }) { "The stale title permitted native input after document scroll" }
        } finally {
            onUi {
                activity.title = refreshedTitle
                session.contentDelegate = delegate
            }
        }
        check(scrolled.dom.getBoolean("menu") && scrolled.event("menu")?.getInt("count") == 1)
        Log.i(TAG, "refused=stale-field-after-document-scroll native_deliveries=0")
        onUi { scrollDocumentTo(0.0) }
        return frame("document returned to the original position") {
            it.documentScroll == before.documentScroll && it.rectangle("field") == before.rectangle("field") &&
                session.matchesDocumentScroll(it.documentScroll)
        }
    }

    private fun scrollDocumentTo(y: Double) {
        session.panZoomController.scrollTo(
            ScreenLength.zero(), ScreenLength.fromPixels(y), PanZoomController.SCROLL_BEHAVIOR_AUTO,
        )
    }

    private fun assertScriptControls(control: JSONObject) {
        val events = control.getJSONObject("events")
        for ((operation, type, target) in listOf(
            Triple("tap", "click", "target"),
            Triple("type", "input", "field"),
            Triple("dropdown", "change", "dropdown"),
            Triple("scroll", "scroll", "scroll"),
        )) {
            assertEvent(events.getJSONObject(operation), operation, type, target, trusted = false, once = true)
        }
        val before = control.getJSONObject("before")
        val after = control.getJSONObject("after")
        check(before.getInt("taps") == 0 && after.getInt("taps") == 1)
        check(before.getInt("dropdownChanges") == 0 && after.getInt("dropdownChanges") == 1)
        check(before.getString("value").isEmpty() && after.getString("value").isEmpty() &&
            before.getString("dropdown") == "blue" && after.getString("dropdown") == "blue" &&
            before.getDouble("scroll") == 0.0 && after.getDouble("scroll") == 0.0
        ) { "Synthetic observations must leave the controls' values and scroll position unchanged" }
    }

    private fun exerciseWindowTouch(initial: Frame): Frame {
        val element = "window-control"
        val target = onUi { checkNotNull(resolveTarget(initial, element)) }
        val before = onUi { touches.count }
        if (physicalTouch) {
            Log.i(TAG, "physical_touch_check: tap Window touch once on the phone within 90 seconds")
        } else {
            val screen = target.localPoint().apply { offset(target.origin.x.toFloat(), target.origin.y.toFloat()) }
            val downTime = SystemClock.uptimeMillis()
            B3TouchFixture.sendPlatformPointer(instrumentation, downTime, MotionEvent.ACTION_DOWN, screen)
            try {
                SystemClock.sleep(20)
                check(onUi { resolveTarget(initial, element) == target }) { "Window touch target moved" }
                B3TouchFixture.sendPlatformPointer(instrumentation, downTime, MotionEvent.ACTION_UP, screen)
            } catch (failure: Exception) {
                runCatching {
                    B3TouchFixture.sendPlatformPointer(instrumentation, downTime, MotionEvent.ACTION_CANCEL, screen)
                }.onFailure(failure::addSuppressed)
                throw failure
            }
        }
        val timeout = if (physicalTouch) 90_000L else WAIT_MS
        val tapped = frame("unmarked window touch click", timeout) {
            it.dom.getInt("windowClicks") == 1 && it.event("windowTouch") != null
        }
        val deliveries = onUi { touches.since(before) }
        check(deliveries.size >= 2 && deliveries.first().action == MotionEvent.ACTION_DOWN &&
            deliveries.last().action == MotionEvent.ACTION_UP &&
            deliveries.all {
                !it.marked && it.downTime == deliveries.first().downTime &&
                    it.touchscreen && target.pixels.contains(it.local.x, it.local.y) &&
                    abs(it.screen.x - it.local.x - target.origin.x) < 1 &&
                    abs(it.screen.y - it.local.y - target.origin.y) < 1
            }
        ) { "The window touch did not arrive unmarked at the owned view control: $deliveries" }
        val click = assertTrusted(tapped, "windowTouch", "click", element)
        checkClickPosition(click, target.css, atCentre = !physicalTouch)
        val method = if (physicalTouch) "physical-touch-check" else "platform-instrumentation"
        Log.i(TAG, "native_touch verified_unmarked=$method actions=${deliveries.size}")
        return tapped
    }

    private fun checkClickPosition(click: JSONObject, css: RectF, atCentre: Boolean) {
        val x = click.getDouble("clientX").toFloat()
        val y = click.getDouble("clientY").toFloat()
        check(css.contains(x, y)) { "Click landed outside its reported CSS rectangle: $click in $css" }
        if (atCentre) {
            check(abs(x - css.centerX()) <= 2 && abs(y - css.centerY()) <= 2) {
                "Click was not at the centre of its reported CSS rectangle: $click in $css"
            }
        }
    }

    private fun assertTrusted(
        frame: Frame,
        operation: String,
        type: String,
        target: String,
        once: Boolean = true,
    ): JSONObject = checkNotNull(frame.event(operation)).also {
        assertEvent(it, operation, type, target, trusted = true, once = once)
    }

    private fun assertEvent(
        observation: JSONObject,
        operation: String,
        type: String,
        target: String,
        trusted: Boolean,
        once: Boolean,
    ) {
        val count = observation.getInt("count")
        val trustedCount = observation.getInt("trustedCount")
        val untrustedCount = observation.getInt("untrustedCount")
        val allMatchTrust = if (trusted) trustedCount == count && untrustedCount == 0
        else untrustedCount == count && trustedCount == 0
        Log.i(TAG, "fixture_dom operation=$operation expected_trusted=$trusted observation=$observation")
        check(observation.getString("type") == type && observation.getString("target") == target &&
            observation.getBoolean("trusted") == trusted && allMatchTrust && (if (once) count == 1 else count > 0)
        ) { "Unexpected fixture $operation observation: $observation" }
    }

    private fun exerciseDropdown(initial: Frame): Frame {
        check(initial.hasUnchangedDropdown())
        val prompt = B3ChoiceFixture(activity, session) { currentFrame() != null }
        val previous = onUi { session.promptDelegate.also { session.promptDelegate = prompt } }
        try {
            tap("open-dropdown-for-cancel", initial, "dropdown")
            await("focused fixture dropdown dialog") { Unit.takeIf { prompt.hasFocusedDialog() } }
            onUi { prompt.cancel() }
            val canceled = frame("unchanged dropdown after cancel") { ownedViewVisible() && it.hasUnchangedDropdown() }

            // Wait for Gecko to process page input after the dialog releases Android window focus.
            tap("refocus-after-dropdown-cancel", canceled, "second")
            val refocused = frame("page focus restored after dropdown cancel") {
                it.dom.getString("focus") == "radio-green" && it.hasUnchangedDropdown()
            }
            tap("open-dropdown-for-selection", refocused, "dropdown")
            await("focused fixture dropdown dialog after reopening") { Unit.takeIf { prompt.hasFocusedDialog() } }
            onUi { prompt.chooseGreen() }
            val selected = frame("HTML dropdown value and change event") {
                ownedViewVisible() && it.dom.getString("dropdown") == "green" &&
                    it.dom.getInt("dropdownChanges") == 1 && it.event("dropdown") != null
            }
            assertTrusted(selected, "dropdown", "change", "dropdown")
            return selected
        } finally {
            onUi {
                try {
                    prompt.close()
                } finally {
                    session.promptDelegate = previous
                }
            }
        }
    }

    private fun queueFixedText(): FutureTask<Boolean>? = view.queueText(instrumentation, FIXTURE_TEXT, ::fixtureEditorFocused)

    private fun fixtureEditorFocused(): Boolean =
        ownedViewVisible() && view.isFocused && currentFrame()?.dom?.getString("focus") == "field"

    private fun frame(description: String, timeout: Long = WAIT_MS, matches: (Frame) -> Boolean): Frame =
        await(description, timeout) { currentFrame()?.takeIf(matches) }

    private fun currentFrame(): Frame? {
        if (!loadedFixture || view.session !== session) return null
        val title = activity.title.toString()
        if (!title.startsWith(PREFIX)) return null
        return Frame(JSONObject(title.removePrefix(PREFIX))).takeIf {
            it.dom.getString("page") == "b3-input" && it.dom.getString("url") == FIXTURE_URL
        }
    }

    private data class Viewport(val width: Float, val height: Float, val density: Float)

    private class Frame(val dom: JSONObject) {
        val documentScroll: PointF get() = PointF(dom.getDouble("documentX").toFloat(), dom.getDouble("documentY").toFloat())

        fun event(operation: String): JSONObject? = dom.getJSONObject("events").optJSONObject(operation)

        fun hasUnchangedDropdown(): Boolean =
            dom.getString("dropdown") == "blue" && dom.getInt("dropdownChanges") == 0 && event("dropdown") == null

        fun rectangle(element: String): RectF? {
            // Gecko can expose a layout rectangle for an option in a closed disclosure.
            if (element == "second" && !dom.getBoolean("menu")) return null
            val rect = dom.getJSONObject("rects").optJSONArray(element) ?: return null
            if (rect.length() != 4) return null
            val values = List(4) { rect.optDouble(it).toFloat() }
            if (values.any { !it.isFinite() }) return null
            return RectF(values[0], values[1], values[2], values[3])
        }

        fun viewport(): Viewport? {
            if (!dom.getBoolean("rendered") || dom.getDouble("scale") != 1.0 ||
                dom.getDouble("offsetX") != 0.0 || dom.getDouble("offsetY") != 0.0
            ) return null
            val width = dom.optDouble("width").toFloat()
            val height = dom.optDouble("height").toFloat()
            val density = dom.optDouble("density").toFloat()
            if (listOf(width, height, density).any { !it.isFinite() || it <= 0 }) return null
            return Viewport(width, height, density)
        }
    }

    private data class TouchTarget(val css: RectF, val pixels: RectF, val origin: Point, val viewport: Viewport) {
        fun localPoint(fraction: Float = 0.5f): PointF =
            PointF(pixels.centerX(), pixels.top + pixels.height() * fraction)
    }

    private fun resolveTarget(expected: Frame, element: String): TouchTarget? {
        if (!ownedViewVisible() || !hasUntransformedView()) return null
        val current = currentFrame() ?: return null
        val viewport = current.viewport() ?: return null
        val css = current.rectangle(element) ?: return null
        if (expected.viewport() != viewport || expected.rectangle(element) != css ||
            expected.documentScroll != current.documentScroll || !session.matchesDocumentScroll(current.documentScroll) ||
            css.isEmpty ||
            !RectF(0f, 0f, viewport.width, viewport.height).contains(css)
        ) return null

        val density = viewport.density
        if (abs(viewport.width * density - view.width) > density ||
            abs(viewport.height * density - view.height) > density
        ) return null
        val pixels = RectF(css.left * density, css.top * density, css.right * density, css.bottom * density)
        val visible = Rect()
        if (!view.getLocalVisibleRect(visible) || !RectF(visible).contains(pixels)) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return TouchTarget(css, pixels, Point(location[0], location[1]), viewport)
    }

    private fun tap(label: String, frame: Frame, element: String) {
        check(gesture(label, frame, element)) {
            val dimensions = onUi { "${view.width}x${view.height}" }
            "Fixture rectangle unavailable for $element in $dimensions: ${frame.dom}"
        }
    }

    private fun gesture(
        label: String,
        expected: Frame,
        element: String,
        startFraction: Float = 0.5f,
        endFraction: Float = startFraction,
    ): Boolean {
        check(startFraction > 0f && startFraction < 1f && endFraction > 0f && endFraction < 1f)
        var downTime = 0L
        var last: PointF? = null
        try {
            val target = onUi {
                resolveTarget(expected, element)?.also {
                    downTime = SystemClock.uptimeMillis()
                    val start = it.localPoint(startFraction)
                    last = start
                    Log.i(TAG, "actor=fixture-test command=$label route=owned-view target=$element local_px=$start")
                    touches.dispatch(downTime, MotionEvent.ACTION_DOWN, start)
                }
            } ?: return false
            if (startFraction != endFraction) {
                for (step in 1..6) {
                    SystemClock.sleep(16)
                    val progress = startFraction + (endFraction - startFraction) * (step / 6f)
                    onUi {
                        check(resolveTarget(expected, element) == target) { "Fixture target changed during $label" }
                        val point = target.localPoint(progress)
                        last = point
                        touches.dispatch(downTime, MotionEvent.ACTION_MOVE, point)
                    }
                }
            }
            SystemClock.sleep(20)
            onUi {
                check(resolveTarget(expected, element) == target) { "Fixture target changed during $label" }
                touches.dispatch(downTime, MotionEvent.ACTION_UP, target.localPoint(endFraction))
                last = null
            }
            return true
        } catch (failure: Exception) {
            last?.let { point ->
                runCatching {
                    onUi {
                        if (view.isAttachedToWindow && view.session === session) {
                            touches.dispatch(downTime, MotionEvent.ACTION_CANCEL, point)
                        }
                    }
                }.onFailure(failure::addSuppressed)
            }
            throw failure
        }
    }

    private fun ownedViewVisible(): Boolean =
        view.session === session && view.isAttachedToWindow && view.isShown && view.isEnabled &&
            view.hasWindowFocus() && view.display?.displayId == Display.DEFAULT_DISPLAY

    private fun hasUntransformedView(): Boolean {
        var ancestor: View? = view
        while (ancestor != null) {
            if (!ancestor.matrix.isIdentity) return false
            ancestor = ancestor.parent as? View
        }
        return true
    }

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
            if (::view.isInitialized) "view=${view.width}x${view.height} fixture=${currentFrame()?.dom}"
            else "title=${activity.title}"
        }
        error("Timed out waiting for $description. Last activity state: $observed")
    }

    private fun <T> onUi(action: () -> T): T = instrumentation.onUi(action)
}

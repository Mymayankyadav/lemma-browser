// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.shell.companion.CompanionDrawingHost
import org.lemma.browser.shell.companion.DrawingAttachment
import org.lemma.browser.shell.marks.B35PageTools
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import org.lemma.browser.testing.b35.ViewStepContractCheck
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.math.abs

internal object B35MarksFixture {
    @JvmStatic fun contract(instrumentation: Instrumentation) {
        instrumentation.context.assets.open("b35/browser-view-step.fixtures.json").bufferedReader().use {
            ViewStepContractCheck.verify(it.readText())
        }
    }

    @JvmStatic fun anchors(activity: MainActivity, instrumentation: Instrumentation) = withPage(activity, instrumentation) { page ->
        page.onUi {
            check(clearChip().visibility == View.GONE)
            val reply = tools.applyViewStep(annotation("pm:answer")).join().wireResult
            check(reply == "applied") { "The first annotation on the painted fixture returned $reply" }
            check(clearChip().visibility == View.VISIBLE)
        }
        page.await("the initial box is visible") { boxVisible(checkNotNull(geometry).elements.getValue("pm:answer").bounds) }
        page.onUi {
            val firstLayout = checkNotNull(geometry)
            val old = firstLayout.elements.getValue("pm:answer").bounds
            val moved = PageBox(old.left + 150, old.top, old.right + 150, old.bottom)
            var geckoTouches = 0
            gecko.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) geckoTouches++
                false
            }
            try {
                // Publish geometry while the previous Canvas frame is still painted.
                geometry = firstLayout.copy(elements = firstLayout.elements + ("pm:answer" to ViewPageElement(moved)))
                val (x, y) = coordinate(firstLayout.viewport, old.centerX, old.centerY)
                tap(viewport, x, y)
                check(geckoTouches == 0) { "A tap on the last painted mark reached Gecko" }
            } finally {
                gecko.setOnTouchListener(null)
                geometry = firstLayout
            }
        }
        page.onUi {
            hideForSheet = true
            check(tools.applyViewStep(annotation("pm:answer")).join().wireResult == "refused:region")
            check(clearChip().visibility == View.VISIBLE)
            check(!boxVisible(checkNotNull(geometry).elements.getValue("pm:answer").bounds))
            hideForSheet = false
        }
        val scrollStarted = SystemClock.uptimeMillis()
        page.await("the marks layer is aligned again after the sheet", start = scrollStarted) {
            viewportReady() && boxVisible(checkNotNull(geometry).elements.getValue("pm:answer").bounds)
        }
        val beforeScroll = page.onUi { checkNotNull(geometry).viewport }
        page.onUi {
            check(tools.applyViewStep(JSONObject().put("kind", "scroll_to").put("element_id", "pm:scroll-anchor"))
                .join().refusal == null)
        }
        var moved = false
        var aligned = false
        var frames = 0
        page.await("the mark follows Gecko scroll and scroll_to draws an outline", start = scrollStarted,
            diagnostic = { "moved=$moved aligned=$aligned frames=$frames" }) {
            val layout = geometry ?: return@await false
            if (layout.viewport.top <= beforeScroll.top + 20) return@await false
            moved = true
            if (!viewportReady()) return@await false
            aligned = true
            frames++
            boxVisible(layout.elements.getValue("pm:answer").bounds, layout.elements.getValue("pm:scroll-anchor").bounds)
        }
        page.await("the scroll target's outline clears") {
            val layout = geometry ?: return@await false
            viewportReady() && boxVisible(layout.elements.getValue("pm:answer").bounds) &&
                !boxVisible(layout.elements.getValue("pm:scroll-anchor").bounds)
        }
        val beforeLayout = page.onUi { checkNotNull(geometry).elements.getValue("pm:answer").bounds }
        page.onUi {
            val layout = checkNotNull(geometry)
            val control = layout.elements.getValue("pm:shift").bounds
            val (x, y) = coordinate(layout.viewport, control.centerX, control.centerY)
            tap(viewport, x, y)
        }
        page.await("the mark re-anchors after the page moves its element") {
            val new = checkNotNull(geometry).elements.getValue("pm:answer").bounds
            new.left > beforeLayout.left && boxVisible(new) && !boxVisible(beforeLayout)
        }
        page.onUi {
            check(clearChip().performClick())
            check(clearChip().visibility == View.GONE)
            check(tools.applyViewStep(annotation("pm:answer")).join().refusal == null)
            session.loadUri("about:blank")
        }
        page.await("navigation clears the chip and marks") { clearChip().visibility == View.GONE && geometry == null }
    }

    private class Fixture(val activity: MainActivity, val instrumentation: Instrumentation) : CompanionDrawingHost {
        val session = GeckoSession()
        val gecko = GeckoView(activity)
        val viewport = FrameLayout(activity)
        val chipRail = LinearLayout(activity)
        lateinit var tools: B35PageTools
        var geometry: ViewPageGeometry? = null
        var hideForSheet = false
        var contentPainted = false
        private var documentNumber = 0

        fun start() {
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                chipRail.minimumHeight = (48 * resources.displayMetrics.density).toInt()
                addView(chipRail, LinearLayout.LayoutParams(-1, -2))
                addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
            })
            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    if (title?.startsWith("B35:") == true) readGeometry(JSONObject(title.removePrefix("B35:")))
                }

                override fun onFirstContentfulPaint(session: GeckoSession) {
                    contentPainted = true
                }
            }
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    documentNumber++
                    contentPainted = false
                    geometry = null
                    tools.onNavigation()
                }
            }
            session.open(DriveRuntimeFixture.runtime(activity))
            gecko.setSession(session)
            viewport.addView(gecko, FrameLayout.LayoutParams(-1, -1))
            tools = B35PageTools(activity, viewport, gecko, chipRail, this)
            session.setActive(true)
            session.loadUri(CATALOGUE + "b35-drawing.html")
        }

        private fun readGeometry(data: JSONObject) {
            val raw = data.getJSONObject("rects")
            val elements = raw.keys().asSequence().associate { id ->
                "pm:$id" to ViewPageElement(box(raw.getJSONArray(id)))
            }
            geometry = ViewPageGeometry("fixture-$documentNumber", box(data.getJSONArray("view")), elements)
            viewport.postInvalidateOnAnimation()
        }

        override fun pageState() = ViewPageState(geometry, ViewSessionMode.LIVE, "fixture-attach",
            sheetOpen = hideForSheet, viewAllowed = true)

        override fun captureForDrawing(): CompletableFuture<RedactedDrawingFrame?> = error("Marks-only fixture")
        override fun addDrawing(attachment: DrawingAttachment) = error("Marks-only fixture")

        fun clearChip(): Button = chipRail.findViewById(org.lemma.browser.shell.R.id.b35_marks_clear)

        fun viewportReady(): Boolean {
            val css = geometry?.viewport ?: return false
            val layer = viewport.findViewById<View>(org.lemma.browser.shell.R.id.b35_marks_layer)
            if (layer.width <= 0 || layer.height <= 0 || gecko.width != layer.width || gecko.height != layer.height) return false
            val bounds = Rect().also(session::getSurfaceBounds)
            if (bounds.isEmpty) return false
            val projected = RectF(css.left.toFloat(), css.top.toFloat(), css.right.toFloat(), css.bottom.toFloat())
            Matrix().also(session::getPageToSurfaceMatrix).mapRect(projected)
            return abs(projected.left - bounds.left) <= 2 && abs(projected.top - bounds.top) <= 2 &&
                abs(projected.right - bounds.right) <= 2 && abs(projected.bottom - bounds.bottom) <= 2
        }

        fun coordinate(window: PageBox, x: Double, y: Double): Pair<Float, Float> =
            ((x - window.left) / window.width * gecko.width).toFloat() to
                ((y - window.top) / window.height * gecko.height).toFloat()

        fun boxVisible(vararg targets: PageBox): Boolean {
            val layer = viewport.findViewById<View>(org.lemma.browser.shell.R.id.b35_marks_layer)
            if (layer.width < 1 || layer.height < 1) return false
            val window = geometry?.viewport ?: return false
            val bitmap = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
            try {
                layer.draw(Canvas(bitmap))
                val blue = setOf(LemmaTokens.warmPaper.trustAi.toInt(), LemmaTokens.warmGraphite.trustAi.toInt())
                // Both boxes must be blue in the same drawing of the native layer.
                return targets.all { target ->
                    val (firstX, firstY) = coordinate(window, target.left, target.top)
                    val (lastX, lastY) = coordinate(window, target.right, target.bottom)
                    val y = (firstY.toInt() + 1).coerceIn(0, bitmap.height - 1)
                    val x0 = firstX.toInt().coerceIn(0, bitmap.width - 1)
                    val x1 = lastX.toInt().coerceIn(0, bitmap.width - 1)
                    lastY > y && (x0..x1).any { bitmap.getPixel(it, y) in blue }
                }
            } finally {
                bitmap.recycle()
            }
        }

        fun <T> onUi(block: Fixture.() -> T): T {
            val result = CompletableFuture<T>()
            instrumentation.runOnMainSync { result.completeWith(runCatching { block() }) }
            try {
                return result.join()
            } catch (failure: CompletionException) {
                throw failure.cause ?: failure
            }
        }

        fun await(event: String, start: Long = SystemClock.uptimeMillis(), diagnostic: () -> String = { "" },
            done: Fixture.() -> Boolean) {
            while (SystemClock.uptimeMillis() - start < 20_000) {
                if (onUi(done)) return
                SystemClock.sleep(50)
            }
            error("B35 fixture did not observe $event after ${SystemClock.uptimeMillis() - start} ms ${diagnostic()}")
        }

        fun close() {
            tools.close()
            gecko.releaseSession()
            session.close()
        }
    }

    private fun <T> CompletableFuture<T>.completeWith(outcome: Result<T>) {
        outcome.fold(::complete, ::completeExceptionally)
    }

    private fun withPage(activity: MainActivity, instrumentation: Instrumentation, check: (Fixture) -> Unit) {
        val created = CompletableFuture<Fixture>()
        instrumentation.runOnMainSync { created.completeWith(runCatching { Fixture(activity, instrumentation) }) }
        val page = created.join()
        try {
            page.onUi { start() }
            page.await("painted Gecko viewport aligned with the native marks layer and owner focus") {
                contentPainted && viewportReady() && activity.hasWindowFocus()
            }
            check(page)
        } finally {
            page.onUi { close() }
        }
    }

    private fun annotation(id: String) = JSONObject("""{"kind":"annotate","marks":[{"type":"box","target":{"element_id":"$id"}}]}""")

    private fun box(array: JSONArray) = PageBox(array.getDouble(0), array.getDouble(1), array.getDouble(2), array.getDouble(3))

    private fun tap(view: View, x: Float, y: Float) = draw(view, listOf(x to y, x to y))

    private fun draw(view: View, points: List<Pair<Float, Float>>) {
        val time = SystemClock.uptimeMillis()
        points.forEachIndexed { index, (x, y) ->
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                view.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }
}

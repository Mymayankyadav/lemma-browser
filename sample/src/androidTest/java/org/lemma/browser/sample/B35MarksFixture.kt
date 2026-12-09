// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewPageElement
import org.lemma.browser.agent.watch.ViewPageGeometry
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuRegistry
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.companion.CompanionDrawingHost
import org.lemma.browser.shell.companion.DrawingAttachment
import org.lemma.browser.shell.companion.DrawingImage
import org.lemma.browser.shell.companion.DrawingRedactionReason
import org.lemma.browser.shell.marks.B35PageTools
import org.lemma.browser.shell.marks.DrawingChip
import org.lemma.browser.shell.companion.CompanionDrawingCapture
import org.lemma.browser.shell.companion.CompanionTab
import org.lemma.browser.shell.marks.RedactedDrawingFrame
import org.lemma.browser.testing.b35.ViewStepContractCheck
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal object B35MarksFixture {
    @JvmStatic fun contract(instrumentation: Instrumentation) {
        instrumentation.context.assets.open("b35/browser-view-step.fixtures.json").bufferedReader().use {
            ViewStepContractCheck.verify(it.readText())
        }
    }

    @JvmStatic fun capture(activity: MainActivity, instrumentation: Instrumentation) = withPage(activity, instrumentation) { page ->
        page.onUi {
            neverAsk = true
            check(tools.beginDrawing().wireResult == "refused:never_ask")
            check(captures == 0)
            neverAsk = false
            val layout = checkNotNull(geometry)
            val field = layout.elements.getValue("pm:pin").bounds
            val (x, y) = coordinate(layout.viewport, field.centerX, field.centerY)
            tap(viewport, x, y)
        }
        page.await("the web field has focus") { focused == "pin" }
        page.onUi {
            refuseNextCapture = true
            check(ask.performLongClick())
        }
        page.await("the first redacted freeze recovers from an unavailable proof") {
            captures >= 2 && drawingView() != null && frameReady
        }
        page.onUi { check(activity.currentFocus === drawingView() && !gecko.hasFocus()) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_5)
        instrumentation.waitForIdleSync()
        page.onUi {
            check(pageKeys == 0)
            tools.cancelDrawing()
            check(attachment == null)
            // Drop the editable's focus before checking the individual field masks.
            tap(viewport, 10f, 110f)
        }
        page.await("focus left the editable") { focused != "pin" }
        page.onUi {
            frameReady = false
            check(pen.performClick())
        }
        page.await("the composer pen opens drawing") { drawingView() != null && frameReady }
        page.onUi {
            tools.cancelDrawing()
            frameReady = false
            check(shortcut.performClick())
        }
        page.await("the toolbar shortcut opens drawing") { drawingView() != null && frameReady }
        page.onUi {
            tools.cancelDrawing()
            frameReady = false
            check(menu.perform(MenuIds.DrawToAsk, MenuContext(MenuTarget.PAGE, isPrivate = false)))
        }
        page.await("the B30 menu opens drawing") { drawingView() != null && frameReady }
        val beforeGesture = page.onUi { captures }
        page.onUi {
            val drawing = checkNotNull(drawingView())
            val window = checkNotNull(geometry).viewport
            val from = coordinate(window, 21.0, 132.0)
            val to = coordinate(window, 200.0, 494.0)
            checkNotNull(findButton(drawing, "Pen · Rose"))
            // A pen loop gives the attachment both an ink path and the enclosed page-map text.
            draw(drawing, listOf(from, to.first to from.second, to, from.first to to.second, from))
            check(attachment == null)
            withholdGeometry = true
            frameReady = false
            pinch(drawing)
            pinch(drawing)
        }
        SystemClock.sleep(350)
        page.onUi {
            check(drawingView() != null && captures == beforeGesture)
            withholdGeometry = false
        }
        page.await("the latest multi-finger gesture refreezes without losing the drawing") {
            captures > beforeGesture && frameReady && drawingView() != null
        }
        val baseline = page.onUi {
            val pixels = CompletableFuture<Bitmap>()
            gecko.capturePixels().accept(pixels::complete, pixels::completeExceptionally)
            pixels
        }.get(5, TimeUnit.SECONDS)
        page.onUi {
            val drawing = checkNotNull(drawingView())
            val submit = checkNotNull(findButton(drawing, "Ask"))
            check(submit.isEnabled)
            check(submit.performClick())
            val sentToComposer = checkNotNull(attachment)
            check(sentToComposer.markCount == 1)
            check(sentToComposer.elements.map { it.text } == listOf("Second row"))
            check(sentToComposer.cropped.width < sentToComposer.wholeScreen.width)
            val frame = checkNotNull(geometry)
            try {
                verifyOpaque(sentToComposer.cropped, sentToComposer.anchor(false).pageBounds, frame, baseline)
                verifyOpaque(sentToComposer.wholeScreen, sentToComposer.anchor(true).pageBounds, frame, baseline)
            } finally {
                baseline.recycle()
            }
            val chip = DrawingChip(activity, sentToComposer) {}
            val expand = checkNotNull(findButton(chip, "Drawing · 1 mark"))
            check(!chip.expanded)
            expand.performClick()
            check(chip.expanded && sentToComposer.image(chip.expanded) === sentToComposer.wholeScreen)
        }
        val retained = AtomicReference<Bitmap>()
        val failed = page.onUi {
            RedactedDrawingFrame.capture(gecko, ::pageState, emptyList()) { original ->
                retained.set(original)
                error("Synthetic verifier failed")
            }
        }
        check(failed.get(5, TimeUnit.SECONDS) == null)
        page.await("the failing verifier's compositor frame was recycled") { retained.get()?.isRecycled == true }
    }

    @JvmStatic fun anchors(activity: MainActivity, instrumentation: Instrumentation) = withPage(activity, instrumentation) { page ->
        page.onUi {
            check(clearChip().visibility == View.GONE)
            check(tools.applyViewStep(annotation("pm:answer")).join().wireResult == "applied")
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
        val beforeScroll = page.onUi { checkNotNull(geometry).viewport }
        page.onUi {
            check(tools.applyViewStep(JSONObject().put("kind", "scroll_to").put("element_id", "pm:scroll-anchor"))
                .join().refusal == null)
        }
        page.await("the mark follows Gecko scroll and scroll_to draws an outline") {
            val layout = geometry ?: return@await false
            layout.viewport.top > beforeScroll.top + 20 && boxVisible(layout.elements.getValue("pm:answer").bounds) &&
                boxVisible(layout.elements.getValue("pm:scroll-anchor").bounds)
        }
        page.await("the scroll target's outline clears") {
            !boxVisible(checkNotNull(geometry).elements.getValue("pm:scroll-anchor").bounds)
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
        val pen = Button(activity)
        val ask = Button(activity)
        val shortcut = Button(activity)
        val menu = MenuRegistry()
        lateinit var tools: B35PageTools
        private lateinit var capture: CompanionDrawingCapture
        private var address = "about:blank"
        var geometry: ViewPageGeometry? = null
        var hideForSheet = false
        var neverAsk = false
        var frameReady = false
        var withholdGeometry = false
        var focused = ""
        var pageKeys = 0
        var captures = 0
        var refuseNextCapture = false
        var attachment: DrawingAttachment? = null
        private var documentNumber = 0
        private val reasons = mapOf("password" to DrawingRedactionReason.PASSWORD, "otp" to DrawingRedactionReason.OTP,
            "pin" to DrawingRedactionReason.PIN, "card" to DrawingRedactionReason.CARD,
            "payment" to DrawingRedactionReason.PAYMENT, "suggestion" to DrawingRedactionReason.CARD, "editor" to null)

        fun start() {
            activity.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                chipRail.minimumHeight = (48 * resources.displayMetrics.density).toInt()
                addView(chipRail, LinearLayout.LayoutParams(-1, -2))
                addView(viewport, LinearLayout.LayoutParams(-1, 0, 1f))
                addView(LinearLayout(activity).apply {
                    addView(pen.apply { text = "Pen" })
                    addView(ask.apply { text = "Ask" })
                    addView(shortcut.apply { text = "Draw" })
                })
            })
            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    if (title?.startsWith("B35:") == true) readGeometry(JSONObject(title.removePrefix("B35:")))
                }
            }
            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    address = url
                    documentNumber++
                    geometry = null
                    tools.onNavigation()
                }
            }
            session.open(DriveRuntimeFixture.runtime(activity))
            gecko.setSession(session)
            viewport.addView(gecko, FrameLayout.LayoutParams(-1, -1))
            capture = checkNotNull(CompanionDrawingCapture.mount(gecko, {
                CompanionTab("b35-fixture", "b35-fixture", address)
            }))
            tools = B35PageTools(activity, viewport, gecko, chipRail, this)
            tools.bindDrawingEntries(menu, pen, ask, shortcut) {}
            session.setActive(true)
            session.loadUri(CATALOGUE + "b35-drawing.html")
        }

        private fun readGeometry(data: JSONObject) {
            val raw = data.getJSONObject("rects")
            val elements = raw.keys().asSequence().associate { id ->
                "pm:$id" to ViewPageElement(box(raw.getJSONArray(id)), if (id == "answer") "Second row" else "",
                    secure = id in reasons)
            }
            geometry = ViewPageGeometry("fixture-$documentNumber", box(data.getJSONArray("view")), elements)
            focused = data.optString("focused")
            pageKeys = data.optInt("pageKeys")
            viewport.postInvalidateOnAnimation()
        }

        override fun pageState() = ViewPageState(geometry.takeUnless { withholdGeometry }, ViewSessionMode.LIVE, "fixture-attach",
            neverAsk = neverAsk, sheetOpen = hideForSheet, viewAllowed = true)

        override fun captureForDrawing(): CompletableFuture<RedactedDrawingFrame?> {
            frameReady = false
            captures++
            if (refuseNextCapture) {
                refuseNextCapture = false
                return CompletableFuture.completedFuture(null)
            }
            val ready = capture.capture(::pageState)
            ready.whenComplete { frame, _ ->
                viewport.post { frameReady = frame != null }
            }
            return ready
        }

        override fun addDrawing(attachment: DrawingAttachment) { this.attachment = attachment }

        fun drawingView(): View? = viewport.findViewById(org.lemma.browser.shell.R.id.b35_drawing_overlay)
        fun clearChip(): Button = chipRail.findViewById(org.lemma.browser.shell.R.id.b35_marks_clear)
        fun coordinate(window: PageBox, x: Double, y: Double): Pair<Float, Float> =
            ((x - window.left) / window.width * gecko.width).toFloat() to
                ((y - window.top) / window.height * gecko.height).toFloat()

        fun boxVisible(target: PageBox): Boolean {
            val layer = viewport.findViewById<View>(org.lemma.browser.shell.R.id.b35_marks_layer)
            if (layer.width < 1 || layer.height < 1) return false
            val window = geometry?.viewport ?: return false
            val (firstX, firstY) = coordinate(window, target.left, target.top)
            val (lastX, lastY) = coordinate(window, target.right, target.bottom)
            val bitmap = Bitmap.createBitmap(layer.width, layer.height, Bitmap.Config.ARGB_8888)
            try {
                layer.draw(Canvas(bitmap))
                val blue = setOf(LemmaTokens.warmPaper.trustAi.toInt(), LemmaTokens.warmGraphite.trustAi.toInt())
                val y = (firstY.toInt() + 1).coerceIn(0, bitmap.height - 1)
                val x0 = firstX.toInt().coerceIn(0, bitmap.width - 1)
                val x1 = lastX.toInt().coerceIn(0, bitmap.width - 1)
                if (lastY <= y) return false
                return (x0..x1).any { bitmap.getPixel(it, y) in blue }
            } finally {
                bitmap.recycle()
            }
        }

        fun <T> onUi(block: Fixture.() -> T): T {
            val result = CompletableFuture<T>()
            instrumentation.runOnMainSync { result.completeWith(runCatching { block() }) }
            return result.join()
        }

        fun await(event: String, done: Fixture.() -> Boolean) {
            val start = SystemClock.uptimeMillis()
            while (SystemClock.uptimeMillis() - start < 20_000) {
                if (onUi(done)) return
                SystemClock.sleep(50)
            }
            error("B35 fixture did not observe $event")
        }

        fun close() {
            tools.close()
            capture.close()
            gecko.releaseSession()
            session.close()
        }
    }

    private fun <T> CompletableFuture<T>.completeWith(outcome: Result<T>) {
        outcome.fold(::complete, ::completeExceptionally)
    }

    private fun withPage(activity: MainActivity, instrumentation: Instrumentation, check: (Fixture) -> Unit) {
        val page = Fixture(activity, instrumentation)
        try {
            page.onUi { start() }
            page.await("Gecko layout and owner focus") { geometry != null && gecko.width > 0 && activity.hasWindowFocus() }
            check(page)
        } finally {
            page.onUi { close() }
        }
    }

    private fun verifyOpaque(saved: DrawingImage, imageOnPage: PageBox, geometry: ViewPageGeometry, baseline: Bitmap) {
        check(saved.width <= 1600 && saved.height <= 1600 && saved.jpeg.size <= 1_048_576)
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(saved.jpeg, 0, saved.jpeg.size))
        try {
            check(saved.redactions.map { it.reason }.toSet() == DrawingRedactionReason.entries.toSet())
            val fields = geometry.elements.filterValues { it.secure }
            check(fields.size == 7)
            val output = PageBox(0.0, 0.0, bitmap.width.toDouble(), bitmap.height.toDouble())
            val original = PageBox(0.0, 0.0, baseline.width.toDouble(), baseline.height.toDouble())
            for ((id, field) in fields) {
                val inside = field.bounds.inset(3.0)
                check(imageOnPage.contains(inside)) { "$id is missing from the fixture crop" }
                val region = imageOnPage.project(inside, output)
                var highContrast = 0
                for (y in region.top.toInt() + 1 until region.bottom.toInt() - 1) {
                    for (x in region.left.toInt() + 1 until region.right.toInt() - 1) {
                        val docX = imageOnPage.left + x * imageOnPage.width / output.width
                        val docY = imageOnPage.top + y * imageOnPage.height / output.height
                        val sourceX = ((docX - geometry.viewport.left) * original.width / geometry.viewport.width).toInt()
                        val sourceY = ((docY - geometry.viewport.top) * original.height / geometry.viewport.height).toInt()
                        val before = baseline.getPixel(sourceX, sourceY)
                        if (Color.red(before) > Color.green(before) + 60 && Color.red(before) > Color.blue(before) + 60) highContrast++
                        val pixel = bitmap.getPixel(x, y)
                        check(Color.red(pixel) < 35 && Color.green(pixel) < 35 && Color.blue(pixel) < 35) { "$id painted through" }
                    }
                }
                check(highContrast > 10) { "$id did not render its independent high-contrast template" }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun annotation(id: String) = JSONObject("""{"kind":"annotate","marks":[{"type":"box","target":{"element_id":"$id"}}]}""")

    private fun box(array: JSONArray) = PageBox(array.getDouble(0), array.getDouble(1), array.getDouble(2), array.getDouble(3))

    private fun findButton(root: View, label: String): Button? {
        if (root is Button && root.text.toString() == label) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) {
            findButton(root.getChildAt(index), label)?.let { return it }
        }
        return null
    }

    private fun tap(view: View, x: Float, y: Float) = draw(view, listOf(x to y, x to y))

    private fun pinch(view: View) {
        val now = SystemClock.uptimeMillis()
        val first = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val second = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val left = MotionEvent.PointerCoords().apply { x = view.width * 0.3f; y = view.height * 0.6f; pressure = 1f }
        val right = MotionEvent.PointerCoords().apply { x = view.width * 0.7f; y = view.height * 0.6f; pressure = 1f }
        fun event(action: Int, two: Boolean) {
            val input = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, if (two) 2 else 1,
                if (two) arrayOf(first, second) else arrayOf(first), if (two) arrayOf(left, right) else arrayOf(left),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                view.dispatchTouchEvent(input)
            } finally {
                input.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN, false)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), true)
        event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), true)
        event(MotionEvent.ACTION_UP, false)
    }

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

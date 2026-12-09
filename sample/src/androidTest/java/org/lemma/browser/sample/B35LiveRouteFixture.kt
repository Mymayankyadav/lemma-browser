// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.PageBox
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAuditPhase
import org.lemma.browser.agent.watch.WatchOperation
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.WatchRuntimeFixture
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionProtectedSurfaces
import org.lemma.browser.shell.marks.DrawingChip
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A Drawing-only Send and then a Whole page Send. Each Live step targets the IDs in its own upload. */
internal object B35LiveRouteFixture {
    fun run(activity: MainActivity, test: Instrumentation, tls: Bf4PasskeyTlsFixture, drawLoop: (View) -> Unit) {
        val orientation = activity.requestedOrientation
        test.runOnMainSync { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        try { runDocked(activity, test, tls, drawLoop) }
        finally { test.runOnMainSync { activity.requestedOrientation = orientation } }
    }

    private fun runDocked(activity: MainActivity, test: Instrumentation, tls: Bf4PasskeyTlsFixture, drawLoop: (View) -> Unit) {
        fun <T> onUi(work: () -> T): T {
            val result = CompletableFuture<T>()
            test.runOnMainSync { runCatching(work).fold(result::complete, result::completeExceptionally) }
            return result.get(8, TimeUnit.SECONDS)
        }
        fun await(label: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            do {
                if (condition()) return
                SystemClock.sleep(50)
            } while (SystemClock.elapsedRealtime() < deadline)
            error("Timed out waiting for $label")
        }
        fun choose(label: String) = await("the $label option") {
            val row = test.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
                ?.firstOrNull { it.text?.toString() == label }
            row?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true ||
                row?.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        fun gecko() = activity.tray.descendants().filterIsInstance<GeckoView>().single { it.isShown }
        await("landscape browser") { onUi {
            activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        } }
        val installed = CompletableFuture<WebExtension>()
        onUi {
            activity.companion.hide()
            WatchRuntimeFixture.install(DriveRuntimeFixture.runtime(activity)).accept({ extension ->
                installed.complete(checkNotNull(extension))
            }, { failure -> installed.completeExceptionally(checkNotNull(failure)) })
        }
        val extension = installed.get(10, TimeUnit.SECONDS)
        val url = tls.registerPage(URI(CATALOGUE + "b35-live-results.html")).toString()
        val relay = checkNotNull(activity.companionFixture)
        onUi {
            activity.findViewById<EditText>(R.id.browser_address).apply {
                setText(url)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
        await("the results page") { onUi {
            activity.tray.selectedPersonalTab()?.address == url && activity.title.toString() == "Live results"
        } }
        val attached = onUi { relay.confirm(mode = ViewSessionMode.LIVE) }
        await("BF4 bound in the selected Companion document") { onUi {
            val delegate = gecko().session?.webExtensionController?.getMessageDelegate(extension, "lemma.watch_view")
            delegate is WatchSession && delegate.hasDocument
        } }
        val fullWidth = onUi { gecko().width }
        fun send(question: String): JSONObject {
            val previous = onUi { relay.messages.size }
            onUi {
                activity.findViewById<EditText>(R.id.companion_compose).setText(question)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await("one committed owner message") { onUi {
                relay.messages.size == previous + 1 && activity.findViewById<View>(R.id.b35_drawing_chip) == null &&
                    activity.companion.descendants().none { it.contentDescription == "Remove Whole page" }
            } }
            return onUi {
                val captures = relay.messages.values.last().getJSONObject("payload").getJSONArray("capture_ids")
                check(captures.length() == 1)
                relay.uploads.getValue(captures.getString(0))
            }
        }
        fun hideCompanion(pageWidth: Int = fullWidth) {
            onUi { check(activity.companion.descendants().single { it.contentDescription == "More Companion options" }.performClick()) }
            choose("Hide Companion")
            await("the focused page with the sheet dismissed") { onUi {
                activity.hasWindowFocus() && gecko().width == pageWidth && !activity.findViewById<View>(R.id.companion_compose).isShown
            } }
        }
        fun submit(command: JSONObject) = onUi {
            val tab = checkNotNull(activity.tray.selectedPersonalTab()).id
            relay.viewStep(command, attached, tab)
        }
        fun step(command: JSONObject) = submit(command).get(10, TimeUnit.SECONDS)
        fun hideResult(id: String) = step(JSONObject().put("kind", "hide").put("element_ids", JSONArray().put(id)))
        fun annotation(target: JSONObject): JSONObject {
            val box = JSONObject().put("type", "box").put("target", target)
            return JSONObject().put("kind", "annotate").put("marks", JSONArray().put(box))
        }
        fun annotate(target: JSONObject) = step(annotation(target))

        onUi { activity.companion.open() }
        await("the docked composer narrows Gecko") { onUi { gecko().width < fullWidth } }
        onUi { check(activity.findViewById<Button>(R.id.b35_composer_pen).performClick()) }
        await("a circle around the result headings") { onUi {
            val overlay = activity.findViewById<View>(R.id.b35_drawing_overlay) ?: return@onUi false
            val ask = overlay.descendants().filterIsInstance<Button>().single { it.text == "Ask" }
            if (gecko().width != fullWidth) return@onUi false
            if (!ask.isEnabled) drawLoop(overlay)
            ask.isEnabled && ask.performClick()
        } }
        await("the Drawing chip back in the docked panel") { onUi {
            activity.findViewById<View>(R.id.b35_drawing_chip)?.isShown == true && gecko().width < fullWidth
        } }
        val frozen = onUi { activity.findViewById<DrawingChip>(R.id.b35_drawing_chip).attachment }
        val drawing = send("Hide the circled lamp")
        check(drawing.getString("kind") == "area" && drawing.has("strokes"))
        val ids = drawing.getJSONArray("element_ids")
        val shared = (0 until ids.length()).map(ids::getString).toSet()
        fun drawnId(name: String) = frozen.elements.first { it.text == name && it.elementId in shared }.elementId

        val image = drawing.getJSONObject("image")
        val width = image.getInt("width")
        val height = image.getInt("height")
        val crop = frozen.anchor(false)
        check(crop.width == width && crop.height == height)
        // The public left margin is exposed even while the landscape panel narrows Gecko.
        val x = width / 8
        val y = height / 2
        val rect = JSONObject().put("x", x).put("y", y).put("w", 8).put("h", 8)
        val pixels = PageBox(x.toDouble(), y.toDouble(), x + 8.0, y + 8.0)
        val expected = PageBox(0.0, 0.0, width.toDouble(), height.toDouble()).project(pixels, crop.pageBounds)
        val viewport = frozen.anchor(true).pageBounds
        check(crop.redactedPixels.none(pixels::intersects))
        val target = JSONObject().put("capture_id", drawing.getString("capture_id")).put("rect", rect)
        check(onUi { !activity.findViewById<View>(R.id.b35_marks_clear).isShown })
        val reply = submit(annotation(target))
        await("the single capture reply is held while docked") { onUi {
            check(!reply.isDone) { "The capture reply finished in the docked layout: ${reply.getNow(null)}" }
            val clear = activity.findViewById<Button>(R.id.b35_marks_clear)
            gecko().width < fullWidth && activity.findViewById<View>(R.id.companion_compose).isShown &&
                clear.isShown && clear.text == activity.getString(R.string.b35_marks_clear, 1) &&
                activity.findViewById<View>(R.id.b35_marks_layer).alpha == 0f
        } }
        hideCompanion()
        check(reply.get(10, TimeUnit.SECONDS) == "applied") { "Hide discarded the pending capture reply" }
        await("the mark at the sent crop's coordinates after Hide") { onUi {
            activity.findViewById<View>(R.id.b35_marks_layer).alpha == 1f && activity.markPaintedAt(expected, viewport)
        } }
        check(step(JSONObject().put("kind", "clear_marks")) == "applied")
        check(hideResult(drawnId("Reading chair")).startsWith("refused:")) { "Live hid a result containing a password field" }
        check(hideResult(drawnId("Desk lamp")) == "applied") { "Live did not hide the circled result with a public thumbnail" }
        await("the hidden result and its guarded result audit") { onUi {
            activity.title.toString() == "Desk lamp hidden" &&
                relay.watchAudit.any { it.operation == WatchOperation.HIDE && it.phase == WatchAuditPhase.RESULT && it.applied }
        } }
        fun shareHeading(question: String, name: String): String {
            onUi {
                activity.companion.open()
                check(activity.companion.descendants().single { it.contentDescription == "Add context" }.performClick())
            }
            choose("Whole page")
            await("the staged Whole page") { onUi {
                activity.companion.descendants().any { it.contentDescription == "Remove Whole page" }
            } }
            val page = send(question)
            val map = JSONObject(page.getString("text")).getJSONArray("elements")
            return (0 until map.length()).map(map::getJSONObject)
                .single { it.optString("role") == "heading" && it.optString("name") == name }.getString("id")
        }
        val book = shareHeading("Hide the book stand", "Book stand")
        val heading = JSONObject().put("element_id", book)
        try {
            onUi { relay.protectedSurfaces = CompanionProtectedSurfaces(paymentHandover = true) }
            check(annotate(heading) == "refused:region")
        } finally { onUi { relay.protectedSurfaces = CompanionProtectedSurfaces() } }
        check(annotate(heading) == "applied") { "The open Companion discarded a Live reply on an exposed result" }
        await("the accepted element mark stays hidden under the open Companion") { onUi {
            activity.findViewById<View>(R.id.companion_compose).isShown && activity.findViewById<View>(R.id.b35_marks_clear).isShown &&
                activity.findViewById<View>(R.id.b35_marks_layer).alpha == 0f
        } }
        hideCompanion()
        await("Hide reveals the element reply") { onUi { activity.findViewById<View>(R.id.b35_marks_layer).alpha == 1f } }
        check(step(JSONObject().put("kind", "clear_marks")) == "applied")
        check(hideResult(book) == "applied")
        await("the result hidden from the shared Whole page") { onUi { activity.title.toString() == "Book stand hidden" } }

        // On phones the portrait panel can cover Gecko instead of docking beside it.
        if (onUi { activity.resources.configuration.smallestScreenWidthDp < 600 }) {
            onUi { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            await("the portrait phone page") { onUi {
                activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT && gecko().width < fullWidth
            } }
            val pageWidth = onUi { gecko().width }
            val chair = JSONObject().put("element_id", shareHeading("Mark the reading chair", "Reading chair"))
            onUi { check(activity.companion.descendants().single { it.contentDescription == "More Companion options" }.performClick()) }
            choose("Full")
            await("the full Companion covers the page") { onUi {
                val panel = activity.findViewById<View>(R.id.companion_panel)
                activity.hasWindowFocus() && !panel.isLayoutRequested && panel.height >= gecko().height
            } }
            check(annotate(chair) == "refused:region") { "A reply placed a mark beneath the full Companion" }
            hideCompanion(pageWidth)
            check(annotate(chair) == "applied")
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}

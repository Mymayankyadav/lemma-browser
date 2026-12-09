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
        fun step(command: JSONObject) = onUi {
            val tab = checkNotNull(activity.tray.selectedPersonalTab()).id
            relay.viewStep(command, attached, tab)
        }.get(10, TimeUnit.SECONDS)
        fun hideResult(id: String) = step(JSONObject().put("kind", "hide").put("element_ids", JSONArray().put(id)))
        fun annotate(target: JSONObject): String {
            val box = JSONObject().put("type", "box").put("target", target)
            return step(JSONObject().put("kind", "annotate").put("marks", JSONArray().put(box)))
        }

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
        val drawn = onUi { activity.findViewById<DrawingChip>(R.id.b35_drawing_chip).attachment.elements }
        val drawing = send("Hide the circled lamp")
        check(drawing.getString("kind") == "area" && drawing.has("strokes"))
        val ids = drawing.getJSONArray("element_ids")
        val shared = (0 until ids.length()).map(ids::getString).toSet()
        fun drawnId(name: String) = drawn.first { it.text == name && it.elementId in shared }.elementId
        val lamp = JSONObject().put("element_id", drawnId("Desk lamp"))
        try {
            onUi { relay.protectedSurfaces = CompanionProtectedSurfaces(paymentHandover = true) }
            check(annotate(lamp) == "refused:region")
        } finally { onUi { relay.protectedSurfaces = CompanionProtectedSurfaces() } }
        check(annotate(lamp) == "applied") { "The open Companion discarded a Live reply on an exposed result" }
        await("the accepted mark stays hidden under the open Companion") { onUi {
            activity.findViewById<View>(R.id.companion_compose).isShown && activity.findViewById<View>(R.id.b35_marks_clear).isShown &&
                activity.findViewById<View>(R.id.b35_marks_layer).alpha == 0f
        } }
        hideCompanion()
        await("Hide reveals the Live reply") { onUi { activity.findViewById<View>(R.id.b35_marks_layer).alpha == 1f } }
        check(step(JSONObject().put("kind", "clear_marks")) == "applied")

        val image = drawing.getJSONObject("image")
        val rect = JSONObject().put("x", image.getInt("width") * 94 / 100).put("y", image.getInt("height") / 2)
            .put("w", 5).put("h", 5)
        val target = JSONObject().put("capture_id", drawing.getString("capture_id")).put("rect", rect)
        check(annotate(target) == "applied") {
            "Docking and hiding the composer lost the frozen capture anchor"
        }
        await("the capture mark on the restored landscape page") { onUi { activity.findViewById<View>(R.id.b35_marks_clear).isShown } }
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
        hideCompanion()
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

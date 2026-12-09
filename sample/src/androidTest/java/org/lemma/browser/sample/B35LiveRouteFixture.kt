// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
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
import org.lemma.browser.shell.marks.DrawingChip
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A Drawing-only Send and then a Whole page Send. Each Live step targets the IDs in its own upload. */
internal object B35LiveRouteFixture {
    fun run(activity: MainActivity, test: Instrumentation, tls: Bf4PasskeyTlsFixture, drawLoop: (View) -> Unit) {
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
            val view = activity.tray.descendants().filterIsInstance<GeckoView>().single { it.isShown }
            val delegate = view.session?.webExtensionController?.getMessageDelegate(extension, "lemma.watch_view")
            delegate is WatchSession && delegate.hasDocument
        } }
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
            onUi { check(activity.companion.descendants().single { it.contentDescription == "More Companion options" }.performClick()) }
            choose("Hide Companion")
            await("the focused page with the sheet dismissed") { onUi {
                activity.hasWindowFocus() && !activity.findViewById<View>(R.id.companion_compose).isShown
            } }
            return onUi {
                val captures = relay.messages.values.last().getJSONObject("payload").getJSONArray("capture_ids")
                check(captures.length() == 1)
                relay.uploads.getValue(captures.getString(0))
            }
        }
        fun hideResult(id: String) = onUi {
            val tab = checkNotNull(activity.tray.selectedPersonalTab()).id
            relay.viewStep(JSONObject().put("kind", "hide")
                .put("element_ids", JSONArray().put(id)), attached, tab)
        }.get(10, TimeUnit.SECONDS)

        onUi {
            activity.companion.open()
            check(activity.findViewById<Button>(R.id.b35_composer_pen).performClick())
        }
        await("a circle around the result headings") { onUi {
            val overlay = activity.findViewById<View>(R.id.b35_drawing_overlay) ?: return@onUi false
            val ask = overlay.descendants().filterIsInstance<Button>().single { it.text == "Ask" }
            if (!ask.isEnabled) drawLoop(overlay)
            ask.isEnabled && ask.performClick()
        } }
        await("the Drawing chip") { onUi { activity.findViewById<View>(R.id.b35_drawing_chip)?.isShown == true } }
        val drawn = onUi { activity.findViewById<DrawingChip>(R.id.b35_drawing_chip).attachment.elements }
        val drawing = send("Hide the circled lamp")
        check(drawing.getString("kind") == "area" && drawing.has("strokes"))
        val ids = drawing.getJSONArray("element_ids")
        val shared = (0 until ids.length()).map(ids::getString).toSet()
        fun drawnId(name: String) = drawn.first { it.text == name && it.elementId in shared }.elementId
        check(hideResult(drawnId("Reading chair")).startsWith("refused:")) { "Live hid a result containing a password field" }
        check(hideResult(drawnId("Desk lamp")) == "applied") { "Live did not hide the circled result with a public thumbnail" }
        await("the hidden result and its guarded result audit") { onUi {
            activity.title.toString() == "Desk lamp hidden" &&
                relay.watchAudit.any { it.operation == WatchOperation.HIDE && it.phase == WatchAuditPhase.RESULT && it.applied }
        } }
        onUi {
            activity.companion.open()
            check(activity.companion.descendants().single { it.contentDescription == "Add context" }.performClick())
        }
        choose("Whole page")
        await("the staged Whole page") { onUi {
            activity.companion.descendants().any { it.contentDescription == "Remove Whole page" }
        } }
        val page = send("Hide the book stand")
        val map = JSONObject(page.getString("text")).getJSONArray("elements")
        val title = (0 until map.length()).map(map::getJSONObject)
            .single { it.optString("role") == "heading" && it.optString("name") == "Book stand" }
        check(hideResult(title.getString("id")) == "applied")
        await("the result hidden from the shared Whole page") { onUi { activity.title.toString() == "Book stand hidden" } }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}

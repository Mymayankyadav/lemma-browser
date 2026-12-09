// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAuditPhase
import org.lemma.browser.agent.watch.WatchOperation
import org.lemma.browser.agent.watch.WatchSession
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.core.WatchRuntimeFixture
import org.lemma.browser.shell.R
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A real Whole page Send followed by an authenticated Live step using the ID from that upload. */
internal object B35LiveRouteFixture {
    fun run(activity: MainActivity, test: Instrumentation, tls: Bf4PasskeyTlsFixture) {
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
            activity.tray.selectedPersonalTab()?.address == url &&
                activity.tray.descendants().filterIsInstance<TextView>().any { it.text.toString() == "Live results" }
        } }
        val attached = onUi { relay.confirm(mode = ViewSessionMode.LIVE) }
        await("BF4 bound in the selected Companion document") { onUi {
            val view = activity.tray.descendants().filterIsInstance<GeckoView>().single { it.isShown }
            val delegate = view.session?.webExtensionController?.getMessageDelegate(extension, "lemma.watch_view")
            delegate is WatchSession && delegate.hasDocument
        } }
        onUi {
            activity.companion.open()
            check(activity.companion.descendants().single { it.contentDescription == "Add context" }.performClick())
        }
        choose("Whole page")
        await("the staged Whole page") { onUi {
            activity.companion.descendants().any { it.contentDescription == "Remove Whole page" }
        } }
        val previous = onUi { relay.messages.size }
        onUi {
            activity.findViewById<EditText>(R.id.companion_compose).setText("Hide the desk lamp")
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await("the attached Send") { onUi {
            relay.messages.size == previous + 1 &&
                activity.companion.descendants().none { it.contentDescription == "Remove Whole page" }
        } }
        onUi { check(activity.companion.descendants().single { it.contentDescription == "More Companion options" }.performClick()) }
        choose("Hide Companion")
        await("the focused page with the sheet dismissed") { onUi {
            activity.hasWindowFocus() && !activity.findViewById<View>(R.id.companion_compose).isShown
        } }
        fun hideResult(name: String) = onUi {
            val captureId = relay.messages.values.last().getJSONObject("payload").getJSONArray("capture_ids").getString(0)
            val map = JSONObject(relay.uploads.getValue(captureId).getString("text")).getJSONArray("elements")
            val title = (0 until map.length()).map(map::getJSONObject)
                .single { it.optString("role") == "heading" && it.optString("name") == name }
            val tab = checkNotNull(activity.tray.selectedPersonalTab()).id
            relay.viewStep(JSONObject().put("kind", "hide")
                .put("element_ids", JSONArray().put(title.getString("id"))), attached, tab)
        }.get(10, TimeUnit.SECONDS)
        check(hideResult("Reading chair").startsWith("refused:")) { "Live hid a result containing a password field" }
        check(hideResult("Desk lamp") == "applied") { "Live did not hide the result with a public thumbnail" }
        await("the hidden result and its guarded result audit") { onUi {
            activity.tray.descendants().filterIsInstance<TextView>().any { it.text.toString() == "Desk lamp hidden" } &&
                relay.watchAudit.any { it.operation == WatchOperation.HIDE && it.phase == WatchAuditPhase.RESULT && it.applied }
        } }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }
}

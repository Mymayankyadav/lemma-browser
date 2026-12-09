// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuTarget
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

object B34CompanionFixture {
    @JvmStatic fun exerciseModes(activity: MainActivity, test: Instrumentation) {
        val fake = checkNotNull(activity.companionFixture)
        navigate(activity, test, "http://127.0.0.1:8765/b34-companion.html")
        onUi(test) { activity.findViewById<View>(R.id.companion_action).performClick() }
        await(test) { header(activity).contains("not attached") }
        onUi(test) {
            activity.companion.hide()
            val address = activity.findViewById<EditText>(R.id.browser_address)
            check(address.requestFocus())
            address.setText("@ask Which plan is cheaper?")
            openSuggestion(activity, "Which plan is cheaper?")
        }
        await(test) { activity.findViewById<EditText>(R.id.companion_compose).text.toString() == "Which plan is cheaper?" }
        onUi(test) {
            check(fake.uploads.isEmpty() && fake.captureRequests.isEmpty() && fake.messages.isEmpty())
            fake.chatAvailable = false
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await(test) { activity.findViewById<TextView>(R.id.companion_status).text.contains("Install Claude") }
        onUi(test) {
            check(fake.prompt == "Answer my Lemma browser question: QX7-K2P")
            check(fake.captureRequests.size == 1 && fake.uploads.isEmpty())
            fake.say("Annual plan is cheaper [1].", handoff = true, reference = "pm:fixture")
        }
        await(test) { textPresent(activity.companion, "Annual plan is cheaper [1].") }
        clickText(activity, test, "Keep Claude here")
        await(test) { activity.findViewById<TextView>(R.id.companion_status).text.contains("K7Q-2PX") }
        onUi(test) {
            activity.companion.setOwnerVisible(false)
            fake.confirm()
        }
        await(test) { !fake.ownerVisible && fake.stopped.isEmpty() && header(activity).contains("not attached") }
        onUi(test) { activity.companion.setOwnerVisible(true) }
        await(test) { header(activity).contains("listening") && header(activity).contains("12 min") }
        onUi(test) {
            activity.findViewById<EditText>(R.id.companion_compose).setText("Explain the plan")
            check(activity.findViewById<View>(R.id.companion_send).performClick())
        }
        await(test) { fake.messages.values.singleOrNull()?.optJSONObject("payload")?.optString("text") == "Explain the plan" }
        onUi(test) { activity.companion.setBubble(true) }
        await(test, 1_000) { header(activity).contains("stopped listening") && fake.stopped.size == 1 }
        onUi(test) { activity.companion.setBubble(false); fake.confirm(seconds = 1) }
        await(test) { header(activity).contains("listening") }
        await(test, 2_000) { header(activity).contains("stopped listening") }
    }

    @JvmStatic fun openSuggestion(activity: MainActivity, expected: String) {
        val actions = activity.findViewById<ViewGroup>(R.id.ask_actions)
        check((0 until actions.childCount).map(actions::getChildAt).single { it.visibility == View.VISIBLE }.performClick())
        check(activity.findViewById<EditText>(R.id.companion_compose).text.toString() == expected)
        check(activity.companionFixture?.captureRequests?.isEmpty() == true)
    }

    @JvmStatic fun exerciseNeverAsk(activity: MainActivity, test: Instrumentation) {
        navigate(activity, test, "http://localhost:8765/b34-companion.html")
        onUi(test) { activity.companion.open() }
        await(test) { header(activity) == "Ask is off on this site" &&
            !activity.findViewById<View>(R.id.companion_compose).isShown }
        B34GeckoFixture.refuses(activity.companion, test)
        onUi(test) { check(activity.companionFixture?.captureRequests?.isEmpty() == true) }
    }

    @JvmStatic fun exerciseRedaction(activity: MainActivity, test: Instrumentation) {
        navigate(activity, test, "http://127.0.0.1:8765/b34-companion.html")
        onUi(test) { activity.companion.open() }
        await(test) { header(activity).contains("Hand-off") }
        B34GeckoFixture.run(activity.companion, test)
        onUi(test) {
            activity.companion.hide()
            val fake = checkNotNull(activity.companionFixture)
            check(fake.uploads.isEmpty() && fake.captureRequests.isEmpty() && fake.messages.isEmpty())
        }
        navigate(activity, test, "http://127.0.0.1:8765/b34-companion.html#shift-fixture")
        B34GeckoFixture.moved(activity.companion, test)
    }

    @JvmStatic fun exerciseStaging(activity: MainActivity, test: Instrumentation) {
        val address = "http://127.0.0.1:8765/b34-companion.html"
        val other = "http://127.0.0.1:8765/book.html"
        navigate(activity, test, address)
        val main = checkNotNull(activity.companionFixture)
        onUi(test) {
            check(activity.tray.menuRegistry.perform(MenuIds.OpenLinkNewTab,
                MenuContext(MenuTarget.LINK, false, url = address, linkUrl = other)))
            check(activity.tray.selectedPersonalTab()?.address == address)
            activity.findViewById<View>(R.id.companion_action).performClick()
        }

        addContext(activity, test, "Element")
        await(test) { described(activity.companion, "Select an element on the page")?.width?.let { it > 0 } == true }
        onUi(test) {
            val overlay = checkNotNull(described(activity.companion, "Select an element on the page"))
            val dp = activity.resources.displayMetrics.density
            motion(overlay, MotionEvent.ACTION_DOWN, 25 * dp, 18 * dp)
            motion(overlay, MotionEvent.ACTION_UP, 25 * dp, 18 * dp)
        }
        await(test) { described(activity.companion, "Remove Element") != null }

        addContext(activity, test, "Area")
        await(test) { described(activity.companion, "Draw over the area to share")?.width?.let { it > 0 } == true }
        onUi(test) {
            val overlay = checkNotNull(described(activity.companion, "Draw over the area to share"))
            motion(overlay, MotionEvent.ACTION_DOWN, overlay.width * .03f, overlay.height * .01f)
            motion(overlay, MotionEvent.ACTION_MOVE, overlay.width * .9f, overlay.height * .6f)
            motion(overlay, MotionEvent.ACTION_UP, overlay.width * .9f, overlay.height * .6f)
        }
        await(test) { described(activity.companion, "Remove Area") != null }

        onUi(test) { main.confirm() }
        await(test) { header(activity).contains("listening") }
        addContext(activity, test, "Another tab")
        clickWindowText(test, other)
        await(test, 16_000) { described(activity.companion, "Remove Another tab") != null &&
            activity.tray.selectedPersonalTab()?.address == address && header(activity).contains("listening") &&
            main.stopped.isEmpty() && main.ownerVisible }
        onUi(test) {
            check(activity.companion.hide())
            check(main.authorizations == 0 && main.captureRequests.isEmpty() && main.uploads.isEmpty() && main.messages.isEmpty())
        }
    }

    private fun navigate(activity: MainActivity, test: Instrumentation, url: String) {
        onUi(test) {
            activity.findViewById<EditText>(R.id.browser_address).apply {
                requestFocus()
                setText(url)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
        await(test, 15_000) { activity.tray.selectedPersonalTab()?.address == url && textPresent(activity.tray, "B34 Companion fixture") }
    }

    private fun header(activity: MainActivity) = activity.findViewById<TextView>(R.id.companion_state).text.toString()

    private fun textPresent(view: View, text: String): Boolean {
        if (view is TextView && view.text.toString() == text && view.isShown) return true
        return view is ViewGroup && (0 until view.childCount).any { textPresent(view.getChildAt(it), text) }
    }

    private fun clickText(activity: MainActivity, test: Instrumentation, text: String) {
        fun find(view: View): View? {
            if (view is TextView && view.text.toString() == text && view.isShown && view.isClickable) return view
            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
            return null
        }
        onUi(test) { check(checkNotNull(find(activity.companion)).performClick()) }
    }

    private fun addContext(activity: MainActivity, test: Instrumentation, chip: String) {
        onUi(test) { check(checkNotNull(described(activity.companion, "Add context")).performClick()) }
        clickWindowText(test, chip)
    }

    private fun described(view: View, description: String): View? {
        if (view.isShown && view.contentDescription == description) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            described(view.getChildAt(index), description)?.let { return it }
        }
        return null
    }

    private fun clickWindowText(test: Instrumentation, label: String) {
        val end = SystemClock.elapsedRealtime() + 8_000
        do {
            val root = test.uiAutomation.rootInActiveWindow
            val row = root?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.text?.toString() == label }
            if (row?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true ||
                row?.parent?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
            ) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < end)
        error("Could not choose $label")
    }

    private fun motion(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try { check(view.dispatchTouchEvent(event)) }
        finally { event.recycle() }
    }

    private fun await(test: Instrumentation, timeout: Long = 8_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (onUi(test, condition)) return
            SystemClock.sleep(35)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Companion device condition timed out")
    }

    private fun <T> onUi(test: Instrumentation, execute: () -> T): T {
        val result = CompletableFuture<T>()
        test.runOnMainSync { runCatching(execute).fold(result::complete, result::completeExceptionally) }
        return result.get(3, TimeUnit.SECONDS)
    }
}

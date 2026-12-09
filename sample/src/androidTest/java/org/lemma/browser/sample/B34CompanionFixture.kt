// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.R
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

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.TargetApi
import android.content.Context
import android.os.SystemClock
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoView
import java.net.URI

/** Use Gecko's own virtual Autofill entry point with a synthetic two-field dataset.
 * No device password manager, login or actual payment data is used. */
@TargetApi(29)
class B69PhoneFieldsTest : GuardedBrowserFixtureTest() {
    fun testTwoRealVirtualFieldsAreFramedThenClearedAndCardIsUntouched() {
        val test = instrumentation
        val prefs = test.targetContext.getSharedPreferences(BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE)
        val flags = listOf(BrowserChromePreferences.KEY_LINE_LOOK, BrowserChromePreferences.KEY_V12_LOOK)
        val prior = flags.associateWith { prefs.all[it] as? Boolean }
        try {
            prefs.edit().apply { flags.forEach { putBoolean(it, true) } }.apply()
            PersonalTabsFixture.withFreshTabs(test, { activity }) { owner, _, _ ->
                B34CompanionFixture.withHttpsPage(owner, test) { tls, _ ->
                    val url = tls.registerPage(URI(CATALOGUE + "b69-phone-fields.html")).toASCIIString()
                    ui {
                        Bf1AskFixtures.edit(owner, url)
                        owner.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
                    }
                    await { owner.tray.selectedPersonalTab()?.address == url && owner.title.toString() == "Phone fields fixture" }
                    B34GeckoFixture.awaitLabel(owner.companion, test, url)
                    fun fields() = (find { it is GeckoView } as? GeckoView)?.session?.autofillSession
                    await { fields()?.let { dataset(it).size() == 2 } == true }
                    ui {
                        val page = checkNotNull(fields())
                        page.autofill(dataset(page))
                    }
                    await { owner.title.toString() == "Two yellow boxes" && label(R.string.line_filled_two) != null }
                    ui {
                        assertNotNull(label(R.string.line_filled_another))
                        assertNotNull(label(R.string.line_filled_next))
                        // The words sit inside their button. The button owns the tap.
                        val clear = generateSequence(label(R.string.line_filled_clear)) { it.parent as? View }
                            .firstOrNull { it.hasOnClickListeners() }
                        check(checkNotNull(clear).performClick())
                    }
                    await { owner.title.toString() == "Both clear" && label(R.string.line_filled_clear) == null }
                }
            }
        } finally {
            prefs.edit().apply {
                for ((key, value) in prior) if (value == null) remove(key) else putBoolean(key, value)
            }.apply()
        }
    }

    private fun dataset(fields: Autofill.Session) = SparseArray<CharSequence>().also { values ->
        fun collect(node: Autofill.Node) {
            val value = when (node.getAttribute("name")) {
                "email" -> "fixture@example.invalid"
                "phone" -> "5550100"
                else -> null
            }
            if (value != null) fields.dataFor(node)?.let { values.put(it.id, value) }
            node.children.forEach(::collect)
        }
        fields.root?.let(::collect)
    }

    private fun <T> ui(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(checkState: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 25_000
        while (!ui(checkState)) {
            check(SystemClock.elapsedRealtime() < deadline) { "Missing phone fill transition" }
            SystemClock.sleep(50)
        }
    }

    private fun label(id: Int) = find { it is TextView && it.text.toString() == it.context.getString(id) }
    private fun find(match: (View) -> Boolean): View? {
        fun nested(view: View): View? {
            if (!view.isShown) return null
            if (match(view)) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) nested(view.getChildAt(i))?.let { return it }
            return null
        }
        return WindowInspector.getGlobalWindowViews().filter { it.hasWindowFocus() }.firstNotNullOfOrNull(::nested)
    }
}

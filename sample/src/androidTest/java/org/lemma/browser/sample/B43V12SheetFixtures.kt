// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.abs

/**
 * B43 · the kit's v12 sheets on a device, day and night: the address sheet (BB83, #83) and the error page's
 * focus title (#82) and buttons (#84). The token values are the assets-v12 spec table.
 */
object B43V12SheetFixtures {
    private class Tokens(val page: Int, val surface: Int, val sunken: Int, val accent: Int, val accentSoft: Int, val scrim: Int)

    private val day = Tokens(0xFFFAF9F5.toInt(), 0xFFFFFFFF.toInt(), 0xFFF0EEE6.toInt(), 0xFFA8476D.toInt(), 0xFFF3E4E8.toInt(), 0x5C141413)
    private val night = Tokens(0xFF262624.toInt(), 0xFF30302E.toInt(), 0xFF1F1E1D.toInt(), 0xFFD885A2.toInt(), 0xFF443138.toInt(),
        0x85000000.toInt())

    private val chipIds = listOf(R.id.omnibox_scope_all, R.id.omnibox_scope_tabs, R.id.omnibox_scope_bookmarks, R.id.omnibox_scope_history,
        R.id.omnibox_scope_lemma, R.id.omnibox_scope_money, R.id.omnibox_scope_ask)

    @JvmStatic fun addressSheet(activity: MainActivity, instrumentation: Instrumentation) {
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, tokens ->
            instrumentation.onMain { view.openOmnibox() }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val overlay = activity.findViewById<View>(R.id.omnibox_overlay)
                assertTrue("The address sheet did not open", overlay.isShown)
                assertEquals("The v12 scrim", tokens.scrim, (overlay.background as ColorDrawable).color)
                val head = activity.findViewById<ViewGroup>(R.id.omnibox_v12_head)
                assertTrue("The v12 sheet head is missing", head.isShown)
                assertTrue("The head has no title", descendants(head).filterIsInstance<TextView>()
                    .any { it.isShown && it.text.toString() == activity.getString(R.string.omnibox_v12_title) })
                val close = activity.findViewById<View>(R.id.omnibox_close)
                assertTrue("Close is not in the head", ancestors(close).any { it === head })
                target(close, activity.getString(R.string.omnibox_close))
                for (id in chipIds) {
                    val chip = activity.findViewById<TextView>(id)
                    if (!chip.isShown) continue
                    assertNull("A chip keeps the platform button look", chip.stateListAnimator)
                    target(chip, null)
                    assertTrue("A chip's TalkBack name", chip.contentDescription.toString().endsWith(" suggestions"))
                }
                val all = activity.findViewById<TextView>(R.id.omnibox_scope_all)
                assertEquals(activity.getString(R.string.omnibox_v12_all_on), all.text.toString())
                assertEquals("All suggestions", all.contentDescription.toString())
                assertColor("The current chip is accent-soft", tokens.accentSoft, pixel(all, dp(activity, 8), all.height / 2))
                for (id in listOf(R.id.omnibox_paste_and_go, R.id.omnibox_copy_link, R.id.omnibox_share, R.id.omnibox_edit_url,
                    R.id.omnibox_voice, R.id.omnibox_search_image)) {
                    val action = activity.findViewById<TextView>(id)
                    if (!action.isShown) continue
                    assertNull("An action keeps the grey platform button", action.stateListAnimator)
                    target(action, null)
                }
                val field = activity.findViewById<TextView>(R.id.browser_address)
                assertNull("The v12 field has no underline", field.background)
                val pill = field.parent as View
                near("The pill field", 48, pill.height, activity)
                assertTrue("The pill is drawn by the sheet", pill.background is GradientDrawable)
                assertColor("The pill is sunken", tokens.sunken, pixel(pill, pill.width / 2, dp(activity, 6)))
                val sheet = activity.findViewById<View>(R.id.omnibox_sheet)
                assertTrue("The field must sit inside the sheet", ancestors(pill).any { it === sheet })
                for (heading in descendants(activity.findViewById(R.id.omnibox_suggestion_rows)).filterIsInstance<TextView>()
                    .filter { it.isShown && Build.VERSION.SDK_INT >= 28 && it.isAccessibilityHeading }) {
                    assertTrue("A section heading is 12/600 capitals", heading.isAllCaps &&
                        abs(heading.textSize - 12 * activity.resources.displayMetrics.scaledDensity) < 1f)
                }
            }
            // Changing the look while the sheet is open redraws it; with v12 off nothing of the v12 sheet remains.
            instrumentation.onMain { BrowserChromePreferences(activity).v12Look = false }
            await(instrumentation, "The sheet did not redraw when the look changed") {
                activity.findViewById<View>(R.id.omnibox_v12_head)?.isShown == false
            }
            instrumentation.onMain {
                val all = activity.findViewById<TextView>(R.id.omnibox_scope_all)
                assertEquals(activity.getString(R.string.omnibox_all), all.text.toString())
                assertNull(all.contentDescription)
                assertFalse("Clear is a v12 control", activity.findViewById<View>(R.id.omnibox_clear).isShown)
                activity.findViewById<View>(R.id.omnibox_close).performClick()
                assertFalse("Close did not close the sheet", activity.findViewById<View>(R.id.omnibox_overlay).isShown)
            }
        }
    }

    @JvmStatic fun errorPage(activity: MainActivity, instrumentation: Instrumentation) {
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, tokens ->
            instrumentation.onMain {
                view.openOmnibox()
                activity.findViewById<EditText>(R.id.browser_address).apply {
                    setText("https://b43-missing.example.invalid/")
                    onEditorAction(EditorInfo.IME_ACTION_GO)
                }
            }
            await(instrumentation, "The error page did not appear") {
                !activity.findViewById<TextView>(R.id.browser_error_title)?.text.isNullOrBlank()
            }
            val failure = instrumentation.onMain { activity.findViewById<TextView>(R.id.browser_error_title).text.toString() }
            assertTrue("Not a Lemma error page: $failure", failure in listOf(R.string.browser_error_dns, R.string.browser_error_offline,
                R.string.browser_error_network).map(activity::getString))
            // #82: the focus bar names the failure, not the "Loading page" title the tab kept.
            await(instrumentation, "The focus bar title stayed on the loading title") {
                activity.findViewById<TextView>(R.id.browser_v12_title)?.text?.toString() == failure
            }
            instrumentation.onMain {
                assertColor("The error page is the v12 page", tokens.page,
                    pixel(activity.findViewById(R.id.browser_error_page), dp(activity, 4), dp(activity, 4)))
                // #84: Try again is the accent button and Details an outlined one; neither is a grey platform button.
                val action = activity.findViewById<TextView>(R.id.browser_error_action)
                val details = activity.findViewById<TextView>(R.id.browser_error_details)
                for (button in listOf(action, details)) {
                    assertNull("A platform button is still drawn", button.stateListAnimator)
                    near("Button height", 48, button.height, activity)
                }
                assertColor("Try again is the accent button", tokens.accent, pixel(action, dp(activity, 12), action.height / 2))
                assertColor("Details is outlined on the surface", tokens.surface, pixel(details, dp(activity, 12), details.height / 2))
                details.performClick()
                assertTrue(activity.findViewById<View>(R.id.browser_error_reason).isShown)
            }
        }
    }

    private fun withV12(activity: MainActivity, instrumentation: Instrumentation, isNight: Boolean,
        test: (ManualTabView, Tokens) -> Unit) {
        val preferences = BrowserChromePreferences(activity)
        val oldLook = preferences.v12Look
        val oldPosition = preferences.addressBarPosition
        val resources = activity.resources
        val saved = Configuration(resources.configuration)
        var view: ManualTabView? = null
        try {
            instrumentation.onMain {
                val config = Configuration(saved)
                config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (isNight) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                @Suppress("DEPRECATION")
                resources.updateConfiguration(config, resources.displayMetrics)
                shell(activity).close()
                preferences.v12Look = true
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
                view = ManualTabView.personal(activity, "about:blank")
                activity.setContentView(view, ViewGroup.LayoutParams(dp(activity, 390), ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            test(checkNotNull(view), if (isNight) night else day)
        } finally {
            instrumentation.onMain {
                view?.close()
                preferences.v12Look = oldLook
                preferences.addressBarPosition = oldPosition
                @Suppress("DEPRECATION")
                resources.updateConfiguration(saved, resources.displayMetrics)
            }
        }
    }

    private fun pixel(view: View, x: Int, y: Int): Int {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap.getPixel(x.coerceIn(0, view.width - 1), y.coerceIn(0, view.height - 1)).also { bitmap.recycle() }
    }

    private fun assertColor(what: String, expected: Int, actual: Int) {
        val close = listOf(16, 8, 0).all { shift -> abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF)) <= 3 }
        assertTrue("$what: #%06X, expected #%06X".format(actual and 0xFFFFFF, expected and 0xFFFFFF), close)
    }

    private fun shell(activity: Activity): ManualTabView {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun target(view: View, label: String?) {
        val name = view.contentDescription?.toString().orEmpty().ifBlank { (view as? TextView)?.text?.toString().orEmpty() }
        assertTrue("A v12 control has no TalkBack name", name.isNotBlank())
        label?.let { assertEquals(it, name) }
        val minimum = dp(view.context as Activity, 44)
        assertTrue("Touch target smaller than 44dp: $name (${view.width}x${view.height})", view.width >= minimum && view.height >= minimum)
    }

    private fun near(what: String, expectedDp: Int, actualPixels: Int, activity: Activity) {
        assertTrue("$what: $actualPixels px, expected ${expectedDp}dp", abs(actualPixels - dp(activity, expectedDp)) <= dp(activity, 1))
    }

    private fun dp(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun ancestors(view: View): Sequence<View> = generateSequence(view.parent as? View) { it.parent as? View }

    private fun await(instrumentation: Instrumentation, message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (instrumentation.onMain(condition)) return
            SystemClock.sleep(50)
        }
        assertTrue(message, instrumentation.onMain(condition))
    }

    private fun <T> Instrumentation.onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
}

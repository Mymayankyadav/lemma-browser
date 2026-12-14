// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import kotlin.math.abs

/** B42 · the v12 browser chrome on a device: the focus bar, the omnibox, the navigation band and the wide browser row. */
object B42V12ChromeFixtures {
    @JvmStatic fun phoneAndWide(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = BrowserChromePreferences(activity)
        val oldLook = preferences.v12Look
        val oldPosition = preferences.addressBarPosition
        val oldShortcut = preferences.toolbarShortcut
        var view: ManualTabView? = null
        try {
            instrumentation.onMain {
                shell(activity).close()
                preferences.v12Look = true
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
                preferences.toolbarShortcut = ToolbarShortcut.FORWARD
                view = ManualTabView.personal(activity, "about:blank")
                activity.setContentView(view, ViewGroup.LayoutParams(dp(activity, 390), ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val bar = activity.findViewById<View>(R.id.browser_v12_focus_bar)
                assertTrue("The v12 focus bar is missing", bar.isShown)
                near("Focus bar height", 56, bar.height, activity)
                for (id in listOf(R.id.browser_v12_close, R.id.browser_site_chip)) {
                    val control = activity.findViewById<View>(id)
                    assertTrue("A focus bar control is outside the bar", control.parent === bar)
                    target(control)
                }
                assertFalse("The page title is empty", activity.findViewById<TextView>(R.id.browser_v12_title).text.isNullOrBlank())
                val band = activity.findViewById<ViewGroup>(R.id.browser_v12_band)
                assertTrue("The navigation band is missing", band.isShown)
                near("Band height", 64, band.height, activity)
                assertEquals(
                    listOf(R.id.browser_back, R.id.browser_forward, R.id.browser_tabs, R.id.browser_ask, R.id.browser_menu),
                    (0 until band.childCount).map { band.getChildAt(it).id },
                )
                (0 until band.childCount).map(band::getChildAt).forEach(::target)
                assertFalse("Forward is enabled with no forward history", activity.findViewById<View>(R.id.browser_forward).isEnabled)
                val pill = activity.findViewById<View>(R.id.browser_omnibox_pill)
                near("Omnibox height", 48, pill.height, activity)
                assertTrue("The omnibox must sit above the band", screenY(pill) + pill.height <= screenY(band))
                assertTrue("The focus bar must sit above the page", screenY(bar) < screenY(pill))
                assertEquals(activity.getString(R.string.b42_search_or_address),
                    activity.findViewById<TextView>(R.id.browser_omnibox).text.toString())
                assertTrue("The reload slot belongs in the omnibox",
                    activity.findViewById<View>(R.id.browser_reload_stop).parent === pill)

                // The owner's top address bar moves the omnibox under the focus bar; the band stays at the bottom.
                preferences.addressBarPosition = AddressBarPosition.TOP
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val pill = activity.findViewById<View>(R.id.browser_omnibox_pill)
                val band = activity.findViewById<View>(R.id.browser_v12_band)
                assertTrue("The top omnibox must sit under the focus bar",
                    screenY(activity.findViewById(R.id.browser_v12_focus_bar)) < screenY(pill) && screenY(pill) < screenY(band))
                // Widen the same view (it is already the content view): the tab view re-places its toolbar on resize.
                val tab = checkNotNull(view)
                tab.layoutParams = tab.layoutParams.apply { width = dp(activity, 1024) }
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                assertFalse("Tablet and desktop have no navigation band",
                    activity.findViewById<View>(R.id.browser_v12_band)?.isShown == true)
                val bar = activity.findViewById<View>(R.id.browser_v12_focus_bar)
                near("Wide focus bar height", 64, bar.height, activity)
                val row = activity.findViewById<View>(R.id.browser_back).parent as ViewGroup
                near("Browser row height", 52, row.height, activity)
                assertEquals(
                    listOf(R.id.browser_back, R.id.browser_forward, R.id.browser_reload_stop, R.id.browser_omnibox_pill,
                        R.id.browser_tabs, R.id.browser_ask, R.id.browser_menu),
                    (0 until row.childCount).map { row.getChildAt(it).id },
                )
                near("Wide omnibox height", 40, activity.findViewById<View>(R.id.browser_omnibox_pill).height, activity)

                // Off again: the earlier toolbar comes back with its site chip in the omnibox.
                preferences.v12Look = false
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                assertFalse("The v12 focus bar stays after the look is turned off",
                    activity.findViewById<View>(R.id.browser_v12_focus_bar)?.isShown == true)
                assertTrue("The site chip must return to the omnibox",
                    activity.findViewById<View>(R.id.browser_site_chip).parent === activity.findViewById(R.id.browser_omnibox_pill))
            }
        } finally {
            instrumentation.onMain {
                preferences.v12Look = oldLook
                preferences.addressBarPosition = oldPosition
                preferences.toolbarShortcut = oldShortcut
                view?.close()
            }
        }
    }

    private fun shell(activity: Activity): ManualTabView {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun target(view: View) {
        val label = view.contentDescription?.toString().orEmpty()
        assertTrue("A v12 control has no TalkBack label", label.isNotBlank())
        val minimum = dp(view.context as Activity, 44)
        assertTrue("Touch target smaller than 44dp: $label (${view.width}x${view.height})", view.width >= minimum && view.height >= minimum)
    }

    private fun near(what: String, expectedDp: Int, actualPixels: Int, activity: Activity) {
        assertTrue("$what: $actualPixels px, expected ${expectedDp}dp", abs(actualPixels - dp(activity, expectedDp)) <= dp(activity, 1))
    }

    private fun dp(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun screenY(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1]

    private fun <T> Instrumentation.onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
}

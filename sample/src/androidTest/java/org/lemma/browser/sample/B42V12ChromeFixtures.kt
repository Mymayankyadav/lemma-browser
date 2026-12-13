// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ListView
import android.view.MenuItem
import android.view.inspector.WindowInspector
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
        var takeovers = 0
        var stops = 0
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
                val bottomRow = assertOneRow(activity)
                assertEquals(activity.getString(R.string.b42_search_or_address),
                    activity.findViewById<TextView>(R.id.browser_omnibox).text.toString())
                val bottomY = screenY(bottomRow)
                assertTrue("Bottom row should be in the lower half", bottomY > screenY(checkNotNull(view)) + checkNotNull(view).height / 2)
                val tab = checkNotNull(view)
                tab.showActiveAiChrome(SystemClock.elapsedRealtime() + 23 * 60_000L,
                    { takeovers++; tab.clearActiveAiChrome() }, { stops++; tab.clearActiveAiChrome() })
                preferences.addressBarPosition = AddressBarPosition.TOP
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val topRow = assertOneRow(activity)
                assertTrue("Top row should be in the upper half", screenY(topRow) < screenY(checkNotNull(view)) + checkNotNull(view).height / 2)
                assertActive(activity)
                activity.findViewById<View>(R.id.browser_ask).performClick()
            }
            clickSessionAction(instrumentation, activity.getString(R.string.b46_ai_take_over))
            instrumentation.onMain {
                assertEquals(1, takeovers)
                assertEquals(0, stops)
                assertFalse(activity.findViewById<View>(R.id.browser_v12_ai_edge).isShown)
                val tab = checkNotNull(view)
                tab.showActiveAiChrome(SystemClock.elapsedRealtime() + 23 * 60_000L,
                    { takeovers++; tab.clearActiveAiChrome() }, { stops++; tab.clearActiveAiChrome() })
                tab.layoutParams = tab.layoutParams.apply { width = dp(activity, 1024) }
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val topRow = assertOneRow(activity)
                assertTrue("Tablet top row should be in the upper half", screenY(topRow) < screenY(checkNotNull(view)) + checkNotNull(view).height / 2)
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val bottomRow = assertOneRow(activity)
                assertTrue("Tablet bottom row should be in the lower half", screenY(bottomRow) > screenY(checkNotNull(view)) + checkNotNull(view).height / 2)

                assertActive(activity)
                activity.findViewById<View>(R.id.browser_ask).performClick()
            }
            clickSessionAction(instrumentation, activity.getString(R.string.b46_ai_stop))
            instrumentation.onMain {
                assertEquals(1, takeovers)
                assertEquals(1, stops)
                assertFalse(activity.findViewById<View>(R.id.browser_v12_ai_edge).isShown)
                val tab = checkNotNull(view)
                tab.showActiveAiChrome(SystemClock.elapsedRealtime() + 23 * 60_000L,
                    { takeovers++; tab.clearActiveAiChrome() }, { stops++; tab.clearActiveAiChrome() })
                // Off again: the earlier toolbar comes back with its site chip in the omnibox.
                preferences.v12Look = false
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                assertFalse("Active v12 edge stays after the look is turned off",
                    activity.findViewById<View>(R.id.browser_v12_ai_edge).isShown)
                assertEquals(1, takeovers)
                assertEquals(1, stops)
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

    private fun assertActive(activity: Activity) {
        val ask = activity.findViewById<View>(R.id.browser_ask)
        assertEquals(activity.resources.getQuantityString(R.plurals.b46_ai_session_minutes, 23, 23),
            ask.contentDescription.toString())
        target(ask)
        assertTrue(activity.findViewById<View>(R.id.browser_v12_ai_edge).isShown)
    }

    private fun clickSessionAction(instrumentation: Instrumentation, label: String) {
        instrumentation.waitForIdleSync()
        instrumentation.onMain {
            val list = WindowInspector.getGlobalWindowViews().asReversed().asSequence()
                .flatMap(::descendants).filterIsInstance<ListView>()
                .first { items -> (0 until items.count).any {
                    (items.getItemAtPosition(it) as? MenuItem)?.title?.toString() == label
                } }
            val position = (0 until list.count).first {
                (list.getItemAtPosition(it) as? MenuItem)?.title?.toString() == label
            }
            val child = checkNotNull(list.getChildAt(position - list.firstVisiblePosition))
            assertTrue("Session action is under 48dp", child.height >= (48 * child.resources.displayMetrics.density).toInt())
            assertTrue(list.performItemClick(child, position, list.adapter.getItemId(position)))
        }
        instrumentation.waitForIdleSync()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun assertOneRow(activity: Activity): ViewGroup {
        for (id in listOf(R.id.browser_v12_focus_bar, R.id.browser_v12_band, R.id.browser_back, R.id.browser_forward, R.id.browser_reload_stop)) {
            assertFalse("A removed chrome control is still shown: $id", activity.findViewById<View>(id)?.isShown == true)
        }
        val row = activity.findViewById<View>(R.id.browser_v12_close).parent as ViewGroup
        assertTrue(row.isShown)
        near("Browser row height", 52, row.height, activity)
        assertEquals(listOf(R.id.browser_v12_close, R.id.browser_omnibox_pill, R.id.browser_ask, R.id.browser_tabs, R.id.browser_menu),
            (0 until row.childCount).map { row.getChildAt(it).id })
        val pill = activity.findViewById<View>(R.id.browser_omnibox_pill)
        near("Omnibox height", 48, pill.height, activity)
        for (id in listOf(R.id.browser_site_chip, R.id.browser_omnibox)) {
            val control = activity.findViewById<View>(id)
            assertTrue(control.parent === pill)
            target(control)
        }
        listOf(R.id.browser_v12_close, R.id.browser_ask, R.id.browser_tabs, R.id.browser_menu).forEach { target(activity.findViewById(it)) }
        return row
    }

    private fun shell(activity: Activity): ManualTabView {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun target(view: View) {
        val label = view.contentDescription?.toString().orEmpty()
        assertTrue("A v12 control has no TalkBack label", label.isNotBlank())
        val minimum = dp(view.context as Activity, 48)
        assertTrue("Touch target smaller than 48dp: $label (${view.width}x${view.height})", view.width >= minimum && view.height >= minimum)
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

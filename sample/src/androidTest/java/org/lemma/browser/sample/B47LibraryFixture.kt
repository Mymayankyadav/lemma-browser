// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.res.Configuration
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.ImageView
import android.widget.TextView
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.library.B33LibraryUi
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.util.UUID

/** B47H: empty History in both palettes, with the existing error-page day/night fixture retained. */
class B47LibraryFixture : GuardedBrowserFixtureTest() {
    fun testEmptyHistoryDayNightAndLegacy() {
        val activity = getActivity()
        val instrumentation = getInstrumentation()
        val preferences = BrowserChromePreferences(activity)
        val oldLook = preferences.v12Look
        val saved = Configuration(activity.resources.configuration)
        val name = "b47h-empty-${UUID.randomUUID()}.db"
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java, name).build()
        val store = HistoryStore.fromDatabase(database)
        var surface: AutoCloseable? = null
        try {
            for ((look, night) in listOf(true to false, true to true, false to false)) {
                instrumentation.runOnMainSync {
                    surface?.close()
                    val config = Configuration(saved)
                    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                        (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    @Suppress("DEPRECATION")
                    activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
                    preferences.v12Look = look
                    surface = B33LibraryUi.showHistory(activity, store) {}
                }
                val expected = activity.getString(if (look) R.string.b47h_history_empty_title else R.string.library_history_empty)
                val deadline = SystemClock.elapsedRealtime() + 15_000
                var found = false
                while (!found && SystemClock.elapsedRealtime() < deadline) {
                    instrumentation.runOnMainSync {
                        val root = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {
                            it.findViewById<View>(R.id.library_root)?.takeIf(View::isShown)
                        }
                        fun contains(view: View): Boolean = when {
                            view is TextView && view.text.toString() == expected && view.isShown -> true
                            view is android.view.ViewGroup -> (0 until view.childCount).any { contains(view.getChildAt(it)) }
                            else -> false
                        }
                        found = root != null && contains(root)
                        if (found && root != null) {
                            val art = root.findViewById<ImageView>(R.id.b47h_empty_artwork)
                            if (look) {
                                assertNotNull(art)
                                assertNotNull(art.drawable)
                                assertTrue(art.isShown)
                                assertNotNull(root.findViewById<View>(R.id.b47h_empty_card))
                                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, art.importantForAccessibility)
                            } else assertNull(art)
                        }
                    }
                    if (!found) SystemClock.sleep(50)
                }
                assertTrue("Missing empty History state for look=$look, night=$night", found)
            }
        } finally {
            instrumentation.runOnMainSync {
                surface?.close()
                preferences.v12Look = oldLook
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(saved, activity.resources.displayMetrics)
            }
            database.close()
            activity.deleteDatabase(name)
        }
    }

    fun testErrorPageDayNight() {
        val instrumentation = getInstrumentation()
        PersonalTabsFixture.withFreshTabs(instrumentation, { getActivity() }) { activity, _, _ ->
            B43V12SheetFixtures.errorPage(activity, instrumentation)
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataType
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33ClosedTabFixture {
    @JvmStatic fun restoreFromV12Search(activity: MainActivity, instrumentation: Instrumentation) {
        val browser = activity.tray
        lateinit var original: String
        instrumentation.runOnMainSync {
            browser.openTabSwitcher()
            val card = browser.findViewById<View>(R.id.tab_switcher_tab)
            original = card.tag as String
            assertTrue(browser.findViewById<View>(R.id.tab_switcher_add).performClick())
            assertTrue(browser.onBackPressed())
            browser.openTabSwitcher()
            val closed = browser.findViewById<ViewGroup>(R.id.tab_switcher).findViewWithTag<View>(original)
            assertTrue(closed.findViewById<View>(R.id.tab_switcher_close_tab).performClick())
            assertTrue(browser.findViewById<View>(R.id.tab_switcher_search).performClick())
            val field = browser.findViewById<EditText>(R.id.tab_switcher_search_input)
            field.setText("Lemma browser fixture")
            val tray = browser.findViewById<View>(R.id.tab_switcher)
            PersonalTabsFixture.assertVisibleText(tray, activity.getString(R.string.switcher_recent))
            val recent = browser.findViewById<ViewGroup>(R.id.b47f_recently_closed)
            assertTrue(recent.isShown)
            assertTrue(recent.findViewById<View>(R.id.b47f_restore_tab).performClick())
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val tray = browser.findViewById<ViewGroup>(R.id.tab_switcher)
            assertTrue("Restored entry must leave Recently closed",
                browser.findViewById<View>(R.id.b47f_recently_closed) == null)
            val restored = tray.findViewWithTag<View>(original)
            assertTrue("The original tab ID must be restored", restored.isShown)
            assertTrue(restored.findViewById<View>(R.id.tab_switcher_tab).performClick())
        }
        PersonalTabsFixture.awaitCatalogueTitle(instrumentation, activity)
    }

    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation, snapshot: File) {
        val first = snapshot.readLines()[1].substringBefore('\t')
        lateinit var browser: ManualTabView
        instrumentation.runOnMainSync {
            browser = activity.tray
            browser.openTabSwitcher()
            assertTrue(browser.findViewById<View>(R.id.tab_switcher_add).performClick())
            assertTrue(browser.onBackPressed())
        }
        B33DownloadFixture.control(activity, instrumentation, activity.getString(R.string.new_tab_search_hint))
        val second = snapshot.readLines()[2].substringBefore('\t')
        instrumentation.runOnMainSync { browser.openTabSwitcher() }
        val times = activity.getSharedPreferences("lemma-personal-tab-times", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        assertTrue(times.edit().putLong(first, now - 7_200_000).putLong(second, now - 7_200_000).commit())
        instrumentation.runOnMainSync {
            val card = browser.findViewById<ViewGroup>(R.id.tab_switcher).findViewWithTag<View>(second)
            assertTrue(card.findViewById<View>(R.id.tab_switcher_close_tab).performClick())
            assertTrue(browser.onBackPressed())
        }
        assertTrue("Closing the active neighbor records the foreground tab's use", times.getLong(first, 0) >= now)
        val removed = LinkedBlockingQueue<Int>()
        instrumentation.runOnMainSync {
            browser.clearData(ClearDataRange.LAST_HOUR, setOf(ClearDataType.TABS)) {
                removed.add(it.getOrThrow().removedRows.getValue(ClearDataType.TABS))
            }
        }
        assertEquals(1, removed.poll(10, TimeUnit.SECONDS))
        assertFalse(snapshot.readLines().drop(1).any { it.substringBefore('\t') == first })

        val cacheCleared = LinkedBlockingQueue<Boolean>()
        instrumentation.runOnMainSync {
            browser.clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.CACHE)) {
                cacheCleared.add(ClearDataType.CACHE in it.getOrThrow().cleared)
            }
        }
        assertEquals("The native New Tab replacement supports Gecko storage deletion", true,
            cacheCleared.poll(20, TimeUnit.SECONDS))
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataType
import org.lemma.browser.shell.tabs.TabDatabase
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33ClosedTabFixture {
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

        val database = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, TabDatabase.FILE_NAME).absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2).build()
        try {
            assertEquals("The earlier closed tab is present before the All-time purge", 1,
                database.snapshot().recent().size)
            instrumentation.runOnMainSync {
                browser.clearData(ClearDataRange.ALL_TIME, setOf(ClearDataType.TABS)) {
                    removed.add(it.getOrThrow().removedRows.getValue(ClearDataType.TABS))
                }
            }
            assertEquals(1, removed.poll(10, TimeUnit.SECONDS))
            assertTrue("All-time Tabs must purge persisted Recently closed entries",
                database.snapshot().recent().isEmpty())
            instrumentation.runOnMainSync {
                assertFalse("Deletion must retire the old Undo action",
                    browser.findViewById<View>(R.id.tab_switcher_undo).isShown)
                browser.openTabSwitcher()
                assertTrue(browser.findViewById<View>(R.id.tab_switcher_overflow).performClick())
            }
            B33DownloadFixture.control(activity, instrumentation, activity.getString(R.string.switcher_recent), click = true)
            B33DownloadFixture.control(activity, instrumentation, activity.getString(R.string.switcher_no_closed_tabs))
        } finally {
            database.close()
        }
    }
}

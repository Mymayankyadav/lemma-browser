// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.Context
import android.view.ViewGroup
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.library.ClearDataRange
import org.lemma.browser.shell.library.ClearDataType
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

object B33ClosedTabFixture {
    @JvmStatic fun run(activity: MainActivity, instrumentation: Instrumentation, snapshot: File) {
        val first = snapshot.readLines()[1].substringBefore('\t')
        B33DownloadFixture.control(activity, instrumentation, "New tab", click = true)
        B33DownloadFixture.control(activity, instrumentation, "Read the sample book record")
        val second = snapshot.readLines()[2].substringBefore('\t')
        val times = activity.getSharedPreferences("lemma-personal-tab-times", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        assertTrue(times.edit().putLong(first, now - 7_200_000).putLong(second, now - 7_200_000).commit())
        B33DownloadFixture.control(activity, instrumentation, "Close Personal tab 2", click = true)
        assertTrue("Closing the active neighbor records the foreground tab's use", times.getLong(first, 0) >= now)
        val removed = LinkedBlockingQueue<Int>()
        instrumentation.runOnMainSync {
            val browser = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView
            browser.clearData(ClearDataRange.LAST_HOUR, setOf(ClearDataType.TABS)) {
                removed.add(it.getOrThrow().removedRows.getValue(ClearDataType.TABS))
            }
        }
        assertEquals(1, removed.poll(10, TimeUnit.SECONDS))
        assertFalse(snapshot.readLines().drop(1).any { it.substringBefore('\t') == first })
    }
}

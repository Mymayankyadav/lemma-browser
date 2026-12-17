// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.ImageButton
import android.widget.TextView
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniHostRow
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.mozilla.geckoview.GeckoSession

/** Open the actual sheet and popup through the same mounted mini window. */
class BB109MiniMenuTest : GuardedBrowserFixtureTest() {
    fun testHostRowsSurviveLiveLookChanges() {
        setActivityIntent(FixtureTest.geckoFixtureWindowIntent(instrumentation.targetContext))
        val activity = getActivity()
        val test = instrumentation
        val prefs = BrowserChromePreferences(activity)
        val originalLook = prefs.v12Look
        val labels = listOf("Send to Tutor", "Send to notes", "Open beside", "Watch")
        val events = mutableListOf<String>()
        val page = test.onUi { ProfileManager(activity).openPersonal(activity, "about:blank") {} }
        var mounted: MiniBrowserView? = null
        try {
            val mini = test.onUi {
                prefs.v12Look = false
                val original = geckoPersonalTab("bb109", page)
                val host = object : MiniBrowserHost {
                    override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = error("Unexpected transfer")
                    override fun openPrivateLink(address: String) = error("Unexpected Private link")
                    override fun miniMenuRows(tab: MiniPersonalTab<GeckoSession>): List<MiniHostRow> {
                        check(tab === original)
                        events += "rows"
                        return labels.map { label -> MiniHostRow(label, enabled = label != "Watch") { events += label } }
                    }
                    override fun onMiniMenuShown(shown: Boolean) { events += if (shown) "open" else "close" }
                }
                MiniBrowserView(activity, host).apply {
                    mounted = this
                    activity.addContentView(this, ViewGroup.LayoutParams(-1, -1))
                    check(openTab(original, MiniState.FLOAT) == MiniTabOpenResult.Opened(original, null))
                }
            }
            for (v12 in listOf(true, false)) {
                await("the same mini window to have focus") { mini.controller.snapshot.pageVisible }
                test.onUi {
                    prefs.v12Look = v12
                    events.clear()
                }
                test.waitForIdleSync()
                test.onUi {
                    val button = descendants(mini).filterIsInstance<ImageButton>().single {
                        it.contentDescription == activity.getString(R.string.page_menu) && it.isShown
                    }
                    check(button.isEnabled && button.getGlobalVisibleRect(Rect()) && button.performClick())
                }
                await("the mini menu to lay out") { (menuList(activity)?.width ?: 0) > 0 }
                val tutor = test.onUi {
                    val list = checkNotNull(menuList(activity))
                    val rows = (0 until list.childCount).map { list.getChildAt(it) }.filterIsInstance<TextView>()
                    val hostRows = rows.takeLast(labels.size)
                    val actual = hostRows.map { it.text.toString() }
                    check(actual == labels) { "Host rows after switching to v12=$v12 were $actual" }
                    check(hostRows.all { it.isShown && it.height > 0 })
                    check(hostRows.map { it.isEnabled } == listOf(true, true, true, false))
                    check(list.getChildAt(list.indexOfChild(hostRows.first()) - 1).javaClass == View::class.java)
                    check(rows.any { it.text.toString() == activity.getString(R.string.mini_separate_window) } == v12)
                    check(events == listOf("rows", "open")) { events }
                    hostRows.first().apply { requestRectangleOnScreen(Rect(0, 0, width, height), true) }
                }
                await("Send to Tutor to scroll into view") { tutor.getGlobalVisibleRect(Rect()) }
                test.onUi {
                    check(tutor.performClick())
                    check(events == listOf("rows", "open", "close", "Send to Tutor")) { events }
                }
                await("the mini menu to close") { menuList(activity) == null }
                test.onUi { check(events == listOf("rows", "open", "close", "Send to Tutor")) { events } }
            }
        } finally {
            test.onUi {
                try {
                    mounted?.let { mini ->
                        mini.close()
                        (mini.parent as? ViewGroup)?.removeView(mini)
                    }
                } finally {
                    prefs.v12Look = originalLook
                    page.close()
                }
            }
        }
    }

    private fun menuList(activity: MainActivity): ViewGroup? = WindowInspector.getGlobalWindowViews()
        .filter { it !== activity.window.decorView }.asReversed().firstNotNullOfOrNull { root ->
            descendants(root).filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.text.toString() == activity.getString(R.string.mini_full_browser)
            }?.parent as? ViewGroup
        }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (!instrumentation.onUi(ready)) {
            check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(50)
        }
    }
}

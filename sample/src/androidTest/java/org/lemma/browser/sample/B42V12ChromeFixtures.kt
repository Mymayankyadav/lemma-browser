// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.atomic.AtomicReference
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.mozilla.geckoview.GeckoView
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.math.abs

/** B42/B47 · one row on either edge, including its page and address-panel interactions. */
object B42V12ChromeFixtures {
    @Suppress("DEPRECATION")
    @JvmStatic fun phoneAndWide(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = BrowserChromePreferences(activity)
        val originalConfig = Configuration(activity.resources.configuration)
        val oldLook = preferences.v12Look
        val oldPosition = preferences.addressBarPosition
        val oldShortcut = preferences.toolbarShortcut
        var view: ManualTabView? = null
        try {
            instrumentation.onMain {
                shell(activity).close()
                val night = Configuration(originalConfig).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                }
                activity.resources.updateConfiguration(night, activity.resources.displayMetrics)
                preferences.v12Look = true
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
                preferences.toolbarShortcut = ToolbarShortcut.FORWARD
                view = ManualTabView.personal(activity, "about:blank")
                activity.setContentView(view, ViewGroup.LayoutParams(dp(activity, 390), ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val bottomRow = assertOneRow(activity)
                assertEquals("Night chrome must be dark on its first layout", 0xFF262624.toInt(),
                    (bottomRow.background as ColorDrawable).color)
                assertEquals(activity.getString(R.string.b42_search_or_address),
                    activity.findViewById<TextView>(R.id.browser_omnibox).text.toString())
                val bottomY = screenY(bottomRow)
                assertTrue("Bottom row should be in the lower half", bottomY > screenY(checkNotNull(view)) + checkNotNull(view).height / 2)
                preferences.addressBarPosition = AddressBarPosition.TOP
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val topRow = assertOneRow(activity)
                assertTrue("Top row should be in the upper half", screenY(topRow) < screenY(checkNotNull(view)) + checkNotNull(view).height / 2)
                val tab = checkNotNull(view)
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
            instrumentation.onMain {
                preferences.v12Look = true
                checkNotNull(view).layoutParams = checkNotNull(view).layoutParams.apply { width = dp(activity, 412) }
            }
            instrumentation.waitForIdleSync()
            exercisePage(activity, instrumentation, preferences)
        } finally {
            instrumentation.onMain {
                preferences.v12Look = oldLook
                preferences.addressBarPosition = oldPosition
                preferences.toolbarShortcut = oldShortcut
                view?.close()
                activity.resources.updateConfiguration(originalConfig, activity.resources.displayMetrics)
            }
        }
    }

    private fun exercisePage(activity: MainActivity, instrumentation: Instrumentation, preferences: BrowserChromePreferences) {
        ArticleFixture().use { server ->
            instrumentation.onMain {
                assertTrue(activity.findViewById<View>(R.id.browser_tabs).performClick())
                assertTrue(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
                if (activity.findViewById<View>(R.id.omnibox_overlay).isShown) assertTrue(shell(activity).handleBack())
            }
            await(instrumentation, "New tab is visible") {
                activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
            }
            instrumentation.onMain { assertTrue(activity.findViewById<View>(R.id.browser_ask).performClick()) }
            await(instrumentation, "Ask on a new tab opens Companion, not the address panel") {
                activity.findViewById<View>(R.id.companion_panel)?.isShown == true &&
                    activity.findViewById<View>(R.id.omnibox_overlay)?.isShown != true
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Back closes Companion") {
                activity.findViewById<View>(R.id.companion_panel)?.isShown != true
            }
            navigate(activity, instrumentation, server.address)
            await(instrumentation, "Article loads") { activity.title.toString() == "B47 article" && gecko(activity) != null }
            await(instrumentation, "The readable article offers Reader in the pill") {
                activity.findViewById<View>(R.id.page_reader_button)?.isShown == true
            }

            for (position in listOf(AddressBarPosition.TOP, AddressBarPosition.BOTTOM)) {
                instrumentation.onMain { preferences.addressBarPosition = position }
                instrumentation.waitForIdleSync()
                val (row, page, shownHeight) = instrumentation.onMain {
                    val row = assertOneRow(activity)
                    val page = checkNotNull(gecko(activity))
                    assertTrue("Page takes at least 84% of the phone window at $position",
                        page.height * 100 >= shell(activity).height * 84)
                    val reader = activity.findViewById<View>(R.id.page_reader_button)
                    assertTrue("Reader control remains in the address pill",
                        reader.parent === activity.findViewById(R.id.browser_omnibox_pill))
                    target(reader)
                    Triple(row, page, page.height)
                }
                gesture(instrumentation, page, .8f, .25f)
                await(instrumentation, "Scroll down hides the row and grows the page at $position") {
                    !row.isShown && page.height >= shownHeight + dp(activity, 52)
                }
                gesture(instrumentation, page, .25f, .8f)
                await(instrumentation, "Scroll up restores the row and page at $position") {
                    row.isShown && page.height == shownHeight
                }
                val rowY = instrumentation.onMain { screenY(row) }
                instrumentation.onMain { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                await(instrumentation, "Another app takes focus") { !activity.hasWindowFocus() }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(instrumentation, "Returning from another app restores the same row and page") {
                    activity.hasWindowFocus() && row.isShown && screenY(row) == rowY && page.height == shownHeight
                }
                assertTrue(instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS))
                await(instrumentation, "Recents takes window focus") { !activity.hasWindowFocus() }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await(instrumentation, "Returning from Recents restores the same row and page") {
                    activity.hasWindowFocus() && row.isShown && screenY(row) == rowY && page.height == shownHeight
                }
            }
            instrumentation.onMain {
                assertTrue(activity.findViewById<View>(R.id.browser_site_chip).performClick())
                assertFalse("The status glyph is not the address editor",
                    activity.findViewById<View>(R.id.omnibox_overlay).isShown)
            }
            await(instrumentation, "Site information opens in its own window") { !activity.hasWindowFocus() }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Site information closes") { activity.hasWindowFocus() }

            instrumentation.onMain {
                shell(activity).layoutParams = shell(activity).layoutParams.apply { width = dp(activity, 360) }
                assertTrue(activity.findViewById<View>(R.id.browser_omnibox).performClick())
            }
            await(instrumentation, "Address editor raises the keyboard") {
                val field = activity.findViewById<EditText>(R.id.browser_address)
                field.isShown && field.hasFocus() && (Build.VERSION.SDK_INT < 30 ||
                    field.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)
            }
            instrumentation.onMain {
                val field = activity.findViewById<EditText>(R.id.browser_address)
                assertEquals(server.address, field.text.toString())
                val rect = Rect()
                assertTrue(field.getGlobalVisibleRect(rect))
                assertEquals("Address field is not clipped with the keyboard", field.height, rect.height())
                val reload = activity.findViewById<View>(R.id.omnibox_reload)
                assertTrue(reload.isShown)
                assertEquals("Reload is first", 0, (reload.parent as ViewGroup).indexOfChild(reload))
                for (id in listOf(R.id.omnibox_copy_link, R.id.omnibox_share, R.id.omnibox_edit_url)) {
                    assertTrue(activity.findViewById<View>(id).isShown)
                }
                assertFalse(activity.findViewById<View>(R.id.omnibox_scope_ask).isShown)
                assertTrue(shell(activity).handleBack())
            }
            await(instrumentation, "Address panel closes first") {
                !activity.findViewById<View>(R.id.omnibox_overlay).isShown
            }
            exercisePrivateRow(activity, instrumentation, server.address)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Back returns to native new tab history rather than leaving") {
                activity.findViewById<View>(R.id.new_tab_search)?.isShown == true && !activity.isFinishing
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Back with no history calls the same Activity exit as Close") {
                activity.isFinishing
            }
        }
    }

    // Private uses a dedicated process. Inspect the actual window rather than constructing
    // a Private shell inside the Personal process.
    @Suppress("DEPRECATION")
    private fun exercisePrivateRow(activity: MainActivity, instrumentation: Instrumentation, address: String) {
        fun controls(id: Int): List<AccessibilityNodeInfo> {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
            return try {
                root.findAccessibilityNodeInfosByViewId(activity.resources.getResourceName(id))
                    .filter { node ->
                        if (node.isVisibleToUser) true else {
                            node.recycle()
                            false
                        }
                    }
            } finally { root.recycle() }
        }
        fun visible(id: Int): Boolean {
            val nodes = controls(id)
            return nodes.isNotEmpty().also { nodes.forEach(AccessibilityNodeInfo::recycle) }
        }
        fun click(id: Int, label: String? = null) {
            val nodes = controls(id)
            try {
                val node = nodes.firstOrNull { label == null || it.contentDescription?.toString() == label }
                assertTrue("Private control $id is available", node != null)
                assertTrue(checkNotNull(node).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            } finally { nodes.forEach(AccessibilityNodeInfo::recycle) }
        }
        fun awaitWindow(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (SystemClock.elapsedRealtime() < deadline) {
                if (condition()) return
                SystemClock.sleep(50)
            }
            assertTrue(message, condition())
        }

        instrumentation.onMain { PrivateTabsActivity.open(activity, address) }
        try {
            awaitWindow("Private v12 browser row is visible") {
                !instrumentation.onMain { activity.hasWindowFocus() } &&
                    visible(R.id.browser_v12_close) && visible(R.id.browser_omnibox) &&
                    visible(R.id.browser_tabs) && visible(R.id.browser_menu)
            }
            assertFalse("Private never exposes the Ask slot", visible(R.id.browser_ask))
            assertFalse("Private has no second toolbar", visible(R.id.browser_v12_band))
            // Remove this fixture's tab rather than leaving it in the retained Private task.
            click(R.id.browser_tabs)
            val label = activity.getString(R.string.close_tab, "B47 article")
            awaitWindow("Private switcher shows the fixture tab") {
                val nodes = controls(R.id.tab_switcher_close_tab)
                try { nodes.any { it.contentDescription?.toString() == label } }
                finally { nodes.forEach(AccessibilityNodeInfo::recycle) }
            }
            click(R.id.tab_switcher_close_tab, label)
            if (!instrumentation.onMain { activity.hasWindowFocus() }) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            await(instrumentation, "Private Back returns to Personal") { activity.hasWindowFocus() }
        } finally {
            if (!instrumentation.onMain { activity.hasWindowFocus() }) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
        }
    }

    private fun navigate(activity: Activity, instrumentation: Instrumentation, address: String) {
        instrumentation.onMain {
            shell(activity).openOmnibox()
            activity.findViewById<EditText>(R.id.browser_address).apply {
                setText(address)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
        instrumentation.waitForIdleSync()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun gecko(activity: Activity): GeckoView? =
        descendants(shell(activity)).filterIsInstance<GeckoView>().firstOrNull { it.isShown }

    private fun await(instrumentation: Instrumentation, message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (instrumentation.onMain(condition)) return
            SystemClock.sleep(50)
        }
        assertTrue(message, instrumentation.onMain(condition))
    }

    private fun gesture(instrumentation: Instrumentation, view: View, y0: Float, y1: Float) {
        val bounds = instrumentation.onMain {
            val location = IntArray(2).also(view::getLocationOnScreen)
            floatArrayOf(location[0] + view.width / 2f, location[1].toFloat(), view.height.toFloat())
        }
        val down = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val fraction = step / 12f
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds[0], bounds[1] + bounds[2] * (y0 + (y1 - y0) * fraction), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
            SystemClock.sleep(20)
        }
        instrumentation.waitForIdleSync()
    }

    private class ArticleFixture : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${listener.localPort}/article"
        private val worker = thread(name = "B47 article fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        val body = ("<!doctype html><meta name='viewport' content='width=device-width'>" +
                            "<title>B47 article</title><style>body{height:12000px;margin:24px}</style>" +
                            "<article><h1>Garden notebook</h1>" +
                            "<p>The gardener writes about soil, sunlight and watering in a notebook every day.</p>".repeat(80) +
                            "</article>").toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Gecko can close a speculative connection before sending its request.
                }
            }
        }
        override fun close() {
            listener.close()
            worker.join(3_000)
            check(!worker.isAlive)
        }
    }

    private fun assertOneRow(activity: Activity): ViewGroup {
        for (id in listOf(R.id.browser_v12_focus_bar, R.id.browser_v12_band, R.id.browser_back, R.id.browser_forward, R.id.browser_reload_stop)) {
            assertFalse("A removed chrome control is still shown: $id", activity.findViewById<View>(id)?.isShown == true)
        }
        val row = activity.findViewById<View>(R.id.browser_v12_close).parent as ViewGroup
        assertTrue(row.isShown)
        near("Browser row height", 52, row.height, activity)
        val flag = BrowserChromePreferences(activity).privateByDefault
        val expected = listOf(R.id.browser_v12_close, R.id.browser_omnibox_pill) +
            (if (flag) listOf(R.id.b49_profile_switch) else emptyList()) +
            listOf(R.id.browser_ask, R.id.browser_tabs, R.id.browser_menu)
        assertEquals(expected, (0 until row.childCount).map { row.getChildAt(it).id })
        if (!flag) assertTrue("B49 profile switch defaults off", activity.findViewById<View>(R.id.b49_profile_switch) == null)
        val pill = activity.findViewById<View>(R.id.browser_omnibox_pill)
        near("Omnibox height", 48, pill.height, activity)
        for (id in listOf(R.id.browser_site_chip, R.id.browser_omnibox)) {
            val control = activity.findViewById<View>(id)
            assertTrue(control.parent === pill)
            target(control)
        }
        (listOf(R.id.browser_v12_close) + (if (flag) listOf(R.id.b49_profile_switch) else emptyList()) +
            listOf(R.id.browser_ask, R.id.browser_tabs, R.id.browser_menu)).forEach { target(activity.findViewById(it)) }
        if (flag) assertEquals("Personal, switch to Private",
            activity.findViewById<View>(R.id.b49_profile_switch).contentDescription.toString())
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

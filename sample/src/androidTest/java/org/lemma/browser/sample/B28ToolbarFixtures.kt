// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.annotation.TargetApi
import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.chrome.BrowserNavigationRules
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.newtab.NewTabHooks
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.newtab.NewTabReadingList
import org.lemma.browser.shell.newtab.NewTabRow
import org.lemma.browser.shell.newtab.NewTabRowProvider
import org.lemma.browser.shell.newtab.NewTabShortcutMode
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.lemma.browser.shell.omnibox.Suggestion
import org.lemma.browser.shell.omnibox.SuggestionAction
import org.lemma.browser.shell.omnibox.SuggestionProvider
import org.lemma.browser.shell.omnibox.SuggestionScope
import org.lemma.browser.shell.tabs.TabDatabase
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Exercises the shipped shell, real native widgets and Gecko on synthetic fixture pages. */
object B28ToolbarFixtures {
    @JvmStatic fun overlay(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = BrowserChromePreferences(activity)
        val previous = preferences.addressBarPosition
        try {
            for (position in listOf(AddressBarPosition.BOTTOM, AddressBarPosition.TOP)) {
                instrumentation.onMain {
                    preferences.addressBarPosition = position
                    shell(activity).openOmnibox()
                    val input = activity.findViewById<EditText>(R.id.browser_address)
                    assertTrue(input.isShown)
                    assertEquals(CATALOGUE, input.text.toString())
                    assertEquals(0, input.selectionStart)
                    assertEquals(input.length(), input.selectionEnd)
                }
                await(instrumentation, "The omnibox did not raise the keyboard") {
                    val input = activity.findViewById<EditText>(R.id.browser_address)
                    input.hasFocus() && (Build.VERSION.SDK_INT < 30 ||
                        input.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true)
                }
                instrumentation.onMain {
                    val input = activity.findViewById<EditText>(R.id.browser_address)
                    val rows = activity.findViewById<View>(R.id.omnibox_suggestions)
                    assertTrue("The overlay must dim the live page", activity.findViewById<View>(R.id.omnibox_overlay).isShown)
                    val fieldY = screenY(input)
                    if (position == AddressBarPosition.BOTTOM) assertTrue(screenY(rows) < fieldY)
                    else assertTrue(fieldY < screenY(rows))
                    for (id in listOf(R.id.omnibox_scope_all, R.id.omnibox_scope_tabs,
                        R.id.omnibox_scope_bookmarks, R.id.omnibox_scope_history,
                        R.id.omnibox_copy_link, R.id.omnibox_share, R.id.omnibox_edit_url)) {
                        labelledTarget(activity.findViewById(id))
                    }
                    assertFalse("Voice must be absent without its host", activity.findViewById<View>(R.id.omnibox_voice).isShown)
                    assertFalse("Image search must be absent without its host", activity.findViewById<View>(R.id.omnibox_search_image).isShown)
                    assertTrue(shell(activity).handleBack())
                    assertFalse(activity.findViewById<View>(R.id.omnibox_overlay).isShown)
                    assertEquals(CATALOGUE, shell(activity).selectedPersonalTab()?.address)
                }
            }
            var pending: Continuation<List<Suggestion>>? = null
            val delayed = object : SuggestionProvider {
                override val id = "b28-delayed-row"
                override val scope = SuggestionScope.LEMMA
                override suspend fun suggest(query: String, limit: Int): List<Suggestion> =
                    suspendCoroutine { pending = it }
            }
            instrumentation.onMain {
                preferences.addressBarPosition = AddressBarPosition.TOP
                shell(activity).setSuggestionProviders(listOf(delayed))
                shell(activity).openOmnibox()
                activity.findViewById<EditText>(R.id.browser_address).setText("B28 stable result phrase")
                assertNotNull(pending)
                assertFalse("Ask must not appear ahead of a pending earlier group",
                    activity.findViewById<View>(R.id.ask_actions)?.isShown == true)
                pending?.resume(listOf(Suggestion("late", "B28 delayed result",
                    SuggestionAction.Navigate("https://b28-stability.example.invalid/"))))
            }
            await(instrumentation, "Ask did not appear after the preceding groups completed") {
                activity.findViewById<View>(R.id.ask_actions)?.isShown == true
            }
        } finally {
            instrumentation.onMain {
                shell(activity).handleBack()
                shell(activity).setSuggestionProviders(emptyList())
                preferences.addressBarPosition = previous
            }
        }
    }

    @JvmStatic fun newTab(activity: MainActivity, instrumentation: Instrumentation) {
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java,
            File(activity.noBackupFilesDir, "lemma-browsing.db").absolutePath).build()
        val previous = NewTabPreferences.shortcutMode(activity)
        try {
            val dao = database.history()
            dao.clearHistory()
            repeat(8) { index ->
                repeat(10 - index) { visit ->
                    dao.visit(HistoryEntry("b28-tile-$index-$visit", "https://b28-$index.example.invalid/",
                        "B28 site $index", 10_000L + visit))
                }
            }
            instrumentation.onMain {
                NewTabPreferences.setShortcutMode(activity, NewTabShortcutMode.MOST_VISITED)
                shell(activity).setNewTabHooks(NewTabHooks(
                    readingList = NewTabReadingList({ 2 }, {}),
                    rowProviders = (1..4).map { number -> NewTabRowProvider { NewTabRow("B28 Continue $number", open = {}) } },
                ))
                openNewTab(activity)
                assertTrue(activity.findViewById<View>(R.id.omnibox_overlay).isShown)
                assertTrue(shell(activity).handleBack())
            }
            await(instrumentation, "The eight locally ranked shortcut tiles did not render") {
                descendants(shell(activity)).count { it.id == R.id.new_tab_shortcut_tile && it.isShown } == 8
            }
            instrumentation.onMain {
                labelledTarget(activity.findViewById(R.id.new_tab_search))
                val tiles = descendants(shell(activity)).filter { it.id == R.id.new_tab_shortcut_tile && it.isShown }.toList()
                assertEquals((0..7).map { "b28-$it.example.invalid" }, tiles.map { it.contentDescription.toString() })
                tiles.forEach(::labelledTarget)
                val continueTitles = descendants(shell(activity)).filterIsInstance<TextView>().filter(View::isShown)
                    .map { it.text.toString() }.filter { it.startsWith("B28 Continue") }.toList()
                assertEquals(listOf("B28 Continue 1", "B28 Continue 2"), continueTitles)
                assertTrue(descendants(shell(activity)).filterIsInstance<TextView>().any {
                    it.isShown && it.text.toString().contains("Reading list")
                })
                shell(activity).setNewTabHooks(NewTabHooks())
            }
            await(instrumentation, "Empty Continue must be hidden") {
                descendants(shell(activity)).filterIsInstance<TextView>().none { it.isShown && it.text.toString() == "Continue" }
            }
            instrumentation.onMain {
                NewTabPreferences.setShortcutMode(activity, NewTabShortcutMode.HIDE)
                shell(activity).setNewTabHooks(NewTabHooks())
            }
            await(instrumentation, "Hide shortcuts did not remove the grid") {
                !activity.findViewById<View>(R.id.new_tab_shortcuts).isShown
            }
        } finally {
            database.history().clearHistory()
            database.close()
            instrumentation.onMain { NewTabPreferences.setShortcutMode(activity, previous) }
        }
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    @JvmStatic fun navigation(activity: B28BackHostActivity, instrumentation: Instrumentation, openBook: Runnable) {
        val book = CATALOGUE + "book.html"
        val browser = instrumentation.onMain { shell(activity) }
        val root = activity.findViewById<FrameLayout>(android.R.id.content)
        val hostSheet = TextView(activity).apply { text = "Fixture host sheet" }
        lateinit var browserContent: View
        fun detachBrowser() {
            browserContent = root.getChildAt(0)
            root.removeView(browserContent)
        }
        val hostBackCalls = AtomicInteger()
        val hostBack = OnBackInvokedCallback {
            hostBackCalls.incrementAndGet()
            root.removeView(hostSheet)
            root.addView(browserContent)
        }
        // Like the installed Activity, the Manual shell is nested in a host and is detached
        // when the host handles its own sheet. The host has no callback into the tab history.
        instrumentation.onMain {
            detachBrowser()
            activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, hostBack)
            root.addView(browserContent)
        }
        try {
            await(instrumentation, "The fixture title is missing", 90_000) {
                activity.hasWindowFocus() && browser.isShown && browser.selectedPersonalTab()?.address == CATALOGUE &&
                    activity.title.toString() == "Lemma browser fixture" &&
                    activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
            }
            openBook.run()
            await(instrumentation, "The book did not load") { browser.selectedPersonalTab()?.address == book }
            await(instrumentation, "Back should be available after navigation") { activity.findViewById<View>(R.id.browser_back).isEnabled }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "System Back did not return within the tab") {
                browser.selectedPersonalTab()?.address == CATALOGUE && activity.findViewById<View>(R.id.browser_forward).isEnabled
            }
            assertEquals("Back reached the host while the browser had history", 0, hostBackCalls.get())
            awaitBookHistory(activity, instrumentation, book, "Forward did not restore the document") {
                instrumentation.onMain {
                    assertFalse(activity.isFinishing)
                    assertTrue(activity.findViewById<View>(R.id.browser_forward).performClick())
                }
            }
            instrumentation.onMain {
                detachBrowser()
                root.addView(hostSheet)
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Back did not dismiss the detached browser's host sheet") {
                hostBackCalls.get() == 1 && browser.isShown && browser.selectedPersonalTab()?.address == book
            }
        } finally {
            instrumentation.onMain {
                activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(hostBack)
                if (browserContent.parent == null) {
                    root.removeView(hostSheet)
                    root.addView(browserContent)
                }
            }
        }
        openBackHistory(activity, instrumentation)
        awaitAccessibleText(instrumentation, "Lemma browser fixture")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

        instrumentation.onMain { openNewTab(activity) }
        navigate(activity, instrumentation, CATALOGUE)
        await(instrumentation, "The first native-home history entry did not load") {
            shell(activity).selectedPersonalTab()?.address == CATALOGUE && activity.title.toString() == "Lemma browser fixture" &&
                activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
        }
        val historyTab = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
        awaitBookHistory(activity, instrumentation, book, "The second native-home history entry did not load") {
            // Enter intentionally switches to the first tab's book; follow the page link to build this tab's history.
            openBook.run()
        }
        instrumentation.onMain {
            assertEquals("The page link must keep the new tab selected", historyTab, shell(activity).selectedPersonalTab()?.id)
        }
        openBackHistory(activity, instrumentation)
        awaitAccessibleText(instrumentation, "Lemma browser fixture")
        clickAccessibleText(instrumentation, "New tab")
        await(instrumentation, "The history jump did not show native home") {
            activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
        }
        instrumentation.onMain { activity.findViewById<View>(R.id.browser_forward).performClick() }
        await(instrumentation, "Forward from native home skipped the first history entry") {
            shell(activity).selectedPersonalTab()?.address == CATALOGUE
        }
        await(instrumentation, "The second history entry was lost after returning from native home") {
            activity.findViewById<View>(R.id.browser_forward).isEnabled
        }
        instrumentation.onMain { activity.findViewById<View>(R.id.browser_forward).performClick() }
        await(instrumentation, "The second Forward from native home did not reopen the book") {
            shell(activity).selectedPersonalTab()?.address == book
        }
        instrumentation.onMain { openNewTab(activity) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await(instrumentation, "Back did not close the new tab's omnibox and keyboard") {
            !activity.findViewById<View>(R.id.omnibox_overlay).isShown &&
                activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != true
        }
        instrumentation.onMain {
            assertTrue(activity.findViewById<View>(R.id.new_tab_search).isShown)
            assertFalse(activity.isFinishing)
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        await(instrumentation, "Back at the start of history did not return to the Activity") {
            activity.isFinishing || !activity.hasWindowFocus()
        }
    }

    @JvmStatic fun titleOnlyTabAndClipboard(activity: MainActivity, instrumentation: Instrumentation) {
        val manager = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
        val previousClip = instrumentation.onMain { manager.primaryClip }
        val book = CATALOGUE + "book.html"
        try {
            instrumentation.onMain {
                val clip = ClipData.newPlainText("B28 sensitive fixture", book)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                manager.setPrimaryClip(clip)
                openNewTab(activity)
                shell(activity).handleBack()
                activity.findViewById<View>(R.id.browser_tabs).performClick()
                val tray = activity.findViewById<View>(R.id.tab_switcher)
                val cards = descendants(tray).filter { it.id == R.id.tab_switcher_tab && it.isShown }.toList()
                assertEquals(2, cards.size)
                assertTrue(cards.last().contentDescription.toString().startsWith(activity.getString(R.string.new_tab)))
                assertFalse(cards.last().contentDescription.toString().contains("new-tab.lemma.invalid"))
                descendants(tray).first { it.id == R.id.tab_switcher_close_tab && it.isShown }.performClick()
                openNewTab(activity)
                assertTrue(activity.findViewById<View>(R.id.omnibox_paste_and_go).performClick())
            }
            await(instrumentation, "Explicit Paste and go did not navigate") { shell(activity).selectedPersonalTab()?.address == book }
            instrumentation.onMain {
                shell(activity).openOmnibox()
            }
            await(instrumentation, "Sensitive content must stay available to explicit paste") {
                activity.findViewById<View>(R.id.omnibox_paste_and_go).isShown
            }
            instrumentation.onMain {
                val rows = activity.findViewById<View>(R.id.omnibox_suggestion_rows)
                assertFalse("A sensitive clip was offered as an automatic suggestion",
                    descendants(rows).any { it.contentDescription?.contains(activity.getString(R.string.omnibox_clipboard_link)) == true })
                activity.findViewById<View>(R.id.omnibox_scope_tabs).performClick()
                val nativeTab = descendants(rows).first { it.isClickable && it.contentDescription?.toString() == "New tab" }
                assertTrue(nativeTab.isShown)
                // The preselected address was never edited. Enter still selects the first Tabs result.
                activity.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
            }
            await(instrumentation, "Enter in Tabs did not switch to the title-only native home") {
                activity.findViewById<View>(R.id.new_tab_search).isShown &&
                    !activity.findViewById<View>(R.id.omnibox_overlay).isShown
            }
        } finally {
            instrumentation.onMain {
                if (previousClip != null) manager.setPrimaryClip(previousClip)
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) manager.clearPrimaryClip()
            }
        }
    }

    @JvmStatic fun exactAddressSwitch(activity: MainActivity, instrumentation: Instrumentation) {
        val first = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
        instrumentation.onMain { openNewTab(activity) }
        val book = CATALOGUE + "book.html"
        navigate(activity, instrumentation, book)
        await(instrumentation, "The second tab did not load") {
            shell(activity).selectedPersonalTab()?.address == book &&
                activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
        }
        val second = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
        assertTrue("The fixture needs two different tabs", first != second)
        instrumentation.onMain {
            shell(activity).openOmnibox()
            activity.findViewById<EditText>(R.id.browser_address).apply {
                setText(CATALOGUE)
                setSelection(length())
            }
        }
        await(instrumentation, "The matching open tab was not offered") {
            descendants(activity.findViewById(R.id.omnibox_suggestion_rows)).any {
                it.isShown && it.isClickable && it.contentDescription?.contains(CATALOGUE) == true
            }
        }
        instrumentation.onMain {
            assertEquals("An exact tab match must not receive the longer book URL as an inline suffix",
                CATALOGUE, activity.findViewById<EditText>(R.id.browser_address).text.toString())
            activity.findViewById<EditText>(R.id.browser_address).onEditorAction(EditorInfo.IME_ACTION_GO)
        }
        await(instrumentation, "Enter in All loaded the address instead of switching to its existing tab") {
            shell(activity).selectedPersonalTab()?.id == first &&
                !activity.findViewById<View>(R.id.omnibox_overlay).isShown
        }
    }

    @JvmStatic fun currentAddressNavigation(activity: MainActivity, instrumentation: Instrumentation) {
        HttpFixture().use { server ->
            val address = server.address("/scroll")
            navigate(activity, instrumentation, address)
            await(instrumentation, "The current-address fixture did not load") {
                shell(activity).selectedPersonalTab()?.address == address &&
                    activity.title.toString().startsWith("B28 scroll") && server.scrollRequests.get() > 0 &&
                    activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
            }
            val selected = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
            val requests = server.scrollRequests.get()
            navigate(activity, instrumentation, address)
            await(instrumentation, "Re-entering the current address became a no-op tab switch") {
                server.scrollRequests.get() > requests && shell(activity).selectedPersonalTab()?.id == selected
            }
        }
    }

    @JvmStatic fun hiddenToolbarPageTap(activity: MainActivity, instrumentation: Instrumentation) {
        HttpFixture().use { server ->
            navigate(activity, instrumentation, server.address("/scroll"))
            await(instrumentation, "The bottom-control fixture did not load") {
                activity.title.toString().startsWith("B28 scroll") &&
                    activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE &&
                    activity.hasWindowFocus() && (Build.VERSION.SDK_INT < 30 ||
                        activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false)
            }
            val gecko = instrumentation.onMain { descendants(shell(activity)).filterIsInstance<GeckoView>().first { it.isShown } }
            gesture(instrumentation, gecko, .5f, .8f, .5f, .25f)
            await(instrumentation, "The page did not finish scrolling with the toolbar hidden") {
                activity.title.toString() == "B28 scroll settled" &&
                    !activity.findViewById<View>(R.id.browser_action_row).isShown
            }
            val reveal = instrumentation.onMain {
                descendants(shell(activity)).single {
                    it.isShown && it.contentDescription == activity.getString(R.string.browser_show_toolbar)
                }.also(::labelledTarget)
            }
            // The fixture's fixed 40 CSS px button is inside the old transparent 48 dp hit region.
            val point = instrumentation.onMain {
                val location = IntArray(2).also(gecko::getLocationOnScreen)
                floatArrayOf(location[0] + gecko.width / 2f,
                    location[1] + gecko.height - 20 * gecko.resources.displayMetrics.density)
            }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point[0], point[1], 0).also {
                    it.source = InputDevice.SOURCE_TOUCHSCREEN
                    instrumentation.sendPointerSync(it)
                    it.recycle()
                }
            }
            await(instrumentation, "The hidden toolbar swallowed the page button's tap") {
                activity.title.toString() == "B28 bottom tapped"
            }
            instrumentation.onMain {
                assertTrue("The reveal action must remain accessible", reveal.performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            await(instrumentation, "The accessible reveal action did not restore the toolbar") {
                val row = activity.findViewById<View>(R.id.browser_action_row)
                row.isShown && row.alpha > .9f && row.getGlobalVisibleRect(Rect())
            }
        }
    }

    @JvmStatic fun gestures(activity: MainActivity, instrumentation: Instrumentation) {
        HttpFixture().use { server ->
            val first = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
            instrumentation.onMain { openNewTab(activity) }
            navigate(activity, instrumentation, server.address("/scroll"))
            await(instrumentation, "The scroll fixture did not load") { activity.title.toString().startsWith("B28 scroll") }
            val second = instrumentation.onMain { checkNotNull(shell(activity).selectedPersonalTab()).id }
            assertTrue(first != second)
            gesture(instrumentation, instrumentation.onMain { activity.findViewById(R.id.browser_omnibox) }, .15f, .5f, .85f, .5f)
            await(instrumentation, "Swiping right did not select the preceding tab") { shell(activity).selectedPersonalTab()?.id == first }
            gesture(instrumentation, instrumentation.onMain { activity.findViewById(R.id.browser_omnibox) }, .85f, .5f, .15f, .5f)
            await(instrumentation, "Swiping left did not select the following tab") { shell(activity).selectedPersonalTab()?.id == second }
            val gecko = instrumentation.onMain { descendants(shell(activity)).filterIsInstance<GeckoView>().first { it.isShown } }
            gesture(instrumentation, gecko, .5f, .8f, .5f, .25f)
            await(instrumentation, "Downward page scroll did not hide the chrome") {
                val row = activity.findViewById<View>(R.id.browser_action_row)
                !row.isShown || row.alpha < .1f || !row.getGlobalVisibleRect(android.graphics.Rect())
            }
            gesture(instrumentation, gecko, .5f, .25f, .5f, .8f)
            await(instrumentation, "Upward page scroll did not restore the chrome") {
                val row = activity.findViewById<View>(R.id.browser_action_row)
                row.isShown && row.alpha > .9f && row.getGlobalVisibleRect(android.graphics.Rect())
            }
            val loaded = server.requests.get()
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_reload_stop).performClick() }
            await(instrumentation, "Reload did not reach the fixture server") { server.requests.get() > loaded }
            gesture(instrumentation, instrumentation.onMain { activity.findViewById(R.id.browser_omnibox) }, .5f, .9f, .5f, -.8f)
            await(instrumentation, "Swipe up did not open the tab switcher") {
                activity.findViewById<View>(R.id.tab_switcher).isShown
            }
        }
    }

    @JvmStatic fun errors(activity: MainActivity, instrumentation: Instrumentation) {
        // Offline is an injected engine event: the emulator's network stays untouched for other tests.
        // The shell observer, native page, primary action and Details are the real implementation.
        instrumentation.onMain {
            val gecko = descendants(shell(activity)).filterIsInstance<GeckoView>().first { it.isShown }
            val session = checkNotNull(gecko.session)
            session.navigationDelegate?.onLoadError(session, "https://offline.fixture.invalid/",
                WebRequestError(WebRequestError.ERROR_OFFLINE, WebRequestError.ERROR_CATEGORY_NETWORK))
        }
        assertError(activity, instrumentation, R.string.browser_error_offline, R.string.browser_try_again)
        navigate(activity, instrumentation, "https://b28-missing.example.invalid/")
        assertError(activity, instrumentation, R.string.browser_error_dns, R.string.browser_try_again)
        Bf4PasskeyTlsFixture().use { tls ->
            navigate(activity, instrumentation, tls.origin.resolve("/b28-untrusted").toASCIIString())
            assertError(activity, instrumentation, R.string.browser_error_certificate, R.string.browser_site_info)
        }
        navigate(activity, instrumentation, CATALOGUE)
        await(instrumentation, "The page before rule denial did not load") {
            shell(activity).selectedPersonalTab()?.address == CATALOGUE
        }
        HttpFixture().use { server ->
            val blocked = server.address("/blocked-by-rule")
            val reason = "site-rule fixture-block: navigation denied"
            val previousToolbar = instrumentation.onMain {
                activity.findViewById<TextView>(R.id.browser_omnibox).text.toString()
            }
            val previousSecurity = instrumentation.onMain {
                activity.findViewById<View>(R.id.browser_site_chip).contentDescription.toString()
            }
            instrumentation.onMain {
                shell(activity).setNavigationRules(BrowserNavigationRules { address ->
                    reason.takeIf { address == blocked }
                })
            }
            try {
                navigate(activity, instrumentation, blocked)
                assertError(activity, instrumentation, R.string.browser_error_rule, R.string.browser_back, reason)
                assertEquals("Denied navigation reached the server", 0, server.requests.get())
                instrumentation.onMain { activity.findViewById<View>(R.id.browser_error_action).performClick() }
                await(instrumentation, "Go back did not restore the retained page") {
                    activity.findViewById<View>(R.id.browser_error_page)?.isShown != true &&
                        shell(activity).selectedPersonalTab()?.address == CATALOGUE
                }
                instrumentation.onMain {
                    assertEquals("The denied address remained in the toolbar", previousToolbar,
                        activity.findViewById<TextView>(R.id.browser_omnibox).text.toString())
                    assertEquals(previousSecurity, activity.findViewById<View>(R.id.browser_site_chip).contentDescription.toString())
                    openNewTab(activity)
                }
                navigate(activity, instrumentation, blocked)
                assertError(activity, instrumentation, R.string.browser_error_rule, R.string.browser_back, reason)
                assertDeniedAddressNotRestored(activity, blocked)
                instrumentation.onMain {
                    assertFalse("A first-load denial must not be covered by GeckoView",
                        descendants(shell(activity)).filterIsInstance<GeckoView>().any { it.isShown })
                    activity.findViewById<View>(R.id.browser_tabs).performClick()
                    val tray = activity.findViewById<View>(R.id.tab_switcher)
                    descendants(tray).first { it.id == R.id.tab_switcher_tab && it.isShown }.performClick()
                    assertEquals(CATALOGUE, shell(activity).selectedPersonalTab()?.address)
                    shell(activity).openOmnibox()
                    activity.findViewById<View>(R.id.omnibox_scope_tabs).performClick()
                    val rows = activity.findViewById<View>(R.id.omnibox_suggestion_rows)
                    val label = activity.getString(R.string.browser_error_rule)
                    val errorTab = descendants(rows).firstOrNull {
                        it.isClickable && it.contentDescription?.toString() == label
                    }
                    assertNotNull("The blocked tab was missing or displayed its unavailable address", errorTab)
                    checkNotNull(errorTab).performClick()
                    assertTrue("Switching tabs did not restore the error page", activity.findViewById<View>(R.id.browser_error_page).isShown)
                    activity.findViewById<View>(R.id.browser_error_action).performClick()
                }
                await(instrumentation, "A first-load denial did not return to native home") {
                    activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
                }
                assertEquals("A denied first navigation reached the server", 0, server.requests.get())
            } finally {
                instrumentation.onMain { shell(activity).setNavigationRules(null) }
            }
        }
    }

    private fun assertDeniedAddressNotRestored(activity: MainActivity, blocked: String) {
        val database = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, TabDatabase.FILE_NAME).absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2).build()
        try {
            val snapshot = database.snapshot()
            val selected = checkNotNull(snapshot.status()).selected
            assertEquals("Denial replaced the selected native home in Room", "https://new-tab.lemma.invalid/",
                snapshot.tabs().single { it.id == selected }.address)
            assertFalse("A host-denied URL was persisted in the legacy mirror",
                File(activity.noBackupFilesDir, "manual-personal-tabs.v1").readText().contains(blocked))
        } finally {
            database.close()
        }
    }

    @JvmStatic fun slowPage(activity: MainActivity, instrumentation: Instrumentation) {
        HttpFixture().use { server ->
            navigate(activity, instrumentation, server.address("/slow"))
            await(instrumentation, "A slow page did not expose Stop after eight seconds", 12_000) {
                activity.findViewById<View>(R.id.browser_slow_load).isShown
            }
            instrumentation.onMain {
                val stop = activity.findViewById<View>(R.id.browser_slow_load)
                labelledTarget(stop)
                assertTrue(stop.performClick())
            }
            await(instrumentation, "Stop did not clear the slow loading state") {
                !activity.findViewById<View>(R.id.browser_slow_load).isShown
            }
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    @Suppress("DEPRECATION")
    @JvmStatic fun largeText(activity: MainActivity, instrumentation: Instrumentation) {
        val original = Configuration(activity.resources.configuration)
        val preferences = BrowserChromePreferences(activity)
        val oldShortcut = preferences.toolbarShortcut
        val oldPosition = preferences.addressBarPosition
        var enlarged: ManualTabView? = null
        try {
            instrumentation.onMain {
                shell(activity).close()
                val config = Configuration(original).apply { fontScale = 2f }
                activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
                preferences.toolbarShortcut = ToolbarShortcut.FORWARD
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
                enlarged = ManualTabView.personal(activity, "about:blank")
                // A split-screen-width viewport must retain 48dp actions at 200% text scale.
                activity.setContentView(enlarged, ViewGroup.LayoutParams(
                    (230 * activity.resources.displayMetrics.density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                for (id in listOf(R.id.browser_back, R.id.browser_forward, R.id.browser_tabs,
                    R.id.browser_ask, R.id.browser_menu, R.id.browser_omnibox, R.id.new_tab_search)) {
                    labelledTarget(activity.findViewById(id))
                }
                for (text in descendants(checkNotNull(enlarged)).filterIsInstance<TextView>().filter(View::isShown)) {
                    val layout = text.layout ?: continue
                    if (text is EditText || text.id == R.id.browser_omnibox) continue
                    assertTrue("Text clipped at 200%: ${text.text}",
                        layout.height <= text.height - text.compoundPaddingTop - text.compoundPaddingBottom)
                }
            }
            navigate(activity, instrumentation, CATALOGUE)
            await(instrumentation, "The large-text HTTP page did not load") {
                shell(activity).selectedPersonalTab()?.address == CATALOGUE
            }
            instrumentation.onMain {
                labelledTarget(activity.findViewById(R.id.browser_site_chip))
                labelledTarget(activity.findViewById(R.id.browser_omnibox))
                labelledTarget(activity.findViewById(R.id.browser_reload_stop))
                assertTrue("The compact site chip must retain its security label",
                    activity.findViewById<View>(R.id.browser_site_chip).contentDescription.toString()
                        .contains(activity.getString(R.string.browser_connection_insecure)))
                shell(activity).openOmnibox()
                val overlay = activity.findViewById<View>(R.id.omnibox_overlay)
                val height = (145 * overlay.resources.displayMetrics.density).toInt()
                overlay.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, Gravity.BOTTOM)
            }
            await(instrumentation, "The keyboard did not open at 200% font scale") {
                val field = activity.findViewById<EditText>(R.id.browser_address)
                field.hasFocus() && field.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            }
            instrumentation.onMain {
                val field = activity.findViewById<EditText>(R.id.browser_address)
                val bounds = Rect()
                assertTrue("The address field was clipped by other controls", field.getGlobalVisibleRect(bounds))
                assertEquals(field.height, bounds.height())
                assertTrue("The address field is smaller than its touch target",
                    field.height >= (48 * field.resources.displayMetrics.density).toInt())
                for (id in listOf(R.id.omnibox_scope_history, R.id.omnibox_edit_url)) {
                    val control = activity.findViewById<View>(id)
                    control.requestRectangleOnScreen(Rect(0, 0, control.width, control.height), true)
                    labelledTarget(control)
                    assertTrue("The action could not be scrolled into view", control.getGlobalVisibleRect(bounds))
                    assertEquals(control.height, bounds.height())
                    assertEquals(control.width, bounds.width())
                    assertTrue("Scrolling actions obscured the field", field.getGlobalVisibleRect(bounds))
                    assertEquals(field.height, bounds.height())
                }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await(instrumentation, "Back with the IME open did not close the omnibox") {
                !activity.findViewById<View>(R.id.omnibox_overlay).isShown
            }
        } finally {
            instrumentation.onMain {
                enlarged?.close()
                preferences.toolbarShortcut = oldShortcut
                preferences.addressBarPosition = oldPosition
                activity.resources.updateConfiguration(original, activity.resources.displayMetrics)
            }
        }
    }

    private fun assertError(activity: MainActivity, instrumentation: Instrumentation, title: Int, action: Int,
        technicalReason: String = "Gecko error") {
        await(instrumentation, "The expected Lemma error page did not appear") {
            activity.findViewById<TextView>(R.id.browser_error_title)?.text?.toString() == activity.getString(title)
        }
        instrumentation.onMain {
            val primary = activity.findViewById<TextView>(R.id.browser_error_action)
            assertEquals(activity.getString(action), primary.text.toString())
            labelledTarget(primary)
            val details = activity.findViewById<View>(R.id.browser_error_details)
            labelledTarget(details)
            assertFalse(activity.findViewById<View>(R.id.browser_error_reason).isShown)
            details.performClick()
            val reason = activity.findViewById<TextView>(R.id.browser_error_reason)
            assertTrue(reason.isShown)
            assertTrue("Technical details must name the failure", reason.text.toString().contains(technicalReason))
        }
    }

    private fun openNewTab(activity: Activity) {
        val tray = activity.findViewById<View>(R.id.tab_switcher)
        if (!tray.isShown) activity.findViewById<View>(R.id.browser_tabs).performClick()
        check(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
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

    private fun shell(activity: Activity): ManualTabView {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun labelledTarget(view: View?) {
        assertNotNull("A new control is missing", view)
        val target = checkNotNull(view)
        val label = target.contentDescription?.toString().orEmpty().ifBlank { (target as? TextView)?.text?.toString().orEmpty() }
        assertTrue("A new control has no TalkBack label", label.isNotBlank())
        val minimum = (48 * target.resources.displayMetrics.density).toInt()
        assertTrue("Touch target smaller than 48dp: $label (${target.width}x${target.height})",
            target.width >= minimum && target.height >= minimum)
    }

    private fun screenY(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1]

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun historyDialogRoot(instrumentation: Instrumentation): AccessibilityNodeInfo? {
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val root = automation.rootInActiveWindow ?: return null
        val context = instrumentation.targetContext
        val heading = context.getString(R.string.browser_back_history)
        val titles = root.findAccessibilityNodeInfosByText(heading)
        val isHistoryDialog = root.packageName == context.packageName && titles.any {
            it.isVisibleToUser && it.text?.toString() == heading
        }
        titles.forEach { it.recycle() }
        if (isHistoryDialog) return root
        root.recycle()
        return null
    }

    private fun accessibleText(instrumentation: Instrumentation, text: String): Boolean {
        val root = historyDialogRoot(instrumentation) ?: return false
        val matches = root.findAccessibilityNodeInfosByText(text)
        val found = matches.any { it.isVisibleToUser && it.text?.toString() == text }
        matches.forEach { it.recycle() }
        root.recycle()
        return found
    }

    private fun openBackHistory(activity: Activity, instrumentation: Instrumentation) {
        await(instrumentation, "The Back history action did not become available") {
            activity.hasWindowFocus() && activity.findViewById<View>(R.id.browser_back).let {
                it.isAttachedToWindow && it.isShown && it.isLongClickable
            }
        }
        instrumentation.onMain { assertTrue(activity.findViewById<View>(R.id.browser_back).performLongClick()) }
        awaitAccessibleText(instrumentation, activity.getString(R.string.browser_back_history))
    }

    private fun awaitBookHistory(activity: Activity, instrumentation: Instrumentation, book: String, message: String,
                                navigate: () -> Unit) {
        val session = instrumentation.onMain {
            checkNotNull(descendants(shell(activity)).filterIsInstance<GeckoView>().single { it.isShown }.session)
        }
        val delegate = instrumentation.onMain { checkNotNull(session.historyDelegate) }
        var catalogueInBackList = false
        // The dialog takes a snapshot of this callback's entries. The native Home entry alone enables Back.
        val observer = B30MenuFixture.forwarding(GeckoSession.HistoryDelegate::class.java, delegate,
            object : GeckoSession.HistoryDelegate {
                override fun onHistoryStateChange(session: GeckoSession, historyList: GeckoSession.HistoryDelegate.HistoryList) {
                    delegate.onHistoryStateChange(session, historyList)
                    val current = historyList.currentIndex
                    catalogueInBackList = historyList.getOrNull(current)?.uri == book && historyList.take(current.coerceAtLeast(0)).any {
                        it.uri == CATALOGUE && it.title == "Lemma browser fixture"
                    }
                }
            })
        instrumentation.onMain { session.historyDelegate = observer }
        try {
            navigate()
            await(instrumentation, message) {
                catalogueInBackList && shell(activity).selectedPersonalTab()?.address == book &&
                    activity.title.toString() == "Sample book record" &&
                    activity.findViewById<View>(R.id.browser_load_progress).visibility != View.VISIBLE
            }
        } finally {
            instrumentation.onMain { if (session.historyDelegate === observer) session.historyDelegate = delegate }
        }
    }

    private fun awaitAccessibleText(instrumentation: Instrumentation, text: String) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        do {
            if (accessibleText(instrumentation, text)) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Missing accessible text: $text")
    }

    private fun clickAccessibleText(instrumentation: Instrumentation, text: String) {
        val root = checkNotNull(historyDialogRoot(instrumentation))
        val matches = root.findAccessibilityNodeInfosByText(text)
        val target = matches.firstOrNull { it.isVisibleToUser && it.text?.toString() == text }
        assertNotNull("Missing accessible action: $text", target)
        assertTrue(target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
        matches.forEach { it.recycle() }
        root.recycle()
        instrumentation.waitForIdleSync()
    }

    private fun <T> Instrumentation.onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(instrumentation: Instrumentation, message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (instrumentation.onMain(condition)) return
            SystemClock.sleep(50)
        }
        assertTrue(message, instrumentation.onMain(condition))
    }

    private fun gesture(instrumentation: Instrumentation, view: View, x0: Float, y0: Float, x1: Float, y1: Float) {
        val bounds = instrumentation.onMain {
            val location = IntArray(2).also(view::getLocationOnScreen)
            floatArrayOf(location[0].toFloat(), location[1].toFloat(), view.width.toFloat(), view.height.toFloat())
        }
        val down = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val fraction = step / 12f
            val action = when (step) { 0 -> MotionEvent.ACTION_DOWN; 12 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds[0] + bounds[2] * (x0 + (x1 - x0) * fraction),
                bounds[1] + bounds[3] * (y0 + (y1 - y0) * fraction), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
            SystemClock.sleep(20)
        }
        instrumentation.waitForIdleSync()
    }

    private class HttpFixture : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val stopped = CountDownLatch(1)
        val requests = AtomicInteger()
        val scrollRequests = AtomicInteger()
        @Volatile private var client: Socket? = null
        fun address(path: String) = "http://127.0.0.1:${listener.localPort}$path"
        private val worker = thread(name = "B28 loopback fixture", isDaemon = true) {
            while (!listener.isClosed) {
                try {
                    listener.accept().use { socket ->
                        client = socket
                        socket.soTimeout = 2_000
                        val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = reader.readLine().orEmpty()
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        if (request.startsWith("GET /slow ")) {
                            stopped.await(20, TimeUnit.SECONDS)
                            return@use
                        }
                        val count = requests.incrementAndGet()
                        if (request.startsWith("GET /scroll ")) scrollRequests.incrementAndGet()
                        val body = "<!doctype html><meta name='viewport' content='width=device-width'><title>B28 scroll $count</title>" +
                            "<style>body{height:12000px;margin:24px;font:20px sans-serif}</style><h1>B28 scroll fixture</h1>" +
                            "<p>Synthetic content for native gestures and reload.</p>" +
                            "<button style='position:fixed;left:0;bottom:0;width:100%;height:40px' " +
                            "onclick=\"document.title='B28 bottom tapped'\">B28 bottom control</button>" +
                            "<script>document.addEventListener('scrollend',()=>{" +
                            "if(window.scrollY>0)document.title='B28 scroll settled'});</script>"
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(bytes)
                            flush()
                        }
                    }
                } catch (_: java.io.IOException) {
                    // Stop/reload can close a speculative connection before its request arrives.
                } finally {
                    client = null
                }
            }
        }
        override fun close() {
            stopped.countDown()
            listener.close()
            client?.close()
            worker.join(3_000)
            check(!worker.isAlive) { "B28 fixture server did not stop" }
        }
    }
}

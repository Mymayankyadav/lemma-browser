// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.library.LibraryPage
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.settings.BrowserSettingsView
import org.mozilla.geckoview.GeckoView

/** B47G view regressions, with the same isolated tabs and guarded device runner as B43. */
class B47DialogFixturesTest : GuardedBrowserFixtureTest() {
    fun testFindPlacementAndCount() = withPages { activity, view, _, prefs ->
        onMain { prefs.addressBarPosition = AddressBarPosition.TOP }
        openMenu(activity, R.string.find_in_page)
        val field = awaitValue("Find query") { activity.findViewById<EditText>(R.id.find_query)?.takeIf { it.isShown } }
        onMain {
            val page = descendants(view).filterIsInstance<GeckoView>().first { it.isShown }
            junit.framework.Assert.assertTrue(screenY(field) < screenY(page))
            val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val bar = (field.parent as View).parent as View
            junit.framework.Assert.assertEquals(if (night) 0xFF30302E.toInt() else 0xFFFAF9F5.toInt(), (bar.background as ColorDrawable).color)
            field.setText("orchid")
        }
        val full = activity.getString(R.string.find_count, 1, 3)
        val status = awaitValue("Accessible match count") {
            descendants(field.parent as View).filterIsInstance<TextView>()
                .firstOrNull { it.contentDescription?.toString() == full }
        }
        onMain {
            junit.framework.Assert.assertEquals("1/3", status.text.toString())
            junit.framework.Assert.assertEquals(full, status.contentDescription.toString())
            for (id in listOf(R.string.find_previous, R.string.find_next, R.string.page_find_options, R.string.close_find)) {
                target(named(field.parent as View, activity.getString(id)))
            }
            prefs.addressBarPosition = AddressBarPosition.BOTTOM
        }
        awaitValue("Find above bottom chrome") {
            val page = descendants(view).filterIsInstance<GeckoView>().first { it.isShown }
            field.takeIf { screenY(it) >= screenY(page) + page.height }
        }
        onMain { prefs.v12Look = false }
        awaitValue("Legacy find field restored") { field.takeIf { it.background != null } }
        onMain {
            junit.framework.Assert.assertEquals(full, status.text.toString())
            junit.framework.Assert.assertNull(status.contentDescription)
            junit.framework.Assert.assertTrue(named(field.parent as View, activity.getString(R.string.close_find)).performClick())
        }
        check(awaitValue("Find closed") { true.takeIf { activity.findViewById<View>(R.id.find_query) == null } })
    }

    fun testSiteInformationRealOriginAndDisclosure() = withPages { activity, _, server, _ ->
        onMain { junit.framework.Assert.assertTrue(activity.findViewById<View>(R.id.browser_site_chip).performClick()) }
        val head = awaitValue("Site information") { dialogText(activity.getString(R.string.b32_siteinfo_title)) }
        val root = head.rootView
        onMain {
            junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.toString() == server.origin })
            junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.b32_siteinfo_connection_insecure)
            })
            if (activity.resources.configuration.screenWidthDp > 700) {
                val disclosure = descendants(root).first {
                    it.isShown && it.isClickable && it.contentDescription?.toString()
                        ?.startsWith(activity.getString(R.string.b32_siteinfo_permissions)) == true
                }
                junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<android.widget.Switch>().none { it.isShown })
                junit.framework.Assert.assertTrue(disclosure.performClick())
            }
        }
        val camera = awaitValue("Camera permission row") {
            descendants(root).filterIsInstance<android.widget.Switch>().firstOrNull {
                it.isShown && it.isEnabled && it.text.toString() == activity.getString(R.string.b32_siteinfo_camera)
            }
        }
        onMain {
            target(camera)
            junit.framework.Assert.assertNull(camera.thumbDrawable)
            if (Build.VERSION.SDK_INT >= 30) junit.framework.Assert.assertFalse(camera.stateDescription.isNullOrBlank())
            val close = named(root, activity.getString(R.string.b32_siteinfo_close))
            target(close)
            junit.framework.Assert.assertTrue(close.performClick())
        }
    }

    /** Requires Part H to route the existing Library entry to the G sheet. Never actually deletes user data. */
    fun testDeleteDataSheetRangePolicy() = withPages { activity, view, _, _ ->
        onMain { view.openLibrary(LibraryPage.DELETE_BROWSING_DATA) }
        val head = awaitValue("Delete-data sheet") { dialogText(activity.getString(R.string.library_clear_data)) }
        val root = head.rootView
        val restricted = listOf(R.string.library_cookies_and_sites, R.string.library_cache, R.string.library_site_permissions)
        fun checks() = descendants(root).filterIsInstance<CheckBox>().toList()
        onMain {
            target(named(root, activity.getString(R.string.b43_close)))
            val delete = named(root, activity.getString(R.string.library_delete_data)) as TextView
            junit.framework.Assert.assertEquals(activity.getString(R.string.library_delete), delete.text.toString())
            target(delete)
            junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.b47g_clear_all_time_note)
            })
            junit.framework.Assert.assertEquals(6, checks().size)
            for (id in restricted) {
                val box = checks().first { it.text.toString().startsWith(activity.getString(id)) }
                junit.framework.Assert.assertFalse(box.isEnabled)
                junit.framework.Assert.assertFalse(box.isChecked)
            }
            val label = activity.getString(R.string.library_label_value, activity.getString(R.string.library_time_range),
                activity.getString(R.string.library_last_15_minutes))
            junit.framework.Assert.assertTrue(named(root, label).performClick())
        }
        val choices = awaitValue("Time range chooser") {
            windows().flatMap { descendants(it) }.filterIsInstance<ListView>().firstOrNull { it.isShown }
        }
        onMain {
            val index = (0 until choices.adapter.count).first {
                choices.adapter.getItem(it).toString() == activity.getString(R.string.library_all_time)
            }
            choices.performItemClick(choices.getChildAt(index - choices.firstVisiblePosition), index, choices.adapter.getItemId(index))
        }
        awaitValue("All-time types enabled") {
            true.takeIf { restricted.all { id ->
                checks().any { it.text.toString() == activity.getString(id) && it.isEnabled }
            } }
        }
        // Confirm is still a separate, explicit owner action. Cancel without deleting anything.
        onMain { junit.framework.Assert.assertTrue(named(root, activity.getString(R.string.library_delete_data)).performClick()) }
        val confirmTitle = awaitValue("Delete confirmation") { dialogText(activity.getString(R.string.library_confirm_clear)) }
        onMain {
            val confirmRoot = confirmTitle.rootView
            val confirm = confirmRoot.findViewById<TextView>(android.R.id.button1)
            val cancel = confirmRoot.findViewById<TextView>(android.R.id.button2)
            junit.framework.Assert.assertEquals(activity.getString(R.string.library_delete_data), confirm.text.toString())
            junit.framework.Assert.assertEquals(activity.getString(android.R.string.cancel), cancel.text.toString())
            target(confirm)
            target(cancel)
            junit.framework.Assert.assertTrue(cancel.performClick())
        }
        awaitValue("Confirmation dismissed") {
            true.takeIf { dialogText(activity.getString(R.string.library_confirm_clear)) == null }
        }
        onMain { junit.framework.Assert.assertTrue(named(root, activity.getString(R.string.b43_close)).performClick()) }
    }

    fun testSettingsChoiceDetailBar() = withPages { activity, _, _, prefs ->
        val position = prefs.addressBarPosition
        onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
        val menu = awaitValue("Browser menu") { panel(R.id.browser_menu_sheet) }
        onMain { junit.framework.Assert.assertTrue(named(menu, "Settings").performClick()) }
        val settings = awaitValue("Browser settings") {
            windows().flatMap { descendants(it) }.filterIsInstance<BrowserSettingsView>().firstOrNull { it.isShown }
        }
        junit.framework.Assert.assertTrue("The v12 settings catalogue is active", prefs.v12Look)
        val title = activity.getString(R.string.b46_address_row)
        onMain { settings.searchFor(title) }
        val row = awaitValue("Address row setting") {
            descendants(settings).filterIsInstance<TextView>().firstOrNull {
                it !is EditText && it.isShown && it.text.toString() == title
            }
                ?.let { label -> generateSequence(label as View) { it.parent as? View }.firstOrNull { it.isClickable } }
        }
        onMain { junit.framework.Assert.assertTrue(row.performClick()) }
        val bar = awaitValue("Settings detail title") {
            windows().flatMap { descendants(it) }.filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.text.toString() == title &&
                    descendants(it.rootView).filterIsInstance<RadioButton>().any { radio -> radio.isShown }
            }
        }
        onMain {
            val root = bar.rootView
            junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.b43_browser_settings_title)
            })
            junit.framework.Assert.assertTrue(descendants(root).filterIsInstance<RadioButton>().count { it.isShown } >= 2)
            val back = named(root, activity.getString(R.string.b32_settings_back))
            target(back)
            junit.framework.Assert.assertTrue(back.performClick())
            junit.framework.Assert.assertEquals(position, prefs.addressBarPosition)
        }
    }

    private fun withPages(block: (MainActivity, ManualTabView, PageServer, BrowserChromePreferences) -> Unit) {
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity) { activity, _, _ ->
            PageServer().use { server ->
                val prefs = BrowserChromePreferences(activity)
                val originalLook = prefs.v12Look
                val originalPosition = prefs.addressBarPosition
                val resources = activity.resources
                val originalConfig = Configuration(resources.configuration)
                var view: ManualTabView? = null
                try {
                    for (night in listOf(false, true)) {
                        onMain {
                            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
                            (if (root is CompanionBrowser) root.browser else root as ManualTabView).close()
                            val config = Configuration(originalConfig)
                            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                                (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                            @Suppress("DEPRECATION")
                            resources.updateConfiguration(config, resources.displayMetrics)
                            prefs.v12Look = true
                            prefs.addressBarPosition = AddressBarPosition.BOTTOM
                            // A second host must not pass readiness with the previous host's title.
                            activity.title = ""
                            view = ManualTabView.personal(activity, server.page)
                            activity.setContentView(view)
                        }
                        instrumentation.waitForIdleSync()
                        awaitValue("Fixture page loaded") {
                            true.takeIf {
                                activity.hasWindowFocus() && activity.title.toString() == "B47G fixture" &&
                                    view?.selectedPersonalTab()?.address == server.page &&
                                    activity.findViewById<View>(R.id.browser_load_progress)?.visibility != View.VISIBLE
                            }
                        }
                        block(activity, checkNotNull(view), server, prefs)
                    }
                } finally {
                    onMain {
                        view?.close()
                        prefs.v12Look = originalLook
                        prefs.addressBarPosition = originalPosition
                        @Suppress("DEPRECATION")
                        resources.updateConfiguration(originalConfig, resources.displayMetrics)
                    }
                }
            }
        }
    }

    private fun openMenu(activity: MainActivity, action: Int) {
        onMain { junit.framework.Assert.assertTrue(activity.findViewById<View>(R.id.browser_menu).performClick()) }
        val menu = awaitValue("Browser menu") { panel(R.id.browser_menu_sheet) }
        onMain { junit.framework.Assert.assertTrue(named(menu, activity.getString(action)).performClick()) }
    }

    private fun target(view: View) {
        val size = (48 * view.resources.displayMetrics.density).toInt()
        junit.framework.Assert.assertTrue("Touch target is at least 48dp", view.width >= size && view.height >= size)
    }

    private fun named(root: View, label: String): View =
        descendants(root).first { it.isShown && it.isClickable && it.contentDescription?.toString() == label }

    private fun panel(id: Int): View? = windows().firstNotNullOfOrNull { it.findViewById<View>(id)?.takeIf(View::isShown) }

    private fun dialogText(text: String): TextView? = windows().flatMap { descendants(it) }.filterIsInstance<TextView>()
        .firstOrNull { it.isShown && it.text.toString() == text }

    private fun windows() = WindowInspector.getGlobalWindowViews().asReversed().asSequence()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun screenY(view: View) = IntArray(2).also(view::getLocationOnScreen)[1]

    private fun <T : Any> awaitValue(message: String, read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            onMain(read)?.let { return it }
            SystemClock.sleep(50)
        }
        return checkNotNull(onMain(read)) { message }
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private class PageServer : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${listener.localPort}"
        val page = "$origin/b47g"

        init {
            thread(name = "B47G fixture", isDaemon = true) {
                while (!listener.isClosed) {
                    try {
                        listener.accept().use { connection ->
                            connection.soTimeout = 2_000
                            val request = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                            generateSequence(request::readLine).take(64).takeWhile(String::isNotEmpty).toList()
                            val bytes = "<!doctype html><title>B47G fixture</title><p>orchid</p><p>orchid</p><p>orchid</p>"
                                .toByteArray(Charsets.UTF_8)
                            connection.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII) + bytes)
                        }
                    } catch (_: IOException) {
                        // A speculative connection may close before sending a request.
                    }
                }
            }
        }

        override fun close() = listener.close()
    }
}

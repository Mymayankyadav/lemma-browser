// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.res.Configuration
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
            assertTrue(screenY(field) < screenY(page))
            field.setText("orchid")
        }
        val full = activity.getString(R.string.find_count, 1, 3)
        val status = awaitValue("Accessible match count") {
            descendants(field.parent as View).filterIsInstance<TextView>()
                .firstOrNull { it.contentDescription?.toString() == full }
        }
        onMain {
            assertEquals("1/3", status.text.toString())
            assertEquals(full, status.contentDescription.toString())
            for (id in listOf(R.string.find_previous, R.string.find_next, R.string.page_find_options, R.string.close_find)) {
                target(named(field.parent as View, activity.getString(id)))
            }
            prefs.addressBarPosition = AddressBarPosition.BOTTOM
        }
        awaitValue("Find above bottom chrome") {
            val page = descendants(view).filterIsInstance<GeckoView>().first { it.isShown }
            field.takeIf { screenY(it) >= screenY(page) + page.height }
        }
        onMain { named(field.parent as View, activity.getString(R.string.close_find)).performClick() }
        awaitValue("Find closed") { true.takeIf { activity.findViewById<View>(R.id.find_query) == null } }
    }

    fun testSiteInformationRealOriginAndDisclosure() = withPages { activity, _, server, _ ->
        onMain { assertTrue(activity.findViewById<View>(R.id.browser_site_chip).performClick()) }
        val head = awaitValue("Site information") { dialogText(activity.getString(R.string.b32_siteinfo_title)) }
        val root = head.rootView
        onMain {
            assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.toString() == server.origin })
            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.b32_siteinfo_connection_insecure)
            })
            if (activity.resources.configuration.screenWidthDp > 700) {
                val disclosure = descendants(root).first {
                    it.isShown && it.isClickable && it.contentDescription?.toString()
                        ?.startsWith(activity.getString(R.string.b32_siteinfo_permissions)) == true
                }
                assertTrue(descendants(root).filterIsInstance<android.widget.Switch>().none { it.isShown })
                assertTrue(disclosure.performClick())
            }
        }
        val camera = awaitValue("Camera permission row") {
            descendants(root).filterIsInstance<android.widget.Switch>().firstOrNull {
                it.isShown && it.isEnabled && it.text.toString() == activity.getString(R.string.b32_siteinfo_camera)
            }
        }
        onMain {
            target(camera)
            assertNull(camera.thumbDrawable)
            named(root, activity.getString(R.string.b32_siteinfo_close)).performClick()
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
            named(root, activity.getString(R.string.b43_close))
            assertEquals(6, checks().size)
            for (id in restricted) {
                val box = checks().first { it.text.toString().startsWith(activity.getString(id)) }
                assertFalse(box.isEnabled)
                assertFalse(box.isChecked)
            }
            val label = activity.getString(R.string.library_label_value, activity.getString(R.string.library_time_range),
                activity.getString(R.string.library_last_15_minutes))
            assertTrue(named(root, label).performClick())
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
        onMain { named(root, activity.getString(R.string.b43_close)).performClick() }
    }

    fun testSettingsChoiceDetailBar() = withPages { activity, _, _, prefs ->
        val position = prefs.addressBarPosition
        onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
        val menu = awaitValue("Browser menu") { panel(R.id.browser_menu_sheet) }
        onMain { assertTrue(named(menu, "Settings").performClick()) }
        val settings = awaitValue("Browser settings") {
            windows().flatMap { descendants(it) }.filterIsInstance<BrowserSettingsView>().firstOrNull { it.isShown }
        }
        val title = activity.getString(R.string.b32_settings_address_bar)
        onMain { settings.searchFor(title) }
        val row = awaitValue("Address bar setting") {
            descendants(settings).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == title }
                ?.let { label -> generateSequence(label as View) { it.parent as? View }.firstOrNull { it.isClickable } }
        }
        onMain { assertTrue(row.performClick()) }
        val bar = awaitValue("Settings detail title") {
            windows().flatMap { descendants(it) }.filterIsInstance<TextView>().firstOrNull {
                it.isShown && it.text.toString() == title &&
                    descendants(it.rootView).filterIsInstance<RadioButton>().any { radio -> radio.isShown }
            }
        }
        onMain {
            val root = bar.rootView
            assertTrue(descendants(root).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.b43_browser_settings_title)
            })
            assertTrue(descendants(root).filterIsInstance<RadioButton>().count { it.isShown } >= 2)
            val back = named(root, activity.getString(R.string.b32_settings_back))
            target(back)
            assertTrue(back.performClick())
            assertEquals(position, prefs.addressBarPosition)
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
                            view = ManualTabView.personal(activity, server.page)
                            activity.setContentView(view)
                        }
                        awaitValue("Fixture page loaded") { true.takeIf { activity.title.toString() == "B47G fixture" } }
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
        onMain { assertTrue(activity.findViewById<View>(R.id.browser_menu).performClick()) }
        val menu = awaitValue("Browser menu") { panel(R.id.browser_menu_sheet) }
        onMain { assertTrue(named(menu, activity.getString(action)).performClick()) }
    }

    private fun target(view: View) {
        val size = (48 * view.resources.displayMetrics.density).toInt()
        assertTrue("Touch target is at least 48dp", view.width >= size && view.height >= size)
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

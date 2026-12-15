// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.BookmarkFolder
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.HistoryStore
import org.lemma.browser.shell.library.B33LibraryUi
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** B47H: empty History in both palettes, with the existing error-page day/night fixture retained. */
class B47LibraryFixture : GuardedBrowserFixtureTest() {
    fun testEmptyHistoryDayNightAndLegacy() = verifyEmptyHistoryDayNightAndLegacy()

    private fun verifyEmptyHistoryDayNightAndLegacy() {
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
                                val shownArt = checkNotNull(art)
                                assertNotNull(shownArt.drawable)
                                assertTrue(shownArt.isShown)
                                assertNotNull(root.findViewById<View>(R.id.b47h_empty_card))
                                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, shownArt.importantForAccessibility)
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

    fun testAllErrorPresentationsDayNightAndLegacy() = verifyAllErrorPresentationsDayNightAndLegacy()

    private fun verifyAllErrorPresentationsDayNightAndLegacy() {
        val activity = getActivity()
        val instrumentation = getInstrumentation()
        val saved = Configuration(activity.resources.configuration)
        val cases = listOf(
            "OFFLINE" to R.string.browser_error_offline,
            "DNS" to R.string.browser_error_dns,
            "TIMEOUT" to R.string.b47h_timeout_title,
            "CERTIFICATE" to R.string.browser_error_certificate,
            "RULE" to R.string.browser_error_rule,
            "SAFE_BROWSING" to R.string.browser_error_safe_browsing,
            "CRASHED" to R.string.b47h_crashed_title,
        )
        try {
            for (night in listOf(false, true)) instrumentation.runOnMainSync {
                setNight(activity, saved, night)
                for ((kind, title) in cases) {
                    var actions = 0
                    val page = B47LibraryFixtureBridge.errorPage(activity, kind, true) { actions++ }
                    assertEquals(activity.getString(title), page.findViewById<TextView>(R.id.browser_error_title).text.toString())
                    assertEquals(if (night) 0xFF262624.toInt() else 0xFFFAF9F5.toInt(),
                        (page.background as ColorDrawable).color)
                    val action = page.findViewById<View>(R.id.browser_error_action)
                    val details = page.findViewById<View>(R.id.browser_error_details)
                    assertTrue(details.performClick())
                    assertEquals(View.VISIBLE, page.findViewById<View>(R.id.browser_error_reason).visibility)
                    assertTrue(details.performClick())
                    assertEquals(View.GONE, page.findViewById<View>(R.id.browser_error_reason).visibility)
                    assertTrue(action.performClick())
                    assertEquals(1, actions)
                    val legacy = B47LibraryFixtureBridge.errorPage(activity, kind, false) {}
                    val legacyTitle = if (kind == "TIMEOUT" || kind == "CRASHED") R.string.browser_error_network else title
                    assertEquals(activity.getString(legacyTitle),
                        legacy.findViewById<TextView>(R.id.browser_error_title).text.toString())
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(saved, activity.resources.displayMetrics)
            }
        }
    }

    fun testClearPersonalHistoryKeepsBookmarksAndShowsEmptyState() = verifyClearPersonalHistoryKeepsBookmarksAndShowsEmptyState()

    private fun verifyClearPersonalHistoryKeepsBookmarksAndShowsEmptyState() = withLibraryDatabase { activity, instrumentation, database, store ->
        val address = "https://history-b47.invalid/"
        database.history().visit(HistoryEntry("b47-visit", address, "B47 History", 1L))
        database.history().bookmark(Bookmark(address, "B47 bookmark", 1L))
        var surface: AutoCloseable? = null
        try {
            instrumentation.runOnMainSync { surface = B33LibraryUi.showHistory(activity, store) { error("Opened broad deletion instead of History") } }
            click(instrumentation, activity.getString(R.string.b47h_clear_history))
            click(instrumentation, activity.getString(android.R.string.cancel))
            assertEquals(1, database.history().libraryHistoryPage("", 10, 0).size)
            click(instrumentation, activity.getString(R.string.b47h_clear_history))
            click(instrumentation, activity.getString(R.string.b47h_clear_personal_history))
            awaitText(instrumentation, activity.getString(R.string.b47h_history_empty_title))
            assertEquals(0, database.history().libraryHistoryPage("", 10, 0).size)
            assertEquals(1, database.history().bookmarksInFolder(BookmarkFolder.MOBILE_ID).size)
        } finally {
            instrumentation.runOnMainSync { surface?.close() }
        }
    }

    fun testBookmarkFormSavesInChosenFolderAndEditsInPlace() = withLibraryDatabase { activity, instrumentation, database, store ->
        val address = "https://bookmark-b47.invalid/"
        val folder = BookmarkFolder("b47-folder", "B47 folder", BookmarkFolder.MOBILE_ID)
        database.history().createBookmarkFolder(folder)
        var surface: AutoCloseable? = null
        try {
            instrumentation.runOnMainSync { surface = B47LibraryFixtureBridge.showBookmarks(activity, store, address, "B47 original") }
            awaitText(instrumentation, folder.title)
            click(instrumentation, activity.getString(R.string.library_save_current_page))
            awaitText(instrumentation, activity.getString(R.string.b47h_bookmark_save_instruction))
            click(instrumentation, activity.getString(R.string.library_mobile_bookmarks))
            click(instrumentation, folder.title)
            click(instrumentation, activity.getString(R.string.b47h_bookmark_save_title), buttonOnly = true)
            awaitText(instrumentation, activity.getString(R.string.library_save_current_page))
            val saved = LinkedBlockingQueue<List<Bookmark>>()
            store.bookmarks(folder.id, "", org.lemma.browser.shell.history.BookmarkSort.NEWEST) { saved.add(it.getOrThrow()) }
            val row = checkNotNull(saved.poll(15, TimeUnit.SECONDS)).single()
            assertEquals(address, row.address)
            assertEquals(folder.id, row.folderId)
            click(instrumentation, folder.title)
            click(instrumentation, activity.getString(R.string.library_row_options, row.title))
            click(instrumentation, activity.getString(R.string.library_edit))
            awaitText(instrumentation, activity.getString(R.string.b47h_bookmark_edit_instruction))
            instrumentation.runOnMainSync {
                val root = checkNotNull(root(R.id.library_root))
                val field = descendants(root).filterIsInstance<EditText>().single { it.isShown && it.text.toString() == row.title }
                field.setText("B47 edited")
            }
            click(instrumentation, activity.getString(R.string.b47h_bookmark_save_changes))
            awaitText(instrumentation, activity.getString(R.string.library_all_bookmarks))
            awaitText(instrumentation, "B47 edited")
            store.bookmarks(folder.id, "", org.lemma.browser.shell.history.BookmarkSort.NEWEST) { saved.add(it.getOrThrow()) }
            val edited = checkNotNull(saved.poll(15, TimeUnit.SECONDS)).single()
            assertEquals(row.id, edited.id)
            assertEquals("B47 edited", edited.title)
        } finally {
            instrumentation.runOnMainSync { surface?.close() }
        }
    }

    fun testBookmarkAndReadingEmptyStatesInBothPalettes() = withLibraryDatabase { activity, instrumentation, _, store ->
        val saved = Configuration(activity.resources.configuration)
        var surface: AutoCloseable? = null
        try {
            for (night in listOf(false, true)) {
                instrumentation.runOnMainSync {
                    surface?.close()
                    setNight(activity, saved, night)
                    surface = B47LibraryFixtureBridge.showBookmarks(activity, store, "https://fixture.invalid/", "Fixture")
                }
                awaitText(instrumentation, activity.getString(R.string.library_empty_bookmarks))
                assertArtwork(instrumentation)
                instrumentation.runOnMainSync {
                    surface?.close()
                    surface = B47LibraryFixtureBridge.showReadingList(activity, store)
                }
                awaitText(instrumentation, activity.getString(R.string.library_empty_unread))
                assertArtwork(instrumentation)
            }
        } finally {
            instrumentation.runOnMainSync {
                surface?.close()
                @Suppress("DEPRECATION")
                activity.resources.updateConfiguration(saved, activity.resources.displayMetrics)
            }
        }
    }

    private fun withLibraryDatabase(test: (MainActivity, Instrumentation, HistoryDatabase, HistoryStore) -> Unit) {
        val activity = getActivity()
        val instrumentation = getInstrumentation()
        val preferences = BrowserChromePreferences(activity)
        val oldLook = preferences.v12Look
        val name = "b47h-library-${UUID.randomUUID()}.db"
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java, name).build()
        try {
            instrumentation.runOnMainSync { preferences.v12Look = true }
            test(activity, instrumentation, database, HistoryStore.fromDatabase(database))
        } finally {
            instrumentation.runOnMainSync { preferences.v12Look = oldLook }
            database.close()
            activity.deleteDatabase(name)
        }
    }

    @Suppress("DEPRECATION")
    private fun setNight(activity: MainActivity, saved: Configuration, night: Boolean) {
        val config = Configuration(saved)
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
    }

    private fun root(id: Int): View? = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {
        it.findViewById<View>(id)?.takeIf(View::isShown)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun awaitText(instrumentation: Instrumentation, label: String) = awaitControl(instrumentation, label, false, false)

    private fun click(instrumentation: Instrumentation, label: String, buttonOnly: Boolean = false) =
        awaitControl(instrumentation, label, true, buttonOnly)

    private fun awaitControl(instrumentation: Instrumentation, label: String, click: Boolean, buttonOnly: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var found = false
        while (!found && SystemClock.elapsedRealtime() < deadline) {
            instrumentation.runOnMainSync {
                val control = WindowInspector.getGlobalWindowViews().asReversed().asSequence()
                    .flatMap(::descendants).firstOrNull {
                        it.isShown && (!buttonOnly || it is android.widget.Button) &&
                            ((it as? TextView)?.text?.toString() == label || it.contentDescription?.toString() == label)
                    }
                if (control != null) {
                    if (!click) found = true
                    else {
                        val target = generateSequence(control) { it.parent as? View }.firstOrNull { it.isClickable }
                        found = target?.performClick() == true
                    }
                }
            }
            if (!found) SystemClock.sleep(50)
        }
        assertTrue("Missing control: $label", found)
    }

    private fun assertArtwork(instrumentation: Instrumentation) {
        instrumentation.runOnMainSync {
            val artwork = checkNotNull(root(R.id.b47h_empty_artwork)) as ImageView
            assertNotNull(artwork.drawable)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, artwork.importantForAccessibility)
            assertNotNull(root(R.id.b47h_empty_card))
        }
    }
}

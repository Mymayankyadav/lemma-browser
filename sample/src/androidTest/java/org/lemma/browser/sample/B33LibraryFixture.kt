// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.TargetApi
import android.app.Instrumentation
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.room.Room
import org.lemma.browser.shell.R as ShellR
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.history.HistoryEntry
import org.lemma.browser.shell.history.ReadingListEntry
import org.lemma.browser.shell.library.LibraryPage
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertTrue

/** Exercises accessibility, time-range deletion and bookmark groups through the personal browser. */
@TargetApi(29)
object B33LibraryFixture {
    @JvmStatic
    @Suppress("DEPRECATION")
    fun verify(instrumentation: Instrumentation, activity: MainActivity) {
        val path = File(activity.noBackupFilesDir, "lemma-browsing.db").absolutePath
        val database = Room.databaseBuilder(activity, HistoryDatabase::class.java, path)
            .addMigrations(HistoryDatabase.MIGRATION_1_2, HistoryDatabase.MIGRATION_2_3).build()
        val dao = database.history()
        val suffix = UUID.randomUUID().toString()
        val address = "https://library-fixture.example.invalid/$suffix"
        val now = System.currentTimeMillis()
        val older = HistoryEntry("older-$suffix", "$address/older", "B33 earlier visit", now - 61 * 60_000L)
        val recent = HistoryEntry("recent-$suffix", "$address/recent", "B33 recent visit", now - 20 * 60_000L)
        val original = onMain(instrumentation) { Configuration(activity.resources.configuration) }
        val browser = onMain(instrumentation) { activity.tray }
        val controls = Controls(instrumentation, activity)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                instrumentation.uiAutomation.grantRuntimePermission(activity.packageName, POST_NOTIFICATIONS)
            }
            dao.visit(older)
            dao.visit(recent)
            dao.bookmark(Bookmark(address, BOOKMARK_TITLE, now))
            dao.bookmark(Bookmark("$address/group", GROUP_BOOKMARK_TITLE, now + 1))
            dao.addReadingList(ReadingListEntry(address, READING_TITLE, now, null, null))

            onMain(instrumentation) { browser.openLibrary(LibraryPage.BOOKMARKS) }
            controls.label(ShellR.string.library_mobile_bookmarks)
            controls.assertBar(ShellR.string.history_bookmarks, ShellR.string.history_search_bookmarks, original.fontScale)
            if (original.fontScale == 1f) controls.assertDefaultBarHeight()

            onMain(instrumentation) {
                val large = Configuration(original).apply { fontScale = 2f }
                activity.resources.updateConfiguration(large, activity.resources.displayMetrics)
                browser.openLibrary(LibraryPage.BOOKMARKS)
            }
            controls.assertBar(ShellR.string.history_bookmarks, ShellR.string.history_search_bookmarks, 2f)
            controls.rowOptions(BOOKMARK_TITLE)

            onMain(instrumentation) { browser.openLibrary(LibraryPage.READING_LIST) }
            controls.assertBar(ShellR.string.library_reading_list, ShellR.string.library_reading_search, 2f)
            controls.label(ShellR.string.library_unread)
            controls.label(ShellR.string.library_read)
            controls.rowOptions(READING_TITLE)

            onMain(instrumentation) { browser.openLibrary(LibraryPage.DOWNLOADS) }
            controls.assertBar(ShellR.string.library_downloads, ShellR.string.library_downloads_search, 2f)
            controls.label(activity.getString(ShellR.string.library_label_value,
                activity.getString(ShellR.string.library_download_filter), activity.getString(ShellR.string.library_download_all)))

            controls.click(ShellR.string.library_back)
            controls.click(ShellR.string.page_menu)
            controls.scrollToAndClick(ShellR.string.history_visits)
            controls.assertBar(ShellR.string.history_visits, ShellR.string.history_search_visits, 2f)
            controls.search(ShellR.string.history_search_visits, "B33")
            controls.rowOptions(recent.title)

            controls.click(ShellR.string.library_more_options)
            controls.click(ShellR.string.library_clear_data)
            controls.assertBar(ShellR.string.library_clear_data, ShellR.string.library_data_search, 2f)
            controls.assertAllTimeOnly(ShellR.string.library_cookies_and_sites)
            controls.assertAllTimeOnly(ShellR.string.library_cache)
            controls.click(activity.getString(ShellR.string.library_label_value,
                activity.getString(ShellR.string.library_time_range), activity.getString(ShellR.string.library_last_15_minutes)))
            controls.click(ShellR.string.library_last_hour)
            controls.scrollToAndClick(ShellR.string.library_delete_data)
            controls.label(ShellR.string.library_confirm_clear)
            controls.click(ShellR.string.library_delete_data)
            controls.label(ShellR.string.library_data_deleted)

            val surviving = dao.search(suffix, 20).map { it.id }
            assertEquals(listOf(older.id), surviving)

            onMain(instrumentation) {
                activity.resources.updateConfiguration(original, activity.resources.displayMetrics)
                browser.openLibrary(LibraryPage.BOOKMARKS)
            }
            controls.rowOptions(BOOKMARK_TITLE)
            controls.click(ShellR.string.library_more_options)
            controls.click(ShellR.string.library_select)
            val host = "library-fixture.example.invalid"
            controls.click("$BOOKMARK_TITLE\n$host")
            controls.click("$GROUP_BOOKMARK_TITLE\n$host")
            controls.click(ShellR.string.library_more_options)
            controls.click(ShellR.string.library_open_group)
            val tabCount = activity.resources.getQuantityString(ShellR.plurals.tab_count, 3, 3)
            controls.click(tabCount)
            val group = activity.getString(ShellR.string.library_mobile_bookmarks)
            val actions = activity.getString(ShellR.string.switcher_group_actions, group)
            val members = activity.resources.getQuantityString(ShellR.plurals.tab_count, 2, 2)
            controls.label("$actions, $members")
        } finally {
            onMain(instrumentation) { activity.resources.updateConfiguration(original, activity.resources.displayMetrics) }
            dao.deleteVisitsById(listOf(older.id, recent.id))
            dao.removeBookmark(address)
            dao.removeBookmark("$address/group")
            dao.removeReadingList(address)
            database.close()
        }
    }

    private class Controls(private val instrumentation: Instrumentation, private val activity: MainActivity) {
        fun label(resource: Int) = label(activity.getString(resource))
        fun label(value: String) { await(value) { find { it.isVisibleToUser && it.matches(value) } != null } }
        fun click(resource: Int) = click(activity.getString(resource))
        fun click(value: String) {
            await("Clickable $value") { clickVisible(value) }
        }

        @Suppress("DEPRECATION")
        fun rowOptions(title: String) {
            val description = activity.getString(ShellR.string.library_row_options, title)
            var dimensions: Triple<Int, Int, Int>? = null
            await(description) {
                val control = find {
                    it.isVisibleToUser && it.isClickable && it.contentDescription?.toString() == description
                } ?: return@await false
                try {
                    dimensions = onMain(instrumentation) {
                        // Accessibility node identity includes the window and source view. A screen
                        // replacement or recycled ListView row must not supply another button's size.
                        val button = WindowInspector.getGlobalWindowViews().asSequence()
                            .mapNotNull { it.findViewById<ViewGroup>(ShellR.id.library_root) }
                            .filter { it.isShown && it.hasWindowFocus() }
                            .flatMap(::descendants).filterIsInstance<ImageButton>().firstOrNull { view ->
                                if (!view.isShown || !view.isClickable ||
                                    view.contentDescription?.toString() != description) return@firstOrNull false
                                val node = view.createAccessibilityNodeInfo()
                                try { node == control } finally { node.recycle() }
                            } ?: return@onMain null
                        Triple(button.width, button.height, (48 * button.resources.displayMetrics.density).roundToInt())
                    }
                } finally {
                    control.recycle()
                }
                dimensions != null
            }
            val (width, height, minimum) = checkNotNull(dimensions)
            assertTrue("$description must be at least 48dp (measured ${width}x$height)", width >= minimum && height >= minimum)
        }

        fun assertAllTimeOnly(resource: Int) {
            val label = activity.getString(resource)
            val reason = activity.getString(ShellR.string.library_all_time_only)
            await("Unavailable $label") {
                find { it.isVisibleToUser && it.text?.toString() == "$label\n$reason" }?.let { control ->
                    control.isCheckable && !control.isChecked && !control.isEnabled
                } == true
            }
        }

        fun assertBar(title: Int, search: Int, fontScale: Float) {
            label(title)
            label(ShellR.string.library_back)
            label(search)
            label(ShellR.string.library_more_options)
            val details = onMain(instrumentation) {
                val root = libraryRoot()
                val bar = root.findViewById<ViewGroup>(ShellR.id.library_bar)
                val sizes = bar.children().filterIsInstance<ImageButton>().map { it.width to it.height }.toList()
                val text = bar.children().filterIsInstance<TextView>().single()
                val clipped = descendants(root).filterIsInstance<TextView>().filter { view ->
                    view.isShown && view.width > 0 && view.height > 0 && view !is EditText && view.text.isNotBlank()
                }.any { view ->
                    val layout = view.layout ?: return@any true
                    layout.height > view.height - view.compoundPaddingTop - view.compoundPaddingBottom ||
                        (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }
                }
                val target = (48 * bar.resources.displayMetrics.density).roundToInt()
                val expectedSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20f, bar.resources.displayMetrics)
                BarDetails(sizes, target, root.resources.configuration.fontScale, text.textSize, expectedSize, clipped)
            }
            assertEquals(3, details.targets.size)
            assertTrue("All three icon targets must be at least 48dp", details.targets.all { (w, h) ->
                w >= details.minimumTarget && h >= details.minimumTarget
            })
            assertEquals(fontScale, details.fontScale, 0.01f)
            assertEquals(details.expectedTitleSize, details.titleSize, 0.5f)
            assertFalse("Visible labels must fit at font scale $fontScale", details.clipped)
        }

        fun assertDefaultBarHeight() {
            val (actual, expected) = onMain(instrumentation) {
                val bar = libraryRoot().findViewById<ViewGroup>(ShellR.id.library_bar)
                bar.height to (56 * bar.resources.displayMetrics.density).roundToInt()
            }
            assertEquals(expected, actual)
        }

        fun search(resource: Int, query: String) {
            click(resource)
            val target = activity.getString(resource)
            await("Search editor") {
                val editor = find { it.className == EditText::class.java.name && it.hintText?.toString() == target }
                editor?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
                }) == true
            }
            onMain(instrumentation) {
                val editor = libraryRoot().children().filterIsInstance<EditText>().single()
                activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(editor.windowToken, 0)
            }
        }

        fun scrollToAndClick(resource: Int) {
            val value = activity.getString(resource)
            await("Clickable $value after scrolling") {
                if (clickVisible(value)) true else {
                    find { it.isVisibleToUser && it.isScrollable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    false
                }
            }
        }

        private fun clickVisible(value: String): Boolean {
            var candidate = find { it.isVisibleToUser && it.isEnabled && it.matches(value) }
            while (candidate != null && !candidate.isClickable) candidate = candidate.parent
            return candidate?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }

        private fun find(matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
            val pending = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                if (matches(node)) return node
                for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
            }
            return null
        }

        private fun libraryRoot(): ViewGroup = WindowInspector.getGlobalWindowViews().asReversed()
            .firstNotNullOf { it.findViewById<ViewGroup>(ShellR.id.library_root)?.takeIf { root -> root.isShown } }

        private fun ViewGroup.children() = (0 until childCount).asSequence().map(::getChildAt)

        private fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (child in view.children()) yieldAll(descendants(child))
        }

        private fun AccessibilityNodeInfo.matches(label: String): Boolean =
            text?.toString() == label || contentDescription?.toString() == label

        private fun await(description: String, ready: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            do {
                if (ready()) return
                SystemClock.sleep(75)
            } while (SystemClock.elapsedRealtime() < deadline)
            throw AssertionError("Missing library control: $description")
        }
    }

    private data class BarDetails(
        val targets: List<Pair<Int, Int>>,
        val minimumTarget: Int,
        val fontScale: Float,
        val titleSize: Float,
        val expectedTitleSize: Float,
        val clipped: Boolean,
    )

    private fun <T> onMain(instrumentation: Instrumentation, operation: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(operation) }
        return checkNotNull(result).getOrThrow()
    }

    private const val BOOKMARK_TITLE = "B33 fixture bookmark"
    private const val GROUP_BOOKMARK_TITLE = "B33 second fixture bookmark"
    private const val READING_TITLE = "B33 fixture reading list item"
}

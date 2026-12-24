// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.app.NotificationManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.util.Base64
import android.util.TypedValue
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.Button
import android.widget.TextView
import androidx.room.Room
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNotNull
import junit.framework.Assert.assertSame
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.R
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.PrivateTabLockView
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.tabs.TabDatabase
import org.lemma.browser.shell.newtab.NewTabHooks
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.newtab.NewTabReadingList
import org.lemma.browser.shell.newtab.NewTabShortcutMode
import org.mozilla.geckoview.GeckoView
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger

/** Real gestures and real Gecko documents. No page script is injected by the fixture. */
object B29TabFixtures {
    @JvmStatic fun closingBackgroundMediaStopsItDuringUndo(activity: MainActivity, instrumentation: Instrumentation) = FixturePages().use { pages ->
        val notifications = activity.getSystemService(NotificationManager::class.java)
        fun hasMediaControls() = notifications.activeNotifications.any {
            it.notification.channelId == "lemma_browser_media"
        }
        navigate(activity, instrumentation, pages.origin + "/media")
        awaitTitle(activity, instrumentation, "Fixture browser media")
        clickLabel(instrumentation, "Play fixture audio")
        awaitTitle(activity, instrumentation, "Fixture audio playing")
        awaitCondition(::hasMediaControls)
        val liveSession = onUi(instrumentation) { gecko(activity).session }
        assertNotNull(liveSession)

        showSwitcher(activity, instrumentation)
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_add).performClick() }
        navigate(activity, instrumentation, CATALOGUE)
        awaitTitle(activity, instrumentation, "Lemma browser fixture")
        assertTrue("An open background tab lost its B9 media controls", hasMediaControls())
        showSwitcher(activity, instrumentation)
        closeFirstCard(activity, instrumentation)
        awaitCondition { !hasMediaControls() }
        assertTrue("Media was only removed when the Undo window expired", onUi(instrumentation) {
            activity.findViewById<View>(R.id.tab_switcher_undo).isShown
        })
        onUi(instrumentation) {
            activity.findViewById<View>(R.id.tab_switcher_undo).performClick()
            tabCards(activity).first().performClick()
        }
        awaitTitle(activity, instrumentation, "Fixture audio paused")
        assertSame("Stopping closed-tab playback replaced its live Gecko document", liveSession,
            onUi(instrumentation) { gecko(activity).session })
        assertFalse("Undo resumed audio without the owner", hasMediaControls())
        clickLabel(instrumentation, "Play fixture audio")
        awaitTitle(activity, instrumentation, "Fixture audio playing")
        awaitCondition(::hasMediaControls)
    }

    @JvmStatic fun navigationStartsBeforeOptionalIconSetupCompletes(activity: MainActivity, instrumentation: Instrumentation) {
        FixturePages().use { pages ->
            var replacement: ManualTabView? = null
            try {
                onUi(instrumentation) {
                    views(activity.window.decorView).filterIsInstance<ManualTabView>().single().close()
                    val view = ManualTabView.personal(activity, CATALOGUE)
                    replacement = view
                    activity.setContentView(view)
                    // Extension completion is posted to the looper, so the normal session must
                    // already be available during this same UI turn.
                    assertTrue("Tab presentation held the foreground session at startup",
                        gecko(activity).session?.isOpen == true)
                    view.openOmnibox()
                    activity.findViewById<EditText>(R.id.browser_address).apply {
                        setText(pages.origin + "/second?queued=synthetic")
                        onEditorAction(EditorInfo.IME_ACTION_GO)
                    }
                }
                awaitTitle(activity, instrumentation, "B29 second page")
                assertEquals(pages.origin + "/second?queued=synthetic", editingAddress(activity, instrumentation))
            } finally { onUi(instrumentation) { replacement?.close() } }
        }
    }

    @JvmStatic fun emptyGroupClosesWithUndoAndLargeBadgeDoesNotClip(activity: MainActivity, instrumentation: Instrumentation) {
        showSwitcher(activity, instrumentation)
        val group = onUi(instrumentation) {
            val view = views(activity.window.decorView).filterIsInstance<ManualTabView>().single()
            checkNotNull(view.tabGroups).create("Empty Claude fixture", TabGroupColour.PURPLE, "claude")
        }
        awaitView(activity, instrumentation, R.id.tab_switcher_group_badge)
        val badge = onUi(instrumentation) {
            activity.findViewById<TextView>(R.id.tab_switcher_group_badge).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize * 2f)
                requestLayout()
            }
        }
        awaitCondition { onUi(instrumentation) {
            val text = badge.layout
            text != null && badge.height >= text.height + badge.compoundPaddingTop + badge.compoundPaddingBottom
        } }
        onUi(instrumentation) {
            views(activity.window.decorView).single { it.id == R.id.tab_switcher_group && it.tag == group.id }.performClick()
        }
        clickLabel(instrumentation, "Close group")
        awaitCondition { onUi(instrumentation) {
            views(activity.window.decorView).none { it.id == R.id.tab_switcher_group && it.tag == group.id }
        } }
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_undo).performClick() }
        awaitCondition { onUi(instrumentation) {
            views(activity.window.decorView).any { it.id == R.id.tab_switcher_group && it.tag == group.id }
        } }
        assertEquals("Closing an empty group changed the open tabs", 1, onUi(instrumentation) { tabCards(activity).size })
    }

    @JvmStatic fun privateLockLabelsAndLargeText(activity: MainActivity, instrumentation: Instrumentation) {
        val previous = onUi(instrumentation) {
            activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        }
        var unlocks = 0
        var personal = 0
        val screen = onUi(instrumentation) {
            val large = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply { fontScale = 2f })
            PrivateTabLockView(large, { unlocks++ }, { personal++ }).also(activity::setContentView)
        }
        try {
            awaitCondition { onUi(instrumentation) {
                screen.findViewById<View>(R.id.private_tab_lock_unlock).height >= 48 * screen.resources.displayMetrics.density
            } }
            onUi(instrumentation) {
                val minimum = 48 * screen.resources.displayMetrics.density
                val heading = screen.findViewById<TextView>(R.id.private_tab_lock_heading)
                assertEquals("Private tabs are locked", heading.text.toString())
                val unlock = screen.findViewById<Button>(R.id.private_tab_lock_unlock)
                val leave = screen.findViewById<Button>(R.id.private_tab_lock_personal)
                assertEquals("Unlock Private tabs", unlock.text.toString())
                assertEquals("Personal tabs", leave.text.toString())
                listOf(unlock, leave).forEach {
                    assertTrue(it.isEnabled)
                    assertTrue("Small lock-screen touch target", it.width + 1 >= minimum && it.height + 1 >= minimum)
                }
                views(screen).filterIsInstance<TextView>().forEach { text ->
                    val layout = checkNotNull(text.layout)
                    assertTrue("Clipped lock-screen text at 200%", text.height >= layout.height +
                        text.compoundPaddingTop + text.compoundPaddingBottom)
                    for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
                }
                unlock.performClick()
                leave.performClick()
                assertEquals(1, unlocks)
                assertEquals(1, personal)
                screen.showLocked(null, authenticating = true, failed = false)
                assertFalse("An active authentication still offered another attempt", unlock.isEnabled)
                assertEquals("Unlocking Private tabs…", unlock.text.toString())
                screen.showLocked(null, authenticating = false, failed = true)
                assertTrue(unlock.isEnabled)
                assertEquals("Authentication didn’t complete. Try again.",
                    screen.findViewById<TextView>(R.id.private_tab_lock_message).text.toString())
            }
        } finally { onUi(instrumentation) { activity.setContentView(previous) } }
    }

    @JvmStatic fun recentQueryRestoresWithoutPersistingQuery(activity: MainActivity, instrumentation: Instrumentation) {
        FixturePages().use { pages ->
            val address = pages.origin + "/second?synthetic=b29-live-secret#chapter"
            navigate(activity, instrumentation, address)
            awaitTitle(activity, instrumentation, "B29 second page")
            showSwitcher(activity, instrumentation)
            closeFirstCard(activity, instrumentation)
            awaitUndoExpired(activity, instrumentation)
            val db = Room.databaseBuilder(activity, TabDatabase::class.java,
                File(activity.noBackupFilesDir, "manual-personal-tabs.db").absolutePath)
                .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
            try {
                assertFalse("Recently closed persisted a live query", db.snapshot().recent().single().payload
                    .contains("b29-live-secret"))
            } finally { db.close() }
            restoreRecent(activity, instrumentation)
            onUi(instrumentation) { tabCards(activity).single().performClick() }
            awaitTitle(activity, instrumentation, "B29 second page")
            assertEquals("Same-process Recent discarded the query or fragment", address,
                editingAddress(activity, instrumentation))
        }
    }

    @JvmStatic fun recentRestorePreservesUsedReplacement(activity: MainActivity, instrumentation: Instrumentation) {
        FixturePages().use { pages ->
            navigate(activity, instrumentation, pages.origin + "/first")
            awaitTitle(activity, instrumentation, "B29 first page")
            assertEquals("The hidden tray requested a favicon", 0, pages.iconRequests.get())
            showSwitcher(activity, instrumentation)
            val original = onUi(instrumentation) { tabCards(activity).single().tag }
            closeFirstCard(activity, instrumentation)
            val replacement = onUi(instrumentation) { tabCards(activity).single().tag }
            onUi(instrumentation) { tabCards(activity).single().performClick() }
            awaitTitle(activity, instrumentation, "Lemma browser fixture")
            navigate(activity, instrumentation, pages.origin + "/second?replacement=synthetic")
            awaitTitle(activity, instrumentation, "B29 second page")
            val session = onUi(instrumentation) { checkNotNull(gecko(activity).session) }
            onUi(instrumentation) { session.goBack() }
            awaitTitle(activity, instrumentation, "Lemma browser fixture")
            showSwitcher(activity, instrumentation)
            awaitUndoExpired(activity, instrumentation)
            restoreRecent(activity, instrumentation)
            assertEquals(setOf(original, replacement), onUi(instrumentation) { tabCards(activity).map { it.tag }.toSet() })
            onUi(instrumentation) { tabCards(activity).single { it.tag == replacement }.performClick() }
            assertSame("Recent restore destroyed the used replacement session", session,
                onUi(instrumentation) { gecko(activity).session })
            onUi(instrumentation) { session.goForward() }
            awaitTitle(activity, instrumentation, "B29 second page")
        }
    }

    @JvmStatic fun declaredFaviconUsesLiveDocument(activity: MainActivity, instrumentation: Instrumentation) {
        FixturePages().use { pages ->
            navigate(activity, instrumentation, pages.origin + "/first")
            awaitTitle(activity, instrumentation, "B29 first page")
            showSwitcher(activity, instrumentation)
            awaitCondition {
                onUi(instrumentation) {
                    val icon = views(activity.window.decorView).firstOrNull { it.id == R.id.tab_switcher_favicon }
                        ?.let(::views)?.filterIsInstance<ImageView>()?.firstOrNull()?.drawable as? BitmapDrawable
                    icon?.bitmap?.getPixel(0, 0) == Color.rgb(18, 171, 52)
                }
            }
            assertEquals("Favicon discovery replayed the document GET", 1, pages.firstRequests.get())
            assertTrue("The declared favicon resource was never requested", pages.iconRequests.get() > 0)
        }
    }

    @JvmStatic fun swipeCloseAndUndo(activity: MainActivity, instrumentation: Instrumentation) {
        FixturePages().use { pages ->
            navigate(activity, instrumentation, pages.origin + "/first")
            awaitTitle(activity, instrumentation, "B29 first page")
            clickLabel(instrumentation, "Open second B29 page")
            awaitTitle(activity, instrumentation, "B29 second page")
            clickLabel(instrumentation, "Remember B29 position")
            awaitLabel(instrumentation, "B29 marker kept at 900")
            val liveSession = onUi(instrumentation) { gecko(activity).session }
            assertNotNull(liveSession)

            showSwitcher(activity, instrumentation)
            assertHeaderAccessibility(activity, instrumentation)
            val card = onUi(instrumentation) { views(activity.window.decorView).first { it.id == R.id.tab_switcher_tab } }
            swipeCard(card, instrumentation)
            awaitView(activity, instrumentation, R.id.tab_switcher_undo)
            onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_undo).performClick() }
            // Undo may leave the switcher visible so the owner can choose where to continue.
            onUi(instrumentation) {
                views(activity.window.decorView).firstOrNull { it.id == R.id.tab_switcher_tab && it.isShown }
                    ?.performClick()
            }
            awaitLabel(instrumentation, "B29 marker kept at 900")
            assertSame("Undo replaced the Gecko session and lost its history/scroll", liveSession,
                onUi(instrumentation) { gecko(activity).session })
            onUi(instrumentation) { checkNotNull(liveSession).goBack() }
            awaitTitle(activity, instrumentation, "B29 first page")
        }
    }

    @JvmStatic fun createGroup(activity: MainActivity, instrumentation: Instrumentation) {
        createGroup(activity, instrumentation, pinTabs = false)
    }

    @JvmStatic fun pinnedGroupAppearsInGridAndList(activity: MainActivity, instrumentation: Instrumentation) {
        val pins = createGroup(activity, instrumentation, pinTabs = true)
        fun verifyGroup() = onUi(instrumentation) {
            val items = views(activity.window.decorView).filter { it.isShown &&
                (it.id == R.id.tab_switcher_tab || it.id == R.id.tab_switcher_group) }
            assertEquals(pins, items.take(2).map(View::getTag))
            assertTrue(items.take(2).all { it.contentDescription?.contains("Pinned") == true })
            assertEquals(3, items.size)
            assertEquals(R.id.tab_switcher_group, items.last().id)
            assertTrue(items.last().contentDescription.toString().contains("$GROUP_NAME, group actions, 2 tabs"))
        }
        verifyGroup()
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_overflow).performClick() }
        clickLabel(instrumentation, "Show as list")
        verifyGroup()
    }

    @JvmStatic fun v12SearchSections(activity: MainActivity, instrumentation: Instrumentation) {
        showSwitcher(activity, instrumentation)
        val pinned = onUi(instrumentation) {
            tabCards(activity).single().also { assertTrue(it.performLongClick()) }.tag
        }
        clickLabel(instrumentation, "Pin")
        onUi(instrumentation) {
            assertTrue(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
        }
        navigate(activity, instrumentation, CATALOGUE)
        awaitTitle(activity, instrumentation, "Lemma browser fixture")
        showSwitcher(activity, instrumentation)
        onUi(instrumentation) {
            assertTrue(activity.findViewById<View>(R.id.tab_switcher_search).performClick())
            val field = activity.findViewById<EditText>(R.id.tab_switcher_search_input)
            field.setText("Lemma browser fixture")
            val tray = activity.findViewById<View>(R.id.tab_switcher)
            PersonalTabsFixture.assertVisibleText(tray, activity.getString(R.string.switcher_pinned))
            PersonalTabsFixture.assertVisibleText(tray, activity.getString(R.string.b47f_matching_tabs, 1))
            assertEquals(2, tabCards(activity).size)
            assertEquals(pinned, tabCards(activity).first().tag)
            assertTrue(tabCards(activity).first().contentDescription.toString().contains("Pinned"))
            assertTrue(activity.findViewById<View>(R.id.b47f_recently_closed) == null)
            field.setText("b47-no-such-tab")
            assertTrue(tabCards(activity).isEmpty())
            PersonalTabsFixture.assertVisibleText(tray, activity.getString(R.string.b47f_matching_tabs, 0))
            assertTrue(activity.findViewById<View>(R.id.b47f_recently_closed) == null)
        }
    }

    /** Walk 15: inspect the new tab itself, independently of the Companion/omnibox entry. */
    @JvmStatic fun v12NewTabView(activity: MainActivity, instrumentation: Instrumentation) {
        val mode = NewTabPreferences.shortcutMode(activity)
        var readingOpened = 0
        try {
            onUi(instrumentation) {
                NewTabPreferences.setShortcutMode(activity, NewTabShortcutMode.MY_SHORTCUTS)
                activity.tray.setNewTabHooks(NewTabHooks(readingList = NewTabReadingList({ 2 }) { readingOpened++ }))
            }
            showSwitcher(activity, instrumentation)
            onUi(instrumentation) { assertTrue(activity.findViewById<View>(R.id.tab_switcher_add).performClick()) }
            instrumentation.waitForIdleSync()
            onUi(instrumentation) { assertTrue(activity.tray.onBackPressed()) }
            awaitView(activity, instrumentation, R.id.new_tab_search)
            if (activity.resources.configuration.screenWidthDp >= 600) {
                awaitView(activity, instrumentation, R.id.b47f_recent_pages)
                onUi(instrumentation) {
                    val section = activity.findViewById<View>(R.id.b47f_recent_pages)
                    PersonalTabsFixture.assertVisibleText(section, activity.getString(R.string.b47f_recent_pages))
                    assertTrue("Wide Recent pages has no real navigation rows",
                        views(section).any { it.isClickable && !it.contentDescription.isNullOrBlank() })
                }
            }
            onUi(instrumentation) {
                val page = activity.findViewById<View>(R.id.new_tab_layout)
                val wide = activity.resources.configuration.screenWidthDp >= 600
                val search = page.findViewById<TextView>(R.id.new_tab_search)
                val expectedSearch = if (wide) R.string.b47f_wide_search else R.string.new_tab_search_hint
                assertEquals(activity.getString(expectedSearch), search.text.toString())
                val dp = activity.resources.displayMetrics.density
                assertTrue("Search target is too small", search.height + 1 >= 48 * dp)
                assertTrue("Search field exceeds the frame width", (search.parent as View).width <=
                    (if (wide) 536 else 300) * dp + 1 || activity.resources.configuration.fontScale > 1.3f)
                PersonalTabsFixture.assertVisibleText(page, activity.getString(
                    if (wide) R.string.b47f_personal_space else R.string.new_tab_wordmark))
                assertTrue(page.findViewById<View>(R.id.new_tab_shortcuts).isShown)
                assertTrue(page.findViewById<View>(R.id.b46_new_tab_shortcut_mode).isShown)
                val continueSection = page.findViewById<View>(R.id.new_tab_continue)
                PersonalTabsFixture.assertVisibleText(continueSection, activity.getString(R.string.new_tab_continue_heading))
                val reading = views(continueSection).single {
                    it.isClickable && it.contentDescription?.toString()?.startsWith(
                        activity.getString(R.string.new_tab_reading_list)) == true
                }
                assertTrue("Continue reading is not actionable", reading.performClick())
                assertEquals(1, readingOpened)
                assertTrue(search.performClick())
                assertTrue(activity.findViewById<EditText>(R.id.browser_address).isShown)
            }
        } finally {
            onUi(instrumentation) { NewTabPreferences.setShortcutMode(activity, mode) }
        }
    }

    /** Walk 40: a current Gecko thumbnail, not a placeholder or a stale pre-return bitmap. */
    @JvmStatic fun v12ThumbnailAfterAppReturn(activity: MainActivity, instrumentation: Instrumentation) =
        FixturePages().use { pages ->
            navigate(activity, instrumentation, pages.origin + "/preview-before")
            awaitTitle(activity, instrumentation, "B47 preview before")
            showSwitcher(activity, instrumentation)
            awaitCondition { onUi(instrumentation) { thumbnailMatches(activity, Color.rgb(22, 122, 81)) } }
            onUi(instrumentation) { assertTrue(tabCards(activity).single().performClick()) }

            navigate(activity, instrumentation, pages.origin + "/preview-after")
            awaitTitle(activity, instrumentation, "B47 preview after")
            awaitCondition { onUi(instrumentation) { activity.hasWindowFocus() } }
            onUi(instrumentation) { activity.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            awaitCondition {
                onUi(instrumentation) { !activity.hasWindowFocus() } &&
                    instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
            }
            // Return from a real different application, as in the walk. Input is sent by UiAutomation.
            instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK").use { }
            awaitCondition { onUi(instrumentation) { activity.hasWindowFocus() } }
            awaitTitle(activity, instrumentation, "B47 preview after")
            showSwitcher(activity, instrumentation)
            awaitCondition { onUi(instrumentation) { thumbnailMatches(activity, Color.rgb(178, 76, 48)) } }
            onUi(instrumentation) {
                assertFalse("The old document remained in the switcher", thumbnailMatches(activity, Color.rgb(22, 122, 81)))
            }
        }

    private fun thumbnailMatches(activity: MainActivity, expected: Int): Boolean {
        val preview = activity.findViewById<ImageView>(R.id.b47f_tab_preview) ?: return false
        val frame = (preview.drawable as? BitmapDrawable)?.bitmap ?: return false
        if (!preview.isShown || frame.isRecycled || frame.width == 0 || frame.height == 0) return false
        var matching = 0
        for (y in 1..8) for (x in 1..8) {
            val pixel = frame.getPixel(x * (frame.width - 1) / 9, y * (frame.height - 1) / 9)
            if (Color.alpha(pixel) == 255 &&
                kotlin.math.abs(Color.red(pixel) - Color.red(expected)) <= 12 &&
                kotlin.math.abs(Color.green(pixel) - Color.green(expected)) <= 12 &&
                kotlin.math.abs(Color.blue(pixel) - Color.blue(expected)) <= 12) matching++
        }
        return matching >= 48
    }

    private fun createGroup(activity: MainActivity, instrumentation: Instrumentation, pinTabs: Boolean): List<Any> {
        showSwitcher(activity, instrumentation)
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_add).performClick() }
        navigate(activity, instrumentation, CATALOGUE)
        awaitTitle(activity, instrumentation, "Lemma browser fixture")
        showSwitcher(activity, instrumentation)
        val ids = onUi(instrumentation) { tabCards(activity).map { checkNotNull(it.tag) } }
        assertEquals("The fixture needs two actual tabs", 2, ids.size)
        fun menu(id: Any) = onUi(instrumentation) {
            assertTrue(tabCards(activity).single { it.tag == id }.performLongClick())
        }
        if (pinTabs) ids.forEach { id ->
            menu(id)
            clickLabel(instrumentation, "Pin")
        }
        menu(ids.first())
        clickLabel(instrumentation, "Add to group")
        awaitView(activity, instrumentation, R.id.tab_switcher_group_name)
        onUi(instrumentation) { activity.findViewById<EditText>(R.id.tab_switcher_group_name)?.setText(GROUP_NAME) }
        // Dialog windows do not belong to Activity.findViewById; use the accessibility set-text action.
        setText(instrumentation, "Group name", GROUP_NAME)
        clickLabel(instrumentation, "Create group")
        awaitGroup(activity, instrumentation)
        menu(ids.last())
        clickLabel(instrumentation, "Add to group")
        clickLabel(instrumentation, GROUP_NAME)
        assertStoredGroup(activity, instrumentation)
        return ids
    }

    @JvmStatic fun assertRestoredGroup(activity: MainActivity, instrumentation: Instrumentation) {
        showSwitcher(activity, instrumentation)
        awaitGroup(activity, instrumentation)
        assertStoredGroup(activity, instrumentation)
        assertHeaderAccessibility(activity, instrumentation)
    }

    private fun assertStoredGroup(activity: MainActivity, instrumentation: Instrumentation) {
        instrumentation.waitForIdleSync()
        val db = Room.databaseBuilder(activity, TabDatabase::class.java,
            File(activity.noBackupFilesDir, "manual-personal-tabs.db").absolutePath)
            .addMigrations(TabDatabase.MIGRATION_1_2, TabDatabase.MIGRATION_2_3, TabDatabase.MIGRATION_3_4).build()
        try {
            val group = db.snapshot().groups().single { it.name == GROUP_NAME }
            val cursor = db.openHelper.readableDatabase.query(
                "SELECT COUNT(*) FROM tab_details WHERE groupId = ?", arrayOf(group.id),
            )
            cursor.use {
                assertTrue(it.moveToFirst())
                assertEquals("Both tabs must belong to the persisted group", 2, it.getInt(0))
            }
            assertEquals(2, db.snapshot().tabs().size)
        } finally { db.close() }
    }

    private fun awaitGroup(activity: MainActivity, instrumentation: Instrumentation) = awaitCondition {
        onUi(instrumentation) {
            views(activity.window.decorView).any {
                it.id == R.id.tab_switcher_group && it.isShown && it.contentDescription?.contains(GROUP_NAME) == true
            }
        }
    }

    private fun assertHeaderAccessibility(activity: MainActivity, instrumentation: Instrumentation) {
        onUi(instrumentation) {
            val minimum = 48 * activity.resources.displayMetrics.density
            listOf(R.id.tab_switcher_personal, R.id.tab_switcher_private, R.id.tab_switcher_search,
                R.id.tab_switcher_add, R.id.tab_switcher_overflow).forEach { id ->
                val view = activity.findViewById<View>(id)
                assertNotNull("Missing switcher control $id", view)
                assertTrue("Missing TalkBack label on $id", !view.contentDescription.isNullOrBlank())
                assertTrue("Small touch width on $id", view.width + 1 >= minimum)
                assertTrue("Small touch height on $id", view.height + 1 >= minimum)
            }
            assertTrue("Personal must expose its selected state",
                activity.findViewById<View>(R.id.tab_switcher_personal).isSelected)
            assertFalse("Private must expose its unselected state",
                activity.findViewById<View>(R.id.tab_switcher_private).isSelected)
        }
    }

    private fun showSwitcher(activity: MainActivity, instrumentation: Instrumentation) {
        onUi(instrumentation) {
            if (activity.findViewById<View>(R.id.tab_switcher)?.isShown != true) {
                activity.findViewById<View>(R.id.browser_tabs).performClick()
            }
        }
        awaitView(activity, instrumentation, R.id.tab_switcher)
    }

    private fun tabCards(activity: MainActivity): List<View> = views(activity.window.decorView)
        .filter { it.id == R.id.tab_switcher_tab && it.isShown }

    private fun closeFirstCard(activity: MainActivity, instrumentation: Instrumentation) {
        onUi(instrumentation) {
            views(activity.window.decorView).first { it.id == R.id.tab_switcher_close_tab && it.isShown }.performClick()
        }
        awaitView(activity, instrumentation, R.id.tab_switcher_undo)
    }

    private fun awaitUndoExpired(activity: MainActivity, instrumentation: Instrumentation) = awaitCondition {
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_undo)?.isShown != true }
    }

    private fun restoreRecent(activity: MainActivity, instrumentation: Instrumentation) {
        onUi(instrumentation) { activity.findViewById<View>(R.id.tab_switcher_overflow).performClick() }
        clickLabel(instrumentation, "Recently closed")
        clickLabel(instrumentation, "Restore")
        instrumentation.waitForIdleSync()
    }

    private fun navigate(activity: MainActivity, instrumentation: Instrumentation, address: String) {
        onUi(instrumentation) {
            views(activity.window.decorView).filterIsInstance<ManualTabView>().single().openOmnibox()
            activity.findViewById<EditText>(R.id.browser_address).apply {
                setText(address)
                onEditorAction(EditorInfo.IME_ACTION_GO)
            }
        }
    }

    private fun editingAddress(activity: MainActivity, instrumentation: Instrumentation): String = onUi(instrumentation) {
        val shell = views(activity.window.decorView).filterIsInstance<ManualTabView>().single()
        shell.openOmnibox()
        val address = activity.findViewById<EditText>(R.id.browser_address).text.toString()
        shell.handleBack()
        address
    }

    private fun gecko(activity: MainActivity): GeckoView =
        views(activity.window.decorView).filterIsInstance<GeckoView>().first { it.isShown }

    private fun swipeCard(card: View, instrumentation: Instrumentation) {
        val rect = onUi(instrumentation) {
            val point = IntArray(2)
            card.getLocationOnScreen(point)
            floatArrayOf(point[0] + card.width * 0.15f, point[0] + card.width * 0.90f,
                point[1] + card.height * 0.45f)
        }
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                rect[0] + (rect[1] - rect[0]) * fraction, rect[2], 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..10) {
            SystemClock.sleep(12)
            send(MotionEvent.ACTION_MOVE, step / 10f)
        }
        send(MotionEvent.ACTION_UP, 1f)
        instrumentation.waitForIdleSync()
    }

    private fun awaitTitle(activity: MainActivity, instrumentation: Instrumentation, expected: String) =
        awaitCondition { onUi(instrumentation) { activity.title.toString() == expected } }

    private fun awaitView(activity: MainActivity, instrumentation: Instrumentation, id: Int) = awaitCondition {
        onUi(instrumentation) { activity.findViewById<View>(id)?.isShown == true } ||
            (id == R.id.tab_switcher_group_name && nodes(instrumentation).any { matches(it, "Group name") && it.isEditable })
    }

    private fun awaitLabel(instrumentation: Instrumentation, label: String) = awaitCondition {
        nodes(instrumentation).any { matches(it, label) }
    }

    private fun clickLabel(instrumentation: Instrumentation, label: String) {
        awaitCondition {
            val node = nodes(instrumentation).firstOrNull { matches(it, label) } ?: return@awaitCondition false
            var current: AccessibilityNodeInfo? = node
            repeat(4) {
                if (current?.isClickable == true && current?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    return@awaitCondition true
                }
                current = current?.parent
            }
            false
        }
        instrumentation.waitForIdleSync()
    }

    private fun setText(instrumentation: Instrumentation, label: String, value: String) {
        awaitCondition {
            nodes(instrumentation).firstOrNull { matches(it, label) && it.isEditable }?.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                android.os.Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                },
            ) == true
        }
    }

    private fun matches(node: AccessibilityNodeInfo, label: String) = node.isVisibleToUser &&
        (node.text?.toString()?.equals(label, ignoreCase = true) == true || node.contentDescription?.toString() == label)

    private fun nodes(instrumentation: Instrumentation): List<AccessibilityNodeInfo> {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        val queue = java.util.ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty() && result.size < 512) {
            val node = queue.removeFirst()
            result.add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(queue::addLast)
        }
        return result
    }

    private fun views(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) addAll(views(view.getChildAt(index)))
    }

    private fun <T> onUi(instrumentation: Instrumentation, block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    private fun awaitCondition(predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        do {
            if (predicate()) return
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertTrue("B29 device condition did not become true", predicate())
    }

    private class FixturePages : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${listener.localPort}"
        val firstRequests = AtomicInteger()
        val iconRequests = AtomicInteger()
        @Volatile private var closed = false
        private val server = Thread({
            while (!closed) {
                val connection = try { listener.accept() } catch (_: java.io.IOException) { break }
                try { connection.use { socket ->
                    socket.soTimeout = 5_000
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine()?.split(' ')?.getOrNull(1)?.substringBefore('?')
                    while (true) if (reader.readLine().isNullOrEmpty()) break
                    if (path == "/first") firstRequests.incrementAndGet()
                    val icon = path == "/icons/declared.png"
                    if (icon) iconRequests.incrementAndGet()
                    val html = when (path) {
                        "/first" -> FIRST
                        "/second" -> SECOND
                        "/media" -> MEDIA
                        "/preview-before" -> PREVIEW_BEFORE
                        "/preview-after" -> PREVIEW_AFTER
                        else -> null
                    }
                    val body = if (icon) Base64.decode(ICON_PNG, Base64.DEFAULT)
                        else html.orEmpty().toByteArray(StandardCharsets.UTF_8)
                    val type = if (icon) "image/png" else "text/html; charset=utf-8"
                    val status = if (icon || html != null) "200 OK" else "404 Not Found"
                    val header = "HTTP/1.1 $status\r\nContent-Type: $type\r\n" +
                        "Cache-Control: no-store\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().apply { write(header.toByteArray()); write(body); flush() }
                } } catch (_: java.io.IOException) { /* A canceled favicon request can close its socket. */ }
            }
        }, "B29-synthetic-documents").apply { isDaemon = true; start() }

        override fun close() { closed = true; listener.close(); server.join(1_000) }
    }

    private const val PREVIEW_BEFORE = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B47 preview before</title><style>html,body{background:#167a51;color:white;min-height:100%}</style>
        <h1>Before</h1>"""
    private const val PREVIEW_AFTER = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B47 preview after</title><style>html,body{background:#b24c30;color:white;min-height:100%}</style>
        <h1>After</h1>"""
    private const val GROUP_NAME = "Fixture study"
    private const val MEDIA = """<!doctype html><meta charset="utf-8">
        <title>Fixture browser media</title><button>Play fixture audio</button>
        <audio loop src="${CATALOGUE}b9/tone.wav"></audio>
        <script>
          const audio = document.querySelector('audio');
          audio.addEventListener('pause', () => { document.title = 'Fixture audio paused'; });
          document.querySelector('button').onclick = async () => {
            navigator.mediaSession.metadata = new MediaMetadata({title: 'Lemma test tone'});
            await audio.play();
            document.title = 'Fixture audio playing';
          };
        </script>"""
    private const val FIRST = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B29 first page</title><link rel="icon" href="/icons/declared.png">
        <h1>B29 first page</h1><a href="/second">Open second B29 page</a>"""
    private const val ICON_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGMQWm3yH4QZYAwAQTIHwVpn6YkAAAAASUVORK5CYII="
    private const val SECOND = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B29 second page</title><style>body{height:3000px}#panel{position:fixed;top:0;left:0;background:white;padding:16px}</style>
        <div id="panel"><button onclick="kept=true;window.scrollTo(0,900);report()">Remember B29 position</button>
        <output id="state">B29 marker unset</output></div><script>let kept=false;
        function report(){document.getElementById('state').textContent='B29 marker '+(kept?'kept':'unset')+' at '+Math.round(scrollY)}
        addEventListener('scroll',report);</script>"""
}

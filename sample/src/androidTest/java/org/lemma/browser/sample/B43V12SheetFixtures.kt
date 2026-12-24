// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import junit.framework.Assert.assertEquals
import junit.framework.Assert.assertFalse
import junit.framework.Assert.assertNull
import junit.framework.Assert.assertTrue
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.companion.CompanionBrowser
import org.lemma.browser.shell.library.LibraryPage
import org.lemma.browser.shell.newtab.NewTabHooks
import org.lemma.browser.shell.newtab.NewTabPreferences
import org.lemma.browser.shell.newtab.NewTabShortcutMode
import org.lemma.browser.shell.newtab.NewTabReadingList
import org.lemma.browser.shell.omnibox.AddressBarPosition
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.GeckoView
import kotlin.math.abs

/**
 * B43 · the kit's v12 sheets on a device, day and night: the address sheet (BB83, #83), the error page's focus title
 * (#82) and buttons (#84), the browser menu, the find in page row, Site information, the page tools' Zoom sheet and the
 * new tab page.
 * The token values are the assets-v12 spec table.
 */
object B43V12SheetFixtures {
    private class Tokens(val page: Int, val surface: Int, val sunken: Int, val accent: Int, val accentSoft: Int, val scrim: Int,
        val danger: Int)

    private val day = Tokens(0xFFFAF9F5.toInt(), 0xFFFFFFFF.toInt(), 0xFFF0EEE6.toInt(), 0xFFA8476D.toInt(), 0xFFF3E4E8.toInt(), 0x5C141413,
        0xFFB83A2E.toInt())
    private val night = Tokens(0xFF262624.toInt(), 0xFF30302E.toInt(), 0xFF1F1E1D.toInt(), 0xFFD885A2.toInt(), 0xFF443138.toInt(),
        0x85000000.toInt(), 0xFFF28570.toInt())

    private val chipIds = listOf(R.id.omnibox_scope_all, R.id.omnibox_scope_tabs, R.id.omnibox_scope_bookmarks, R.id.omnibox_scope_history,
        R.id.omnibox_scope_lemma, R.id.omnibox_scope_money, R.id.omnibox_scope_ask)

    @JvmStatic fun addressSheet(activity: MainActivity, instrumentation: Instrumentation) = PageServer().use { server ->
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight, server.visit()) { view, tokens ->
            awaitPage(activity, instrumentation, server)
            instrumentation.onMain {
                assertNull("The v12 address label must not draw inside the pill",
                    activity.findViewById<View>(R.id.browser_omnibox).background)
                view.openOmnibox()
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val overlay = activity.findViewById<View>(R.id.omnibox_overlay)
                assertTrue("The address sheet did not open", overlay.isShown)
                assertEquals("The v12 scrim", tokens.scrim, (overlay.background as ColorDrawable).color)
                val head = activity.findViewById<ViewGroup>(R.id.omnibox_v12_head)
                assertTrue("The v12 sheet head is missing", head.isShown)
                assertTrue("The head has no title", descendants(head).filterIsInstance<TextView>()
                    .any { it.isShown && it.text.toString() == activity.getString(R.string.omnibox_v12_title) })
                val close = activity.findViewById<View>(R.id.omnibox_close)
                assertTrue("Close is not in the head", ancestors(close).any { it === head })
                target(close, activity.getString(R.string.omnibox_close))
                for (id in chipIds) {
                    val chip = activity.findViewById<TextView>(id)
                    if (!chip.isShown) continue
                    assertNull("A chip keeps the platform button look", chip.stateListAnimator)
                    target(chip, null)
                    assertTrue("A chip's TalkBack name", chip.contentDescription.toString().endsWith(" suggestions"))
                }
                assertFalse("Ask must not be an address-sheet scope in R19",
                    activity.findViewById<View>(R.id.omnibox_scope_ask).isShown)
                val all = activity.findViewById<TextView>(R.id.omnibox_scope_all)
                assertEquals(activity.getString(R.string.omnibox_v12_all_on), all.text.toString())
                assertEquals("All suggestions", all.contentDescription.toString())
                assertColor("The current chip is accent-soft", tokens.accentSoft, pixel(all, dp(activity, 8), all.height / 2))
                for (id in listOf(R.id.omnibox_paste_and_go, R.id.omnibox_copy_link, R.id.omnibox_share, R.id.omnibox_edit_url,
                    R.id.omnibox_voice, R.id.omnibox_search_image)) {
                    val action = activity.findViewById<TextView>(id)
                    if (!action.isShown) continue
                    assertNull("An action keeps the grey platform button", action.stateListAnimator)
                    target(action, null)
                }
                val actions = activity.findViewById<ViewGroup>(R.id.omnibox_edit_actions)
                assertTrue("The address action row must be visible on a loaded page", actions.isShown)
                val visibleActions = descendants(actions).filterIsInstance<Button>().filter { it.isShown }.toList()
                assertTrue("Copy, Share and Edit must be present", visibleActions.size >= 3)
                for (action in visibleActions) {
                    assertTrue("Action chip is clipped at the start", action.left >= actions.paddingLeft)
                    assertTrue("Action chip is clipped at the end", action.right <= actions.width - actions.paddingRight)
                    assertTrue("Action chip is clipped below the row", action.bottom <= actions.height)
                    assertTrue("Action chip must have a 48dp target", action.width >= dp(activity, 48) && action.height >= dp(activity, 48))
                }
                val field = activity.findViewById<TextView>(R.id.browser_address)
                assertNull("The v12 field has no underline", field.background)
                val pill = field.parent as View
                near("The pill field", 48, pill.height, activity)
                assertTrue("The pill is drawn by the sheet", pill.background is GradientDrawable)
                assertColor("The pill is sunken", tokens.sunken, pixel(pill, pill.width / 2, dp(activity, 6)))
                val sheet = activity.findViewById<View>(R.id.omnibox_sheet)
                assertTrue("The field must sit inside the sheet", ancestors(pill).any { it === sheet })
                for (heading in descendants(activity.findViewById(R.id.omnibox_suggestion_rows)).filterIsInstance<TextView>()
                    .filter { it.isShown && Build.VERSION.SDK_INT >= 28 && it.isAccessibilityHeading }) {
                    assertTrue("A section heading is 12/600 capitals", heading.isAllCaps &&
                        abs(heading.textSize - 12 * activity.resources.displayMetrics.scaledDensity) < 1f)
                }
            }
            // Changing the look while the sheet is open redraws it; with v12 off nothing of the v12 sheet remains.
            instrumentation.onMain { BrowserChromePreferences(activity).v12Look = false }
            await(instrumentation, "The sheet did not redraw when the look changed") {
                activity.findViewById<View>(R.id.omnibox_v12_head)?.isShown == false
            }
            instrumentation.onMain {
                val all = activity.findViewById<TextView>(R.id.omnibox_scope_all)
                assertEquals(activity.getString(R.string.omnibox_all), all.text.toString())
                assertNull(all.contentDescription)
                assertFalse("Clear is a v12 control", activity.findViewById<View>(R.id.omnibox_clear).isShown)
                assertTrue("Legacy address press drawable was not restored", activity.findViewById<View>(R.id.browser_omnibox).background != null)
                activity.findViewById<View>(R.id.omnibox_close).performClick()
                assertFalse("Close did not close the sheet", activity.findViewById<View>(R.id.omnibox_overlay).isShown)
            }
        }
    }

    @JvmStatic fun errorPage(activity: MainActivity, instrumentation: Instrumentation) {
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, tokens ->
            instrumentation.onMain {
                view.openOmnibox()
                activity.findViewById<EditText>(R.id.browser_address).apply {
                    setText("https://b43-missing.example.invalid/")
                    onEditorAction(EditorInfo.IME_ACTION_GO)
                }
            }
            await(instrumentation, "The error page did not appear") {
                !activity.findViewById<TextView>(R.id.browser_error_title)?.text.isNullOrBlank()
            }
            val failure = instrumentation.onMain { activity.findViewById<TextView>(R.id.browser_error_title).text.toString() }
            assertTrue("Not a Lemma error page: $failure", failure in listOf(R.string.browser_error_dns, R.string.browser_error_offline,
                R.string.browser_error_network).map(activity::getString))
            // R19 removes the focus bar; the activity title must still name the actual failure.
            await(instrumentation, "The browser title stayed on the loading title") {
                activity.title.toString() == failure
            }
            instrumentation.onMain {
                assertColor("The error page is the v12 page", tokens.page,
                    pixel(activity.findViewById(R.id.browser_error_page), dp(activity, 4), dp(activity, 4)))
                // #84: Try again is the accent button and Details an outlined one; neither is a grey platform button.
                val action = activity.findViewById<TextView>(R.id.browser_error_action)
                val details = activity.findViewById<TextView>(R.id.browser_error_details)
                for (button in listOf(action, details)) {
                    assertNull("A platform button is still drawn", button.stateListAnimator)
                    near("Button height", 48, button.height, activity)
                }
                assertColor("Try again is the accent button", tokens.accent, pixel(action, dp(activity, 12), action.height / 2))
                assertColor("Details is outlined on the surface", tokens.surface, pixel(details, dp(activity, 12), details.height / 2))
                details.performClick()
                assertTrue(activity.findViewById<View>(R.id.browser_error_reason).isShown)
            }
        }
    }

    /** Frames v9-b05 and native-private-menu: the page menu as a v12 sheet; with v12 off the next menu is the old one. */
    @JvmStatic fun pageMenu(activity: MainActivity, instrumentation: Instrumentation) = PageServer().use { server ->
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight, server.visit()) { _, tokens ->
            awaitPage(activity, instrumentation, server)
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            val sheet = awaitValue(instrumentation, "The browser menu did not open") { panel(R.id.browser_menu_sheet) }
            instrumentation.onMain {
                val body = sheet.parent as ViewGroup
                val title = descendants(body).filterIsInstance<TextView>()
                    .firstOrNull { it.isShown && it.text.toString() == activity.getString(R.string.browser_menu_title) }
                assertTrue("The v12 head has no Browser menu title", title != null &&
                    abs(title.textSize - 18 * activity.resources.displayMetrics.scaledDensity) < 1f)
                for (label in listOf(R.string.browser_menu_close, R.string.browser_menu_expand).map(activity::getString)) {
                    target(descendants(body).first { it.isShown && it.contentDescription?.toString() == label }, label)
                }
                assertColor("The sheet is the v12 surface", tokens.surface, pixel(body, dp(activity, 200), dp(activity, 28)))
                val icons = descendants(sheet).filterIsInstance<ImageButton>().filter(View::isShown).toList()
                assertTrue("The icon row is missing", icons.size >= 4)
                assertEquals("The R19 icon row, in order", listOf("Forward", "Reload", "Bookmark", "Download page"),
                    icons.map { it.contentDescription.toString() })
                icons.forEach { target(it, null) }
                if (activity.resources.configuration.screenWidthDp > 700) {
                    near("The tablet menu width", 280, body.width, activity)
                    val anchor = activity.findViewById<View>(R.id.browser_menu)
                    val anchorPosition = IntArray(2).also(anchor::getLocationOnScreen)
                    val popupPosition = IntArray(2).also(body::getLocationOnScreen)
                    val tolerance = dp(activity, 8)
                    assertTrue("The tablet overflow is not horizontally anchored to the menu button",
                        anchorPosition[0] + anchor.width >= popupPosition[0] - tolerance &&
                            anchorPosition[0] <= popupPosition[0] + body.width + tolerance)
                    assertTrue("The tablet overflow is not adjacent to the menu button",
                        abs(popupPosition[1] - (anchorPosition[1] + anchor.height)) <= tolerance ||
                            abs(popupPosition[1] + body.height - anchorPosition[1]) <= tolerance)
                }
                val forward = icons.single { it.contentDescription?.toString() == "Forward" }
                assertFalse("Forward must be disabled on a page with no forward history", forward.isEnabled)
                val rows = descendants(sheet).filter { it.isShown && it.isClickable && it !is ImageButton }.toList()
                assertTrue("The menu has no rows", rows.isNotEmpty())
                for (row in rows) {
                    target(row, null)
                    assertTrue("A v12 row is under 48dp", row.height >= dp(activity, 48))
                }
                assertFalse("The old grouped menu is gone in R19", descendants(sheet).filterIsInstance<TextView>().any {
                    it.isShown && it.isAllCaps && abs(it.textSize - 12 * activity.resources.displayMetrics.scaledDensity) < 1f
                })
                descendants(body).first { it.contentDescription?.toString() == activity.getString(R.string.browser_menu_close) }
                    .performClick()
            }
            await(instrumentation, "Close menu did not close the sheet") { panel(R.id.browser_menu_sheet) == null }

            fun bookmarkButton(): ImageButton? = panel(R.id.browser_menu_sheet)?.let { menu ->
                descendants(menu).filterIsInstance<ImageButton>().singleOrNull {
                    it.isShown && it.contentDescription?.toString() == activity.getString(R.string.browser_bookmark_label)
                }
            }
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            val emptyStar = awaitValue(instrumentation, "The bookmark state did not load") {
                bookmarkButton()?.takeIf { it.isEnabled }
            }
            instrumentation.onMain {
                assertFalse("A fresh page should not be bookmarked", emptyStar.isSelected)
                assertEquals("The unsaved star is an outline", 0, android.graphics.Color.alpha(bookmarkGlyphCenter(emptyStar)))
                assertTrue("Bookmark did not accept activation", emptyStar.performClick())
            }
            await(instrumentation, "Saving the page did not complete") {
                panel(R.id.browser_menu_sheet) == null &&
                    descendants(activity.window.decorView).filterIsInstance<TextView>().any {
                        it.isShown && it.text.toString() == activity.getString(R.string.browser_bookmark_saved)
                    }
            }
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            val savedStar = awaitValue(instrumentation, "The saved bookmark state did not load") {
                bookmarkButton()?.takeIf { it.isEnabled && it.isSelected }
            }
            instrumentation.onMain {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    assertEquals(activity.getString(R.string.browser_bookmark_on), savedStar.stateDescription.toString())
                }
                assertColor("The saved star's centre is filled with the accent ink", tokens.accent, bookmarkGlyphCenter(savedStar))
                assertTrue("The saved bookmark did not accept removal", savedStar.performClick())
            }
            await(instrumentation, "Removing the fixture bookmark did not complete") {
                panel(R.id.browser_menu_sheet) == null &&
                    descendants(activity.window.decorView).filterIsInstance<TextView>().any {
                        it.isShown && it.text.toString() == activity.getString(R.string.browser_bookmark_removed)
                    }
            }
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            val restoredStar = awaitValue(instrumentation, "The unsaved bookmark state did not return") {
                bookmarkButton()?.takeIf { it.isEnabled && !it.isSelected }
            }
            instrumentation.onMain {
                assertEquals("The removed bookmark returns to the outline", 0, android.graphics.Color.alpha(bookmarkGlyphCenter(restoredStar)))
                descendants(restoredStar.rootView).first { it.isShown &&
                    it.contentDescription?.toString() == activity.getString(R.string.browser_menu_close) }.performClick()
            }
            await(instrumentation, "Close did not dismiss the restored menu") { panel(R.id.browser_menu_sheet) == null }
            // With v12 off the next menu is the platform sheet: Expand and Close are its text buttons again.
            instrumentation.onMain {
                BrowserChromePreferences(activity).v12Look = false
                activity.findViewById<View>(R.id.browser_menu).performClick()
            }
            val platform = awaitValue(instrumentation, "The platform menu did not open") { panel(R.id.browser_menu_sheet) }
            instrumentation.onMain {
                val body = platform.parent as ViewGroup
                assertTrue("The platform menu lost its Expand button", descendants(body).filterIsInstance<Button>()
                    .any { it.isShown && it.text.toString() == activity.getString(R.string.browser_menu_expand) })
                descendants(body).filterIsInstance<Button>()
                    .first { it.text.toString() == activity.getString(R.string.browser_menu_close) }.performClick()
            }
            await(instrumentation, "The platform menu did not close") { panel(R.id.browser_menu_sheet) == null }
        }
    }

    /** Frame native-find: one row under the focus bar with the count as "1 of 3"; v12 off puts the old bar back. */
    @JvmStatic fun findInPage(activity: MainActivity, instrumentation: Instrumentation) = PageServer().use { server ->
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight, server.visit()) { view, tokens ->
            awaitPage(activity, instrumentation, server)
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            awaitValue(instrumentation, "The browser menu did not open") { panel(R.id.browser_menu_sheet) }
            instrumentation.onMain {
                val find = activity.getString(R.string.find_in_page)
                descendants(checkNotNull(panel(R.id.browser_menu_sheet)))
                    .first { it.isShown && it.contentDescription?.toString() == find }.performClick()
            }
            await(instrumentation, "Find in page did not open") { activity.findViewById<View>(R.id.find_query)?.isShown == true }
            instrumentation.onMain {
                val field = activity.findViewById<EditText>(R.id.find_query)
                val row = field.parent as View
                near("The find row", 56, row.height, activity)
                assertNull("The v12 find field has no underline", field.background)
                assertColor("The find row is the v12 page", tokens.page, pixel(row, row.width / 2, dp(activity, 2)))
                assertTrue("Find sits above the page in v12", screenY(field) < screenY(gecko(view)))
                for (label in listOf(R.string.find_previous, R.string.find_next, R.string.page_find_options, R.string.close_find)) {
                    target(descendants(row).first { it.contentDescription?.toString() == activity.getString(label) }, null)
                }
                field.setText("orchid")
            }
            val full = activity.getString(R.string.find_count, 1, 3)
            val status = awaitValue(instrumentation, "The count did not appear") {
                descendants(activity.findViewById<View>(R.id.find_query).parent as View).filterIsInstance<TextView>()
                    .firstOrNull { it.contentDescription?.toString() == full }
            }
            instrumentation.onMain { assertEquals(activity.getString(R.string.b43_find_count_short, 1, 3), status.text.toString()) }
            instrumentation.onMain { BrowserChromePreferences(activity).v12Look = false }
            await(instrumentation, "The find bar did not redraw when the look changed") {
                activity.findViewById<EditText>(R.id.find_query)?.background != null
            }
            instrumentation.onMain {
                val field = activity.findViewById<EditText>(R.id.find_query)
                assertTrue("Find went back above the bottom toolbar", screenY(field) > screenY(gecko(view)))
                assertTrue("The platform status reads in full", descendants(field.parent as View).filterIsInstance<TextView>()
                    .any { it !is EditText && it.text.toString() == full })
                descendants(field.parent as View).first { it.contentDescription?.toString() == activity.getString(R.string.close_find) }
                    .performClick()
                assertNull("Close find did not close", activity.findViewById<View>(R.id.find_query))
            }
        }
    }

    /**
     * Frame v9-b11: Site information as a v12 sheet: the site row in its state ink, each permission a 56 row that names
     * its value, the capitals heading with Reset at its end; with v12 off the next sheet is the old one with its switches.
     */
    @JvmStatic fun siteInformation(activity: MainActivity, instrumentation: Instrumentation) = PageServer().use { server ->
        val title = activity.getString(R.string.b32_siteinfo_title)
        val close = activity.getString(R.string.b32_siteinfo_close)
        val camera = activity.getString(R.string.b32_siteinfo_camera)
        val scale = activity.resources.displayMetrics.scaledDensity
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight, server.visit()) { _, tokens ->
            awaitPage(activity, instrumentation, server)
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_site_chip).performClick() }
            val head = awaitValue(instrumentation, "Site information did not open") { dialogText(activity, title) }
            if (activity.resources.configuration.screenWidthDp > 700) instrumentation.onMain {
                assertTrue("Tablet site information starts collapsed", permissionSwitches(head).isEmpty())
                val disclosure = descendants(head.rootView).first {
                    it.isShown && it.isClickable && it.contentDescription?.toString()
                        ?.startsWith(activity.getString(R.string.b32_siteinfo_permissions)) == true
                }
                target(disclosure, null)
                assertTrue("Tablet permission disclosure opens", disclosure.performClick())
            }
            await(instrumentation, "The site's permissions did not load") {
                permissionSwitches(head).any { it.text.toString() == camera && it.isEnabled }
            }
            instrumentation.onMain {
                assertTrue("The v12 head title is 18sp", abs(head.textSize - 18 * scale) < 1f)
                val panel = ancestors(head).first { it.background is GradientDrawable }
                target(descendants(panel).first { it.isShown && it.contentDescription?.toString() == close }, close)
                assertColor("The sheet is the v12 surface", tokens.surface, pixel(panel, panel.width / 2, dp(activity, 28)))
                val labels = descendants(panel).filterIsInstance<TextView>().filter(View::isShown).toList()
                assertTrue("The site row names the page's site", labels.any { it.text.toString() == server.origin })
                val state = labels.first { it.text.toString() == activity.getString(R.string.b32_siteinfo_connection_insecure) }
                assertColor("A loopback page over http reads in the danger ink", tokens.danger, state.currentTextColor)
                val heading = labels.first { it.text.toString() == activity.getString(R.string.b32_siteinfo_permissions) }
                assertTrue("The permissions heading is 12/600 capitals", heading.isAllCaps && abs(heading.textSize - 12 * scale) < 1f)
                val reset = labels.first { it.text.toString() == activity.getString(R.string.b32_siteinfo_reset) }
                assertTrue("Reset permissions sits at the end of the heading", reset.parent === heading.parent)
                target(reset, null)
                val rows = permissionSwitches(head)
                assertTrue("The permission rows are missing", rows.size >= 8)
                for (row in rows) {
                    assertNull("A v12 permission row draws no switch thumb", row.thumbDrawable)
                    assertTrue("A permission row is under 56dp: ${row.text}", row.height >= dp(activity, 56) - 1)
                    target(row, null)
                    if (Build.VERSION.SDK_INT >= 30) assertFalse("A permission row does not name its value",
                        row.stateDescription.isNullOrBlank())
                }
                descendants(panel).first { it.isShown && it.contentDescription?.toString() == close }.performClick()
            }
            await(instrumentation, "Close did not close Site information") { dialogText(activity, title) == null }
            instrumentation.onMain {
                BrowserChromePreferences(activity).v12Look = false
                activity.findViewById<View>(R.id.browser_site_chip).performClick()
            }
            val platform = awaitValue(instrumentation, "The platform Site information did not open") { dialogText(activity, title) }
            await(instrumentation, "The platform permissions did not load") {
                permissionSwitches(platform).any { it.text.toString() == camera && it.isEnabled }
            }
            instrumentation.onMain {
                assertTrue("The platform title is back", abs(platform.textSize - 22 * scale) < 1f)
                assertTrue("A platform switch lost its thumb", permissionSwitches(platform).all { it.thumbDrawable != null })
                descendants(platform.rootView).filterIsInstance<Button>().first { it.isShown && it.text.toString() == close }.performClick()
            }
            await(instrumentation, "The platform Site information did not close") { dialogText(activity, title) == null }
        }
    }

    /**
     * B43 VP03: the page tools' sheets: Zoom is a v12 sheet (the 18 head with Close) whose zoom out and in are the
     * frames' 44 round steppers around the percentage; v12 off puts the platform dialog back.
     */
    @JvmStatic fun pageZoom(activity: MainActivity, instrumentation: Instrumentation) = PageServer().use { server ->
        val zoom = activity.getString(R.string.page_zoom)
        val close = activity.getString(R.string.b43_close)
        val zoomIn = activity.getString(R.string.page_zoom_in)
        val zoomOut = activity.getString(R.string.page_zoom_out)
        val scale = activity.resources.displayMetrics.scaledDensity
        fun openZoom() {
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_menu).performClick() }
            val sheet = awaitValue(instrumentation, "The browser menu did not open") { panel(R.id.browser_menu_sheet) }
            instrumentation.onMain {
                val body = sheet.parent as ViewGroup
                if (BrowserChromePreferences(activity).v12Look) {
                    descendants(sheet).first { it.isShown && it.isClickable &&
                        it.contentDescription?.toString() == activity.getString(R.string.b47b_more_tools) }.performClick()
                }
                fun row() = descendants(body).firstOrNull { it.isShown && it.contentDescription?.toString() == zoom }
                if (row() == null) descendants(body).first { it.isShown &&
                    it.contentDescription?.toString() == activity.getString(R.string.browser_menu_expand) }.performClick()
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                descendants(checkNotNull(panel(R.id.browser_menu_sheet)).parent as View)
                    .first { it.isShown && it.contentDescription?.toString() == zoom }.performClick()
            }
        }
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight, server.visit()) { _, tokens ->
            awaitPage(activity, instrumentation, server)
            openZoom()
            val head = awaitValue(instrumentation, "The Zoom sheet did not open") { dialogText(activity, zoom) }
            instrumentation.onMain {
                assertTrue("The v12 head title is 18sp", abs(head.textSize - 18 * scale) < 1f)
                val panel = ancestors(head).first { it.background is GradientDrawable }
                assertColor("The sheet is the v12 surface", tokens.surface, pixel(panel, panel.width / 2, dp(activity, 28)))
                target(descendants(panel).first { it.isShown && it.contentDescription?.toString() == close }, close)
                val steppers = descendants(panel).filterIsInstance<ImageButton>().filter {
                    it.isShown && it.contentDescription?.toString() in setOf(zoomIn, zoomOut)
                }.toList()
                assertEquals("Zoom out and in are the two steppers", 2, steppers.size)
                for (stepper in steppers) {
                    target(stepper, null)
                    assertColor("A stepper is the sunken circle", tokens.sunken, pixel(stepper, stepper.width / 2, dp(activity, 6)))
                }
                val percent = descendants(panel).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "100%" }
                assertTrue("The percentage sits between the steppers", percent.parent === steppers.first().parent)
                steppers.first { it.contentDescription?.toString() == zoomIn }.performClick()
                assertTrue("Zoom in did not step the page zoom", percent.text.toString() == "110%")
                descendants(panel).filterIsInstance<TextView>()
                    .first { it.isShown && it.text.toString() == activity.getString(R.string.page_zoom_reset) }.performClick()
                assertTrue("Reset zoom did not reset", percent.text.toString() == "100%")
                descendants(panel).first { it.isShown && it.contentDescription?.toString() == close }.performClick()
            }
            await(instrumentation, "Close did not close the Zoom sheet") { dialogText(activity, zoom) == null }
            instrumentation.onMain { BrowserChromePreferences(activity).v12Look = false }
            openZoom()
            val platform = awaitValue(instrumentation, "The platform Zoom dialog did not open") { dialogText(activity, zoomIn) }
            instrumentation.onMain {
                assertTrue("The platform dialog keeps its zoom buttons", platform is Button)
                descendants(platform.rootView).filterIsInstance<Button>()
                    .first { it.isShown && it.text.toString() == activity.getString(android.R.string.cancel) }.performClick()
            }
            await(instrumentation, "The platform Zoom dialog did not close") { dialogText(activity, zoomIn) == null }
        }
    }

    /**
     * B43 VP03: frame v9-b15: the new tab page on the v12 page with the search on the sunken pill, the Continue
     * capitals and its rows with their icon tiles; the Add shortcut tile keeps its name and target.
     */
    @JvmStatic fun newTabPage(activity: MainActivity, instrumentation: Instrumentation) {
        val scale = activity.resources.displayMetrics.scaledDensity
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, tokens ->
            instrumentation.onMain {
                view.setNewTabHooks(NewTabHooks(readingList = NewTabReadingList({ 2 }, {})))
                val tray = activity.findViewById<View>(R.id.tab_switcher)
                if (tray?.isShown != true) activity.findViewById<View>(R.id.browser_tabs).performClick()
                check(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain { view.handleBack() }
            await(instrumentation, "The new tab page did not show") {
                activity.findViewById<View>(R.id.new_tab_search)?.isShown == true
            }
            instrumentation.onMain {
                val page = activity.findViewById<View>(R.id.new_tab_layout)
                assertColor("The new tab page is the v12 page", tokens.page, pixel(page, dp(activity, 4), dp(activity, 4)))
                val search = activity.findViewById<TextView>(R.id.new_tab_search)
                target(search, activity.getString(R.string.new_tab_search_hint))
                val pill = search.parent as View
                assertColor("The search is the sunken pill", tokens.sunken, pixel(pill, dp(activity, 30), pill.height / 2 - dp(activity, 14)))
                val heading = descendants(page).filterIsInstance<TextView>().first {
                    it.isShown && it.text.toString() == activity.getString(R.string.new_tab_continue_heading)
                }
                assertTrue("Continue is 11.5/600 capitals", heading.isAllCaps && abs(heading.textSize - 11.5f * scale) < 1f)
                val row = descendants(page).first {
                    it.isShown && it.contentDescription?.toString()?.startsWith(activity.getString(R.string.new_tab_reading_list)) == true
                }
                target(row, null)
                assertTrue("A Continue row is under 56dp", row.height >= dp(activity, 56) - 1)
                assertTrue("The Continue row has no icon tile", descendants(row).any { it is android.widget.ImageView &&
                    it.width == dp(activity, 36) })
                val add = activity.findViewById<View>(R.id.new_tab_shortcut_add)
                if (add != null && add.isShown) target(add, activity.getString(R.string.new_tab_add_shortcut))
            }
        }
    }

    /** B46A: segment controls retain their names and 48dp hit areas, and search opens a compact list. */
    @JvmStatic fun tabSwitcher(activity: MainActivity, instrumentation: Instrumentation) {
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, _ ->
            instrumentation.onMain { activity.findViewById<View>(R.id.browser_tabs).performClick() }
            await(instrumentation, "The tab switcher did not open") {
                activity.findViewById<View>(R.id.tab_switcher_personal)?.isShown == true
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                for ((id, label) in listOf(R.id.tab_switcher_personal to R.string.personal_tabs,
                    R.id.tab_switcher_private to R.string.private_tabs)) {
                    val button = activity.findViewById<View>(id)
                    target(button, activity.getString(label))
                    assertTrue("A profile target is below 48dp", button.height >= dp(activity, 48))
                }
                assertTrue(activity.findViewById<View>(R.id.tab_switcher_personal).isSelected)
                val tile = activity.findViewById<View>(R.id.tab_switcher_tab)
                val close = activity.findViewById<View>(R.id.tab_switcher_close_tab)
                target(close, null)
                assertTrue("Tile close is not at the bottom", screenY(close) >= screenY(tile) + tile.height - close.height - 1)
                activity.findViewById<View>(R.id.tab_switcher_search).performClick()
            }
            await(instrumentation, "Search tabs did not open") {
                activity.findViewById<View>(R.id.tab_switcher_search_input)?.isShown == true
            }
            instrumentation.waitForIdleSync()
            instrumentation.onMain {
                val tile = activity.findViewById<View>(R.id.tab_switcher_tab)
                assertTrue("Search still shows a preview tile", tile.height < dp(activity, 112))
                view.handleBack()
            }
        }
    }

    /** B46A: the shortcut mode footer changes the existing preference, including restoring a hidden grid. */
    @JvmStatic fun shortcutMode(activity: MainActivity, instrumentation: Instrumentation) {
        val original = NewTabPreferences.shortcutMode(activity)
        try {
            for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, _ ->
                instrumentation.onMain {
                    NewTabPreferences.setShortcutMode(activity, NewTabShortcutMode.MOST_VISITED)
                    view.openTabSwitcher()
                    check(activity.findViewById<View>(R.id.tab_switcher_add).performClick())
                }
                instrumentation.waitForIdleSync()
                instrumentation.onMain { view.handleBack() }
                await(instrumentation, "New tab page missing shortcut mode footer") {
                    activity.findViewById<View>(R.id.b46_new_tab_shortcut_mode)?.isShown == true
                }
                for (mode in listOf(NewTabShortcutMode.HIDE, NewTabShortcutMode.MY_SHORTCUTS)) {
                    instrumentation.onMain {
                        val footer = activity.findViewById<View>(R.id.b46_new_tab_shortcut_mode)
                        target(footer, null)
                        check(footer.performClick())
                    }
                    val title = awaitValue(instrumentation, "Shortcut mode dialog missing") {
                        dialogText(activity, activity.getString(R.string.b32_settings_new_tab_shortcuts))
                    }
                    instrumentation.onMain {
                        val list = descendants(title.rootView).filterIsInstance<ListView>().first { it.isShown }
                        val index = NewTabShortcutMode.entries.indexOf(mode)
                        val child = checkNotNull(list.getChildAt(index - list.firstVisiblePosition))
                        check(list.performItemClick(child, index, list.adapter.getItemId(index)))
                    }
                    await(instrumentation, "Shortcut preference/grid did not change to $mode") {
                        NewTabPreferences.shortcutMode(activity) == mode &&
                            activity.findViewById<View>(R.id.new_tab_shortcuts).isShown == (mode != NewTabShortcutMode.HIDE)
                    }
                }
            }
        } finally {
            instrumentation.onMain { NewTabPreferences.setShortcutMode(activity, original) }
        }
    }

    /** A shown label with this text in a dialog window above the activity. */
    /**
     * B43 VP04: with v12 on, the library screens (frames v9-b13-downloads and v9-b12-delete-data) open under the
     * v12 detail bar: 56 high on the page colour, Back, Search and More as 44 slots, the title 17 over the parent
     * line "Browser" 12; Back closes the screen. Day and night.
     */
    @JvmStatic fun libraryScreens(activity: MainActivity, instrumentation: Instrumentation) {
        val scale = activity.resources.displayMetrics.scaledDensity
        for (isNight in listOf(false, true)) withV12(activity, instrumentation, isNight) { view, tokens ->
            for ((page, title) in listOf(LibraryPage.DOWNLOADS to R.string.library_downloads,
                LibraryPage.DELETE_BROWSING_DATA to R.string.library_clear_data)) {
                instrumentation.onMain { view.openLibrary(page) }
                await(instrumentation, "The library page $page did not open") { panel(R.id.library_root)?.isShown == true }
                instrumentation.waitForIdleSync()
                instrumentation.onMain {
                    val root = checkNotNull(panel(R.id.library_root))
                    val bar = root.findViewById<ViewGroup>(R.id.library_bar)
                    assertTrue("The v12 detail bar is 56 high (${bar.height})", abs(bar.height - dp(activity, 56)) <= 1)
                    assertColor("The detail bar is on the v12 page", tokens.page, pixel(bar, bar.width * 3 / 5, dp(activity, 3)))
                    val slots = descendants(bar).filterIsInstance<ImageButton>().filter { it.isShown }.toList()
                    assertEquals(3, slots.size)
                    slots.forEach { target(it, it.contentDescription?.toString()) }
                    val texts = descendants(bar).filterIsInstance<TextView>().filter { it.isShown && it !is Button }.toList()
                    assertEquals(activity.getString(title), texts[0].text.toString())
                    assertEquals(17f * scale, texts[0].textSize, 0.5f)
                    assertEquals(activity.getString(R.string.b43_library_parent), texts[1].text.toString())
                    assertEquals(12f * scale, texts[1].textSize, 0.5f)
                    slots.single { it.contentDescription == activity.getString(R.string.library_back) }.performClick()
                }
                await(instrumentation, "Back did not close the library page $page") { panel(R.id.library_root)?.isShown != true }
            }
            for (page in listOf(LibraryPage.HISTORY, LibraryPage.BOOKMARKS, LibraryPage.READING_LIST)) {
                instrumentation.onMain { view.openLibrary(page) }
                await(instrumentation, "The inline library page $page did not open") { panel(R.id.library_root)?.isShown == true }
                instrumentation.onMain {
                    val root = checkNotNull(panel(R.id.library_root))
                    assertTrue("$page must have inline search", descendants(root).filterIsInstance<EditText>().any { it.isShown })
                    descendants(root.findViewById<ViewGroup>(R.id.library_bar)).filterIsInstance<ImageButton>()
                        .single { it.contentDescription == activity.getString(R.string.library_back) }.performClick()
                }
                await(instrumentation, "Inline search swallowed Back on $page") { panel(R.id.library_root)?.isShown != true }
            }
            instrumentation.onMain { view.openLibrary(LibraryPage.READING_LIST) }
            await(instrumentation, "Reading list header did not open") {
                dialogText(activity, activity.getString(R.string.library_all_bookmarks)) != null
            }
            instrumentation.onMain {
                val all = checkNotNull(dialogText(activity, activity.getString(R.string.library_all_bookmarks)))
                target(all, all.text.toString())
                assertTrue("All bookmarks must be enabled", all.isEnabled)
                all.performClick()
            }
            await(instrumentation, "All bookmarks did not navigate to Bookmarks") {
                dialogText(activity, activity.getString(R.string.library_save_current_page)) != null
            }
            instrumentation.onMain {
                val root = checkNotNull(panel(R.id.library_root))
                val save = checkNotNull(dialogText(activity, activity.getString(R.string.library_save_current_page)))
                target(save, save.text.toString())
                descendants(root.findViewById<ViewGroup>(R.id.library_bar)).filterIsInstance<ImageButton>()
                    .single { it.contentDescription == activity.getString(R.string.library_back) }.performClick()
            }
            await(instrumentation, "Back did not close Bookmarks after navigation") { panel(R.id.library_root)?.isShown != true }
        }
    }

    private fun dialogText(activity: Activity, text: String): TextView? = WindowInspector.getGlobalWindowViews()
        .filter { it !== activity.window.decorView }.asReversed().firstNotNullOfOrNull { root ->
            descendants(root).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == text }
        }

    private fun permissionSwitches(label: View): List<Switch> =
        descendants(label.rootView).filterIsInstance<Switch>().filter(View::isShown).toList()

    /** A restored tab shows its saved title before its page starts, and the start closes an open menu. */
    private fun awaitPage(activity: MainActivity, instrumentation: Instrumentation, server: PageServer) =
        await(instrumentation, "The B43 fixture page did not load") {
            activity.title.toString() == server.title &&
                activity.findViewById<View>(R.id.browser_load_progress)?.visibility != View.VISIBLE
        }

    private fun panel(id: Int): View? = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
        root.findViewById<View>(id)?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
    }

    private fun gecko(view: View): View = descendants(view).filterIsInstance<GeckoView>().first { it.isShown }

    private fun screenY(view: View): Int = IntArray(2).also(view::getLocationOnScreen)[1]

    /** One loopback page with three matches for find in page. */
    private class PageServer : AutoCloseable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${listener.localPort}"
        private var visits = 0
        @Volatile var title = ""
            private set

        /** The page's address. Each visit has a title of its own, so that the last visit's title cannot stand for it. */
        fun visit(): String {
            title = "B43 find fixture, visit ${++visits}"
            return "$origin/b43"
        }

        init {
            thread(name = "B43 loopback fixture", isDaemon = true) {
                while (!listener.isClosed) {
                    try {
                        listener.accept().use { connection ->
                            connection.soTimeout = 2_000
                            val request = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
                            generateSequence(request::readLine).take(64).takeWhile(String::isNotEmpty).toList()
                            val body = "<!doctype html><title>$title</title><p>orchid</p><p>An orchid in a north window.</p>" +
                                "<p>Water the orchid weekly.</p>"
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            connection.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Cache-Control: no-store\r\n" +
                                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII) + bytes)
                        }
                    } catch (_: IOException) {
                        // A speculative connection can close before it sends a request.
                    }
                }
            }
        }

        override fun close() = listener.close()
    }

    private fun withV12(activity: MainActivity, instrumentation: Instrumentation, isNight: Boolean,
        test: (ManualTabView, Tokens) -> Unit) = withV12(activity, instrumentation, isNight, "about:blank", test)

    private fun withV12(activity: MainActivity, instrumentation: Instrumentation, isNight: Boolean, address: String,
        test: (ManualTabView, Tokens) -> Unit) {
        val preferences = BrowserChromePreferences(activity)
        val oldLook = preferences.v12Look
        val oldPosition = preferences.addressBarPosition
        val resources = activity.resources
        val saved = Configuration(resources.configuration)
        var view: ManualTabView? = null
        try {
            instrumentation.onMain {
                val config = Configuration(saved)
                config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    (if (isNight) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                @Suppress("DEPRECATION")
                resources.updateConfiguration(config, resources.displayMetrics)
                shell(activity).close()
                preferences.v12Look = true
                preferences.addressBarPosition = AddressBarPosition.BOTTOM
                view = ManualTabView.personal(activity, address)
                activity.setContentView(view, ViewGroup.LayoutParams(dp(activity, 390), ViewGroup.LayoutParams.MATCH_PARENT))
            }
            instrumentation.waitForIdleSync()
            test(checkNotNull(view), if (isNight) night else day)
        } finally {
            instrumentation.onMain {
                view?.close()
                preferences.v12Look = oldLook
                preferences.addressBarPosition = oldPosition
                @Suppress("DEPRECATION")
                resources.updateConfiguration(saved, resources.displayMetrics)
            }
        }
    }

    /** Sample the centre of the actual icon drawable, not its button background or text label. */
    private fun bookmarkGlyphCenter(button: ImageButton): Int {
        val drawable = checkNotNull(button.drawable)
        val previous = android.graphics.Rect(drawable.bounds)
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            drawable.setBounds(0, 0, width, height)
            drawable.draw(Canvas(bitmap))
            return bitmap.getPixel(width / 2, dp(button.context as Activity, 11))
        } finally {
            drawable.bounds = previous
            bitmap.recycle()
        }
    }

    private fun pixel(view: View, x: Int, y: Int): Int {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return bitmap.getPixel(x.coerceIn(0, view.width - 1), y.coerceIn(0, view.height - 1)).also { bitmap.recycle() }
    }

    private fun assertColor(what: String, expected: Int, actual: Int) {
        val close = listOf(16, 8, 0).all { shift -> abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF)) <= 3 }
        assertTrue("$what: #%06X, expected #%06X".format(actual and 0xFFFFFF, expected and 0xFFFFFF), close)
    }

    private fun shell(activity: Activity): ManualTabView {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        return if (root is CompanionBrowser) root.browser else root as ManualTabView
    }

    private fun target(view: View, label: String?) {
        val name = view.contentDescription?.toString().orEmpty().ifBlank { (view as? TextView)?.text?.toString().orEmpty() }
        assertTrue("A v12 control has no TalkBack name", name.isNotBlank())
        label?.let { assertEquals(it, name) }
        val minimum = dp(view.context as Activity, 44)
        assertTrue("Touch target smaller than 44dp: $name (${view.width}x${view.height})", view.width >= minimum && view.height >= minimum)
    }

    private fun near(what: String, expectedDp: Int, actualPixels: Int, activity: Activity) {
        assertTrue("$what: $actualPixels px, expected ${expectedDp}dp", abs(actualPixels - dp(activity, expectedDp)) <= dp(activity, 1))
    }

    private fun dp(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun ancestors(view: View): Sequence<View> = generateSequence(view.parent as? View) { it.parent as? View }

    private fun await(instrumentation: Instrumentation, message: String, timeout: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (instrumentation.onMain(condition)) return
            SystemClock.sleep(50)
        }
        assertTrue(message, instrumentation.onMain(condition))
    }

    private fun <T : Any> awaitValue(instrumentation: Instrumentation, message: String, timeout: Long = 15_000, read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            instrumentation.onMain(read)?.let { return it }
            SystemClock.sleep(50)
        }
        return checkNotNull(instrumentation.onMain(read)) { message }
    }

    private fun <T> Instrumentation.onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
}

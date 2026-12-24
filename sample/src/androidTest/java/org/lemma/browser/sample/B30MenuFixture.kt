// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.TargetApi
import android.app.Instrumentation
import android.content.ClipboardManager
import android.graphics.Matrix
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.room.Room
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAskIntent
import org.lemma.browser.shell.MenuAskRequest
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuMediaSource
import org.lemma.browser.shell.MenuQuote
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PrivateTabsActivity
import org.lemma.browser.shell.TabGroupColour
import org.lemma.browser.shell.history.Bookmark
import org.lemma.browser.shell.history.HistoryDatabase
import org.lemma.browser.shell.R as ShellR
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoPreferenceController.SetGeckoPreference
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoView
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.math.roundToInt

@TargetApi(30)
object B30MenuFixture {
    private const val ORIGIN = "http://127.0.0.1:8765"
    private const val LINK = "$ORIGIN/book.html?from=b30"
    private const val LINK_TEXT = "<b>Read</b> the book"
    private const val TONE = "$ORIGIN/b9/tone.wav"
    private const val QUOTE = "Chromatic"
    private const val AUTH_PATH = "/b30-auth/"
    private const val AUTH_SEED = "${AUTH_PATH}seed.html"
    private const val AUTH_IMAGE = "${AUTH_PATH}swatch.png"
    private const val AUTH_DOWNLOAD = "${AUTH_PATH}download.txt"
    private val apzLogModules = listOf("apz.gesture", "apz.inputqueue", "apz.controller", "apz.eventstate")

    @JvmStatic
    fun lineImageSizes(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity)
        val previous = instrumentation.onUi { preferences.lineLook }
        try {
            instrumentation.onUi { preferences.lineLook = true }
            Run(activity, instrumentation).use { run ->
                val size = android.text.format.Formatter.formatShortFileSize(activity, 340_000L)
                var metadataHeight = 0
                for (known in listOf(true, false)) {
                    run.assets.pictureSizeMode = known
                    val requests = run.assets.sizeHeads
                    run.openContext("image", ContextElement.TYPE_IMAGE)
                    await("the image metadata HEAD") { (run.assets.sizeHeads > requests).takeIf { it } }
                    val label = if (known) "127.0.0.1, $size" else "127.0.0.1"
                    val bounds = Rect().also { run.node(label, ShellR.id.browser_menu_sheet).getBoundsInScreen(it) }
                    check(bounds.height() > 0)
                    if (known) metadataHeight = bounds.height() else {
                        check(bounds.height() == metadataHeight) { "Unknown size must not reserve another line" }
                        instrumentation.onUi {
                            val panel = checkNotNull(findNativePanel(ShellR.id.browser_menu_sheet))
                            check(panel.descendants().filterIsInstance<TextView>().none {
                                it.text.toString().contains(size) ||
                                    it.text.toString() == activity.getString(ShellR.string.b49_unknown_size)
                            })
                        }
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    await("the image sheet to close") {
                        instrumentation.onUi { (findNativePanel(ShellR.id.browser_menu_sheet) == null).takeIf { it } }
                    }
                }
            }
        } finally {
            instrumentation.onUi { preferences.lineLook = previous }
        }
    }

    @JvmStatic
    fun contextMenus(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            // Exercise an unregistered Ask action before the host installs its media observer below.
            instrumentation.onUi { run.tray.menuHost.askAbout = null }
            val link = run.openContext("link", ContextElement.TYPE_NONE)
            check(link.linkUri == LINK && link.textContent == LINK_TEXT)
            run.node(LINK_TEXT, ShellR.id.browser_menu_sheet)
            run.rowsInOrder("Open in new tab", "Open in private tab", "Copy link", "Copy link text", "Share link", "Download link")
            run.noRows("Open in mini browser", "Ask about this link")
            run.click("Copy link text", ShellR.id.browser_menu_sheet)
            run.expectClipboard(LINK_TEXT)
            run.openContext("loading-link", ContextElement.TYPE_NONE)
            check(run.assets.slowServing) { "The context-menu regression must run before page load completes" }
            run.click("Copy link text", ShellR.id.browser_menu_sheet)
            run.expectClipboard(LINK_TEXT)
            val nested = run.openContext("rich-link", ContextElement.TYPE_NONE)
            check(nested.textContent == "<b>Read</b>")
            run.click("Copy link text", ShellR.id.browser_menu_sheet)
            run.expectClipboard(LINK_TEXT)
            val idn = run.openContext("idn-link", ContextElement.TYPE_NONE)
            check(idn.linkUri in setOf("https://bücher.example.test/book", "https://xn--bcher-kva.example.test/book"))
            run.rowsInOrder("Copy link text", "Download link")
            run.click("Copy link text", ShellR.id.browser_menu_sheet)
            run.expectClipboard(LINK_TEXT)
            run.openContext("link", ContextElement.TYPE_NONE)
            val first = instrumentation.onUi { checkNotNull(run.tray.selectedPersonalTab()) }
            run.click("Open in new tab", ShellR.id.browser_menu_sheet)
            run.node("2 tabs")
            check(instrumentation.onUi { run.tray.selectedPersonalTab() == first && activity.title.toString() == run.expectedTitle("link") })
            run.click("2 tabs")
            val cards = run.tabCards(2)
            check(cards.first().isSelected && !cards.last().isSelected)
            check(cards.last().performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("the book opening in a separate Gecko tab") {
                instrumentation.onUi { activity.title.toString() == "Sample book record" }.takeIf { it }
            }
            check(instrumentation.onUi { run.tray.selectedPersonalTab()?.let { it.id != first.id && it.address == LINK } } == true)

            val image = run.openContext("image", ContextElement.TYPE_IMAGE)
            check(image.altText == "Synthetic orange swatch" && image.srcUri == run.assets.swatchUrl)
            check(run.node("Image", ShellR.id.browser_menu_sheet).isHeading)
            run.rowsInOrder("Open image in new tab", "Download image", "Copy image", "Share image", "Search with…")
            run.noRows("Save to Lemma")
            run.click("Search with…", ShellR.id.browser_menu_sheet)
            run.node("Google Lens", ShellR.id.browser_menu_sheet)
            run.rowsInOrder("Google Lens", "Bing", "TinEye", "Yandex")
            val beforeSearch = instrumentation.onUi { run.tray.selectedPersonalTab() }
            run.click("Google Lens", ShellR.id.browser_menu_sheet)
            run.node("Image search requires a public image address")
            check(instrumentation.onUi { run.tray.selectedPersonalTab() } == beforeSearch)
            run.node("2 tabs")

            // The v12 inline provider controls must keep the same private-address rejection.
            val prefs = org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity)
            val oldLook = instrumentation.onUi { prefs.v12Look }
            val oldProvider = instrumentation.onUi { run.tray.menuHost.defaultImageSearch }
            try {
                instrumentation.onUi {
                    prefs.v12Look = true
                    run.tray.menuHost.defaultImageSearch = org.lemma.browser.shell.MenuImageSearchProvider.GOOGLE_LENS
                }
                run.openContext("link", ContextElement.TYPE_NONE)
                checkV12ContextRows(activity, instrumentation, "Link options", listOf(
                    "Open in new tab", "Open in private tab", "Copy link", "Copy link text", "Share link", "Download link",
                ))
                run.backFromSheet()
                run.openContext("image", ContextElement.TYPE_IMAGE)
                checkV12ContextRows(activity, instrumentation, "Image options", listOf(
                    "Open image in new tab", "Download image", "Copy image", "Share image",
                    "Search with Google Lens", "Bing", "TinEye", "Yandex",
                ))
                run.node("Search with Google Lens", ShellR.id.browser_menu_sheet)
                run.node("Bing", ShellR.id.browser_menu_sheet)
                run.node("TinEye", ShellR.id.browser_menu_sheet)
                run.node("Yandex", ShellR.id.browser_menu_sheet)
                val beforeInline = instrumentation.onUi { run.tray.selectedPersonalTab() }
                run.click("Bing", ShellR.id.browser_menu_sheet)
                run.node("Image search requires a public image address")
                check(instrumentation.onUi { run.tray.selectedPersonalTab() } == beforeInline)
            } finally {
                instrumentation.onUi {
                    prefs.v12Look = oldLook
                    run.tray.menuHost.defaultImageSearch = oldProvider
                }
            }

            for (format in listOf("svg-image", "avif-image")) {
                run.openContext(format, ContextElement.TYPE_IMAGE)
                run.click("Download image", ShellR.id.browser_menu_sheet)
                run.downloadPrompt("$format image")
                run.click("CANCEL")
                // Download cancellation and copying are separate assertions on a freshly painted document.
                run.openContext(format, ContextElement.TYPE_IMAGE)
                run.click("Copy image", ShellR.id.browser_menu_sheet)
                run.expectClipboardImage()
            }

            run.load("auth-seed")
            run.openContext("auth-image", ContextElement.TYPE_IMAGE)
            run.click("Copy image", ShellR.id.browser_menu_sheet)
            run.expectClipboardImage()
            check(run.assets.authenticated.contains(AUTH_IMAGE))
            run.openContext("auth-link", ContextElement.TYPE_NONE)
            run.click("Download link", ShellR.id.browser_menu_sheet)
            run.downloadPrompt("authenticated link")
            check(run.assets.authenticated.contains(AUTH_DOWNLOAD))
            run.click("CANCEL")
            run.openContext("protected-link", ContextElement.TYPE_NONE)
            run.click("Download link", ShellR.id.browser_menu_sheet)
            run.node("Could not save the download.")
            check(!run.hasNode("Download file?"))
            run.openContext("attachment-link", ContextElement.TYPE_NONE)
            run.click("Open in new tab", ShellR.id.browser_menu_sheet)
            run.node("3 tabs")
            run.click("3 tabs")
            check(run.tabCards(3).last().performAction(AccessibilityNodeInfo.ACTION_CLICK))
            run.node("Could not save the download.")
            await("the protected attachment response") { run.assets.served.contains("b30-attachment.bin").takeIf { it } }
            check(!run.hasNode("Download file?"))

            val audio = run.openContext("audio", ContextElement.TYPE_AUDIO)
            check(audio.srcUri == TONE)
            check(run.node("Audio", ShellR.id.browser_menu_sheet).isHeading)
            run.noRows("Ask about this moment")
            run.rowsInOrder("Save this moment", "Save options…", "Copy media address", "Loop", "Show controls")
            run.click("Copy media address", ShellR.id.browser_menu_sheet)
            run.expectClipboard(TONE)

            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            run.expectSaveOptions("Save options…", ShellR.id.browser_menu_sheet)
            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            run.click("Loop", ShellR.id.browser_menu_sheet)
            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            check(run.expose("Loop", ShellR.id.browser_menu_sheet).isChecked)
            run.click("Show controls", ShellR.id.browser_menu_sheet)
            run.expectPlayback(playing = false)
            run.expectSaveOptions("Save options", ShellR.id.browser_media_controls_panel)
            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            check(run.expose("Show controls", ShellR.id.browser_menu_sheet).isChecked)
            run.click("Show controls", ShellR.id.browser_menu_sheet)
            // Gecko rechecks the media target before the shell removes the native controls.
            await("the media controls panel to close") {
                instrumentation.onUi { run.tray.findViewById<View>(ShellR.id.browser_media_controls_panel) == null }
                    .takeIf { it && !run.hasNode("Hide controls") }
            }
            check(!run.hasNode("Hide controls"))
            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            check(!run.expose("Show controls", ShellR.id.browser_menu_sheet).isChecked)
            run.click("Show controls", ShellR.id.browser_menu_sheet)
            run.click("Play", ShellR.id.browser_media_controls_panel)
            run.expectPlayback(playing = true)
            run.click("Pause", ShellR.id.browser_media_controls_panel)
            run.expectPlayback(playing = false)
            run.click("Hide controls", ShellR.id.browser_media_controls_panel)
            run.openContext("audio", ContextElement.TYPE_AUDIO, navigate = false)
            run.checkPictureInPicture()

            run.attachMediaObserver()
            for (target in listOf("stream", "protected")) {
                val video = run.openContext(target, ContextElement.TYPE_VIDEO)
                check(run.node("Video", ShellR.id.browser_menu_sheet).isHeading)
                val source = video.srcUri
                if (target == "protected") {
                    check(source == run.assets.protectedUrl) { "Gecko reported $source for the encrypted MP4" }
                    await("Gecko requesting the encrypted MP4") { run.assets.served.contains("b30-protected.mp4").takeIf { it } }
                } else {
                    check(source.isNullOrEmpty() || source.startsWith("blob:"))
                    run.node("127.0.0.1", ShellR.id.browser_menu_sheet)
                }
                run.noRows("Copy media address")
                run.rowsInOrder("Save this moment", "Save options…")
                run.click("Ask about this moment", ShellR.id.browser_menu_sheet)
                val result = run.mediaActions.poll(10, TimeUnit.SECONDS)
                check(result != null && result.context.url == run.url(target) && result.context.mediaPositionSeconds != null)
                if (target == "stream") check(result.context.mediaSource == MenuMediaSource.STREAM)
                else check(result.context.mediaSource != MenuMediaSource.DIRECT_FILE)
            }

            // The real canvas video must enter Gecko fullscreen before Android PiP can shrink the activity.
            run.openContext("stream", ContextElement.TYPE_VIDEO)
            run.checkPictureInPicture()
            // Retain the original post-media reproduction in case earlier actions affect input state.
            run.enableInputLogging()
            checkRepeatedImageContext(run)
        }

    @JvmStatic
    fun imageProvenance(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            val previous = instrumentation.onUi {
                val host = run.tray.menuHost
                val find = checkNotNull(host.findImageSource) { "Canary did not install the B30 image hook" }
                host.askAbout.also {
                    host.askAbout = { request -> B37ImageFixture.showEntries(activity) { find(request.context) } }
                }
            }
            try {
                checkImageProvenancePrompts(run)
            } finally {
                instrumentation.onUi { run.tray.menuHost.askAbout = previous }
            }
        }

    private fun checkImageProvenancePrompts(run: Run) {
        run.openContext("image", ContextElement.TYPE_IMAGE)
        run.click("Find where this image comes from", ShellR.id.browser_menu_sheet)
        run.node("Search with Google Lens? This uploads the image to Google.")
        run.click("Skip upload")
        run.node("Original source unconfirmed")
        run.click("Close")

        run.openContext("svg-image", ContextElement.TYPE_IMAGE)
        run.click("Ask about this image", ShellR.id.browser_menu_sheet)
        run.click("Where is this from")
        run.node("Search with Google Lens? This uploads the image to Google.")
        run.click("Skip upload")
        run.click("Close")

        run.openContext("avif-image", ContextElement.TYPE_IMAGE)
        run.click("Ask about this image", ShellR.id.browser_menu_sheet)
        run.click("Image")
        run.node("Search with Google Lens? This uploads the image to Google.")
        run.click("Skip upload")
        run.click("Close")
    }

    @JvmStatic
    fun repeatedImageContext(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            run.enableInputLogging()
            checkRepeatedImageContext(run)
        }

    private fun checkRepeatedImageContext(run: Run) {
        // Keep the same document throughout the owner's download cancellation and second press.
        run.openContext("svg-image", ContextElement.TYPE_IMAGE)
        run.click("Download image", ShellR.id.browser_menu_sheet)
        run.downloadPrompt("repeated SVG image")
        run.click("CANCEL")
        run.openContext("svg-image", ContextElement.TYPE_IMAGE, navigate = false)
        run.click("Copy image", ShellR.id.browser_menu_sheet)
        run.expectClipboardImage()
    }

    @JvmStatic
    fun ordinaryAttachment(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            run.load("auth-seed")
            run.load("gzip-link")
            run.click("Download fixture gzip export")
            run.downloadPrompt("ordinary gzip attachment")
            check(!run.assets.authCookieOutsidePath) { "The B30 cookie reached a URL outside $AUTH_PATH" }
            run.click("CANCEL")
        }

    @JvmStatic
    fun menuOnNativeHome(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            run.click("Menu")
            run.click("New tab", ShellR.id.browser_menu_sheet)
            await("B28's new tab omnibox") {
                instrumentation.onUi { activity.findViewById<View>(ShellR.id.omnibox_overlay)?.isShown }.takeIf { it == true }
            }
            instrumentation.onUi {
                check(run.tray.handleBack())
                check(activity.findViewById<View>(ShellR.id.new_tab_search).isShown)
                check(run.tray.descendants().none { it is GeckoView && it.isShown })
            }
            val requests = LinkedBlockingQueue<Int>()
            instrumentation.onUi { run.tray.menuHost.clearData = { requests.add(it) } }
            run.click("Menu")
            run.click("Last 15 minutes", ShellR.id.browser_menu_sheet)
            check(requests.poll(10, TimeUnit.SECONDS) == 15) { "The native home menu did not dispatch to its live host" }
            await("the native home regaining focus") { instrumentation.onUi { activity.hasWindowFocus() }.takeIf { it } }
            val prefs = org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity)
            val original = instrumentation.onUi { prefs.v12Look }
            try {
                instrumentation.onUi {
                    prefs.v12Look = true
                    check(activity.findViewById<View>(ShellR.id.browser_menu).performClick())
                }
                val sheet = await("the native home v12 menu") {
                    instrumentation.onUi { findNativePanel(ShellR.id.browser_menu_sheet) }
                }
                instrumentation.onUi {
                    val download = sheet.descendants().filterIsInstance<ImageButton>().single {
                        it.spokenLabel() == activity.getString(ShellR.string.b47b_download_page)
                    }
                    check(!download.isEnabled) { "Download is enabled without a downloadable page" }
                    // Programmatic activation must not bypass the disabled slot and close the menu.
                    download.performClick()
                    check(sheet.isShown)
                }
                run.backFromSheet()
            } finally {
                instrumentation.onUi { prefs.v12Look = original }
            }
        }

    @JvmStatic
    fun bookmarkIdentity(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            run.load("link")
            val url = run.url("link")
            val moved = "$url&edited=1"
            val path = File(activity.noBackupFilesDir, "lemma-browsing.db").absolutePath
            val database = Room.databaseBuilder(activity, HistoryDatabase::class.java, path)
                .addMigrations(HistoryDatabase.MIGRATION_1_2, HistoryDatabase.MIGRATION_2_3).build()
            val dao = database.history()
            try {
                // Migrated bookmarks keep the original URL as their ID when the Library edits the address.
                dao.bookmark(Bookmark(url, "Original", 100L))
                dao.editBookmark(url, "Moved", moved)
                run.click("Menu")
                await("the star for the original address") {
                    run.expose("Bookmark", ShellR.id.browser_menu_sheet).takeIf {
                        it.isEnabled && it.stateDescription.toString() == "Not bookmarked"
                    }
                }
                run.click("Bookmark", ShellR.id.browser_menu_sheet)
                run.node("Saved to Bookmarks")
                val saved = checkNotNull(dao.bookmarkByAddress(url))
                check(saved.id != url && dao.bookmarkByAddress(moved)?.id == url)
                dao.markBookmarkOpened(saved.id, 200L)
                run.click("Edit")
                val dialog = await("the bookmark editor") {
                    instrumentation.onUi { findNativePanel(android.R.id.button1)?.rootView }
                }
                instrumentation.onUi {
                    dialog.descendants().filterIsInstance<EditText>().single().setText("Renamed")
                    check(dialog.findViewById<View>(android.R.id.button1).performClick())
                }
                val renamed = await("the saved bookmark title") { dao.bookmarkByAddress(url)?.takeIf { it.title == "Renamed" } }
                check(renamed.id == saved.id && renamed.lastOpenedAt == 200L)
                check(dao.bookmarkByAddress(moved)?.title == "Moved")
            } finally {
                dao.removeBookmark(url)
                dao.removeBookmark(moved)
                database.close()
            }
        }

    @JvmStatic
    fun tabMenuActions(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            val groupName = "B30 fixture study group"
            val bookTitle = "Sample book record"
            val bookUrl = "$ORIGIN/book.html"
            val openerId = instrumentation.onUi {
                checkNotNull(run.tray.tabGroups).create(groupName, TabGroupColour.BLUE)
                checkNotNull(run.tray.selectedPersonalTab()).id
            }
            check(run.openContext("group-link", ContextElement.TYPE_NONE).linkUri == bookUrl)
            run.click("Open in new tab in group", ShellR.id.browser_menu_sheet)
            run.node(groupName)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            run.node("1 tab")
            check(instrumentation.onUi { run.tray.selectedPersonalTab()?.id == openerId })
            run.openContext("group-link", ContextElement.TYPE_NONE, navigate = false)
            run.click("Open in new tab in group", ShellR.id.browser_menu_sheet)
            run.click(groupName)
            if (!run.switcherAfterDialog("the group picker closing")) run.click("2 tabs")
            val group = run.node("$groupName, group actions, 1 tab")
            if (group.stateDescription?.toString() == "Expanded") run.click("Collapse $groupName")
            run.tabCards(1)
            instrumentation.onUi {
                val ungrouped = run.tray.descendants().single { it.id == ShellR.id.tab_switcher_tab && it.isShown }
                check(ungrouped.tag == openerId) { "The opened link must belong to the group and the opener must stay outside it" }
            }
            run.click("Expand $groupName")
            run.tabCards(2)
            instrumentation.onUi {
                val card = run.tray.descendants().single {
                    it.id == ShellR.id.tab_switcher_tab && it.isShown && it.tag != openerId
                }
                check(card.performClick()) { "Could not open the grouped link card" }
            }
            val openedTab = await("the grouped link opening in Gecko") {
                instrumentation.onUi {
                    run.tray.selectedPersonalTab()?.takeIf {
                        it.id != openerId && it.address == bookUrl && activity.title.toString() == bookTitle
                    }
                }
            }

            run.click("2 tabs")
            run.click("Close $bookTitle")
            run.tabCards(1)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            run.click("Menu")
            run.click("Recent tabs", ShellR.id.browser_menu_sheet)
            run.click("Restore $bookTitle")
            if (run.switcherAfterDialog("the Recent tabs dialog closing")) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            await("Recent tabs restoring the same tab") {
                instrumentation.onUi {
                    run.tray.selectedPersonalTab()?.takeIf { it.id == openedTab.id && it.address == bookUrl }
                }
            }
            run.click("Menu")
            run.click("Back to workspace", ShellR.id.browser_menu_sheet)
            await("Back to workspace leaving the Personal browser") {
                instrumentation.onUi { activity.isFinishing || activity.isDestroyed }.takeIf { it }
            }
        }

    @JvmStatic
    fun accessibility(activity: MainActivity, instrumentation: Instrumentation) =
        Run(activity, instrumentation).use { run ->
            run.load("link")
            run.load("image")
            run.goBackToLink()
            checkMoreToolsBack(activity, instrumentation)
            run.checkPendingBookmark()
            run.rowsInOrder("Forward", "Bookmark", "Download page", "Site information", "Reload", "New tab",
                "Bookmarks", "History", "Downloads", "Reading list", "Find in page", "Desktop site", "Last 15 minutes")
            run.noRows("Watch with Claude", "Let Claude drive")
            await("the initial bookmark state") {
                run.expose("Bookmark", ShellR.id.browser_menu_sheet).takeIf { it.isEnabled && it.stateDescription.toString() == "Not bookmarked" }
            }
            run.expandSheet()
            run.checkNativeActions(ShellR.id.browser_menu_sheet)
            val desktop = run.expose("Desktop site", ShellR.id.browser_menu_sheet)
            check(desktop.isCheckable && !desktop.isChecked) { "The desktop site switch has the wrong TalkBack state" }
            run.click("Bookmark", ShellR.id.browser_menu_sheet)
            run.node("Saved to Bookmarks")
            run.node("Edit")
            run.click("Menu")
            await("the bookmarked TalkBack state") {
                run.expose("Bookmark", ShellR.id.browser_menu_sheet).stateDescription.toString().takeIf { it == "Bookmarked" }
            }
            run.click("Bookmark", ShellR.id.browser_menu_sheet)
            run.click("Menu")
            await("the restored TalkBack bookmark state") {
                run.expose("Bookmark", ShellR.id.browser_menu_sheet).stateDescription.toString().takeIf { it == "Not bookmarked" }
            }
            run.click("Last 15 minutes", ShellR.id.browser_menu_sheet)
            val range = activity.getString(ShellR.string.library_label_value,
                activity.getString(ShellR.string.library_time_range), activity.getString(ShellR.string.library_last_15_minutes))
            run.node(range)
            run.click(activity.getString(ShellR.string.library_back))

            val deleteRequests = LinkedBlockingQueue<Int>()
            instrumentation.onUi { run.tray.menuHost.clearData = { deleteRequests.add(it) } }
            run.click("Menu")
            run.click("Last 15 minutes", ShellR.id.browser_menu_sheet)
            check(deleteRequests.poll(10, TimeUnit.SECONDS) == 15)

            run.openContext("link", ContextElement.TYPE_NONE, navigate = false)
            run.checkNativeActions(ShellR.id.browser_menu_sheet)
            run.backFromSheet()
            run.openContext("image", ContextElement.TYPE_IMAGE)
            run.checkNativeActions(ShellR.id.browser_menu_sheet)
            run.backFromSheet()
            run.attachMediaObserver()
            run.openContext("audio", ContextElement.TYPE_AUDIO)
            run.checkNativeActions(ShellR.id.browser_menu_sheet)
            run.backFromSheet()
            run.openContext("stream", ContextElement.TYPE_VIDEO)
            run.checkNativeActions(ShellR.id.browser_menu_sheet)
            run.backFromSheet()

            val cards = LinkedBlockingQueue<MenuQuote>()
            val highlights = LinkedBlockingQueue<MenuQuote>()
            val asks = LinkedBlockingQueue<MenuAskRequest>()
            instrumentation.onUi {
                run.tray.menuHost.askAbout = null
                run.tray.menuHost.makeCard = { cards.add(it) }
                run.tray.menuHost.highlight = { highlights.add(it) }
            }
            run.load("selection")
            run.checkSelection()
            instrumentation.onUi { run.tray.menuHost.askAbout = { asks.add(it) } }
            run.click("Make a card", ShellR.id.browser_selection_toolbar)
            run.expectQuote(cards)
            check(highlights.isEmpty() && asks.isEmpty())
            run.checkSelection(withAsk = true)
            run.click("Highlight", ShellR.id.browser_selection_toolbar)
            run.expectQuote(highlights)
            check(cards.isEmpty() && asks.isEmpty())
            run.checkSelection(withAsk = true)
            run.click("Explain", ShellR.id.browser_selection_toolbar)
            val explained = asks.poll(10, TimeUnit.SECONDS)
            check(explained != null && explained.intent == MenuAskIntent.EXPLAIN && explained.context.quote == QUOTE)

            instrumentation.onUi { PrivateTabsActivity.open(activity, LINK) }
            try {
                run.expectPrivateMarker("Temporary marker unset", timeoutMs = 60_000)
                check(PersonalTabsFixture.findControl(instrumentation, "Set temporary tab marker", true, 15_000, null)) {
                    "Could not mark the live Private document"
                }
                run.expectPrivateMarker("Temporary marker set")
                run.click("Menu")
                run.node("New tab", ShellR.id.browser_menu_sheet)
                val rows = run.privateMenuLabels()
                check(listOf("Bookmarks", "History", "Downloads", "Reading list", "Recent tabs", "Watch with Claude", "Pinned answers", "Settings")
                    .none { it in rows }) { "Private menu leaked personal actions $rows" }
                run.click("Back to workspace")
                await("the private menu returning to the personal workspace") {
                    instrumentation.onUi { activity.hasWindowFocus() }.takeIf { it }
                }
                instrumentation.onUi { PrivateTabsActivity.openSwitcher(activity, "about:blank") }
                val closeLabel = activity.getString(ShellR.string.close_tab, "Sample book record")
                val close = run.privateSwitcherControl(ShellR.id.tab_switcher_close_tab) { it.spokenLabel() == closeLabel }
                check(close.isEnabled && close.isClickable) { "The retained tab's Close button is unavailable at 200% text" }
                val card = run.privateSwitcherControl(ShellR.id.tab_switcher_tab) { it.isSelected }
                check(card.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not reopen the retained Private tab" }
                // The marker lives only in this page instance. Recreating the tab or reloading it clears the marker.
                run.expectPrivateMarker("Temporary marker set")
                val tabs = await("the Private toolbar's tab switcher button") { run.visibleControl(ShellR.id.browser_tabs) }
                check(tabs.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not reopen the Private switcher" }
                check(run.privateSwitcherControl(ShellR.id.tab_switcher_close_tab) { it.spokenLabel() == closeLabel }
                    .performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not close the Private fixture tab" }
            } finally {
                if (!instrumentation.onUi { activity.hasWindowFocus() }) {
                    if (run.privateMenuIsOpen()) instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                }
            }
        }

    /** The v12 context sheets retain their ordered actions and headings (frames v9-b06 and v9-b07). */
    private fun checkV12ContextRows(activity: MainActivity, instrumentation: Instrumentation, title: String, expected: List<String>) {
        val sheet = await("the $title context sheet") {
            instrumentation.onUi { findNativePanel(ShellR.id.browser_menu_sheet) }
        }
        instrumentation.onUi {
            check((sheet.parent as View).descendants().filterIsInstance<TextView>().any { it.isShown && it.text.toString() == title })
            val rows = sheet.descendants().filter { it.isShown && it.isClickable && it.spokenLabel() in expected }.toList()
            check(rows.map { it.spokenLabel() } == expected) { "Incorrect $title order: ${rows.map { it.spokenLabel() }}" }
            val minimum = (48 * activity.resources.displayMetrics.density).roundToInt()
            check(rows.all { it.width >= minimum && it.height >= minimum }) { "$title has a target below 48dp" }
            val headLabels = listOf(activity.getString(ShellR.string.browser_menu_close),
                activity.getString(ShellR.string.browser_menu_expand))
            val headActions = (sheet.parent as View).descendants().filter {
                it.isShown && it.isClickable && it.spokenLabel() in headLabels
            }.toList()
            check(headActions.size == headLabels.size && headActions.all { it.width >= minimum && it.height >= minimum }) {
                "$title has a header target below 48dp"
            }
        }
    }

    /** R19: both Back paths stay in the same window, and a second system Back closes it. */
    private fun checkMoreToolsBack(activity: MainActivity, instrumentation: Instrumentation) {
        val preferences = org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity)
        val original = instrumentation.onUi { preferences.v12Look }
        val host = instrumentation.onUi { activity.tray.menuHost }
        val originalDrive = instrumentation.onUi { host.letClaudeDrive }
        val more = activity.getString(ShellR.string.b47b_more_tools)
        val back = activity.getString(ShellR.string.b47b_menu_back)
        val id = ShellR.id.browser_menu_sheet
        fun currentSheet() = await("the v12 menu") { instrumentation.onUi { findNativePanel(id) } }
        fun selectMore(sheet: View) = instrumentation.onUi {
            val row = sheet.descendants().single { it.isShown && it.isClickable && it.spokenLabel() == more }
            row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
            check(row.performClick()) { "More tools did not accept activation" }
        }
        fun assertNoDriveEntry(sheet: View) {
            val labels = sheet.descendants().filter { it.isShown && it.isClickable }.map { it.spokenLabel() }.toList()
            check("Let Claude drive" !in labels) { "Walk step 26: Drive is still reachable from the v12 overflow" }
        }
        fun assertSecondPage(sheet: View) = instrumentation.onUi {
            assertNoDriveEntry(sheet)
            check(findNativePanel(id) === sheet) { "More tools opened another sheet" }
            check(sheet.descendants().any { it.isShown && it.isClickable && it.spokenLabel() == "Zoom" })
            check(sheet.descendants().none { it.isShown && it.isClickable && it.spokenLabel() == "New tab" })
        }
        fun assertFirstPage(sheet: View) = instrumentation.onUi {
            assertNoDriveEntry(sheet)
            check(findNativePanel(id) === sheet) { "Back dismissed or replaced the menu" }
            check(sheet.descendants().any { it.isShown && it.isClickable && it.spokenLabel() == more })
            check(sheet.descendants().any { it.isShown && it.isClickable && it.spokenLabel() == "New tab" })
            check(sheet.descendants().none { it.isShown && it.isClickable && it.spokenLabel() == "Zoom" })
        }
        try {
            instrumentation.onUi {
                host.letClaudeDrive = { error("Drive must be started from the Companion under v12") }
                preferences.v12Look = true
                check(activity.findViewById<View>(ShellR.id.browser_menu).performClick())
            }
            val sheet = currentSheet()
            assertFirstPage(sheet)
            selectMore(sheet)
            instrumentation.waitForIdleSync()
            assertSecondPage(sheet)
            instrumentation.onUi {
                val arrow = (sheet.parent as View).descendants().single { it.isShown && it.spokenLabel() == back }
                val minimum = (48 * activity.resources.displayMetrics.density).roundToInt()
                check(arrow.width >= minimum && arrow.height >= minimum)
                check(arrow.performClick())
            }
            instrumentation.waitForIdleSync()
            assertFirstPage(sheet)
            selectMore(sheet)
            instrumentation.waitForIdleSync()
            assertSecondPage(sheet)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            instrumentation.waitForIdleSync()
            assertFirstPage(sheet)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("second Back dismissing the v12 menu") {
                instrumentation.onUi { findNativePanel(id) == null && activity.hasWindowFocus() }.takeIf { it }
            }
            instrumentation.onUi {
                preferences.v12Look = false
                check(activity.findViewById<View>(ShellR.id.browser_menu).performClick())
            }
            val legacy = currentSheet()
            instrumentation.onUi {
                check(legacy.descendants().any { it.isShown && it.isClickable && it.spokenLabel() == "Let Claude drive" }) {
                    "Flag-off overflow lost the registered Drive action"
                }
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("legacy menu dismissing") {
                instrumentation.onUi { findNativePanel(id) == null && activity.hasWindowFocus() }.takeIf { it }
            }
        } finally {
            instrumentation.onUi {
                host.letClaudeDrive = originalDrive
                preferences.v12Look = original
            }
        }
    }

    @JvmStatic
    fun visibleControlLabels(instrumentation: Instrumentation): List<String> =
        instrumentation.uiAutomation.rootInActiveWindow?.descendants()?.take(192)
            ?.filter { it.isVisibleToUser && it.isClickable }?.map { it.spokenLabel() }
            ?.filter(String::isNotBlank)?.distinct()?.take(16)?.toList().orEmpty()

    // A title and text can precede onPageStop. The sheet snapshots its actions when it opens.
    @JvmStatic
    fun awaitPrintablePage(activity: MainActivity, instrumentation: Instrumentation, address: String) {
        await("the selected Personal document to finish loading for Print") {
            instrumentation.onUi {
                val tray = activity.tray
                tray.selectedPersonalTab()?.takeIf { page ->
                    page.address == address && tray.menuRegistry.isAvailable(
                        MenuIds.Print, MenuContext(MenuTarget.PAGE, isPrivate = false, url = page.address),
                    )
                }
            }
        }
    }

    @JvmStatic
    fun clickPageMenuItem(instrumentation: Instrumentation, label: String) {
        await("the native menu row $label") { exposePageMenuItem(instrumentation, label) }
        val node = await("the visible menu row $label") {
            instrumentation.uiAutomation.rootInActiveWindow?.descendants()
                ?.firstOrNull { it.isVisibleToUser && it.spokenLabel() == label }
        }
        check(node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not activate $label" }
        FixtureTest.awaitFixtureIdle(instrumentation, "select menu item $label")
    }

    internal fun exposePageMenuItem(instrumentation: Instrumentation, label: String): View? = instrumentation.onUi {
        findNativePanel(ShellR.id.browser_menu_sheet)?.actions()?.firstOrNull { it.spokenLabel() == label }?.also { row ->
            row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true)
        }
    }

    internal fun clickDialogButton(instrumentation: Instrumentation, label: String) {
        val button = await("the Android dialog button $label") {
            instrumentation.uiAutomation.rootInActiveWindow?.descendants()?.firstOrNull {
                it.isVisibleToUser && it.className?.toString() == Button::class.java.name &&
                    it.text?.toString()?.equals(label, ignoreCase = true) == true
            }
        }
        check(button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not activate dialog button $label" }
        instrumentation.waitForIdleSync()
    }

    @JvmStatic
    fun largeText(instrumentation: Instrumentation): AutoCloseable {
        val context = instrumentation.targetContext
        val prior = Settings.System.getString(context.contentResolver, Settings.System.FONT_SCALE)?.toFloatOrNull()
        fun applyScale(value: Float?) {
            val command = if (value == null) "settings delete system font_scale" else "settings put system font_scale $value"
            instrumentation.uiAutomation.executeShellCommand(command).use {
                await("Android font scale " + (value ?: 1f)) {
                    val saved = Settings.System.getString(context.contentResolver, Settings.System.FONT_SCALE)?.toFloatOrNull()
                    val scale = context.resources.configuration.fontScale
                    scale.takeIf { saved == value && it == (value ?: 1f) }
                }
            }
        }
        val restore = AutoCloseable { applyScale(prior) }
        try {
            applyScale(2f)
        } catch (error: Throwable) {
            runCatching(restore::close).exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        return restore
    }

    @JvmStatic
    fun nativeInputLogging(): AutoCloseable {
        val previous = Os.getenv("MOZ_LOG")
        val modules = listOfNotNull(previous?.takeIf { it.isNotBlank() }, "timestamp") + apzLogModules.map { "$it:4" }
        Os.setenv("MOZ_LOG", modules.joinToString(","), true)
        return AutoCloseable {
            if (previous == null) Os.unsetenv("MOZ_LOG") else Os.setenv("MOZ_LOG", previous, true)
        }
    }

    @OptIn(markerClass = [ExperimentalGeckoViewApi::class])
    private fun runtimeInputLogging(instrumentation: Instrumentation, session: GeckoSession): AutoCloseable {
        val settings = instrumentation.onUi {
            val method = GeckoSession::class.java.getDeclaredMethod("getRuntime").apply { isAccessible = true }
            (method.invoke(session) as GeckoRuntime).settings
        }
        val originalConsole = settings.consoleOutputEnabled
        val userBranch = GeckoPreferenceController.PREF_BRANCH_USER
        // Android starts GPU and content processes as services, so the parent environment alone cannot trace them.
        val changes = apzLogModules.map { SetGeckoPreference.setIntPref("logging.$it", 4, userBranch) } + listOf(
            SetGeckoPreference.setStringPref("geckoview.logging", "Debug", userBranch),
            SetGeckoPreference.setBoolPref("consoleservice.logcat", true, userBranch),
        )
        val previous = checkNotNull(instrumentation.onUi {
            GeckoPreferenceController.getGeckoPrefs(changes.map { it.pref })
        }.poll(10_000))
        check(previous.map { it.pref }.toSet() == changes.map { it.pref }.toSet())

        fun setLoggingPrefs(prefs: List<SetGeckoPreference<*>>) {
            if (prefs.isEmpty()) return
            val result = instrumentation.onUi { GeckoPreferenceController.setGeckoPrefs(prefs) }.poll(10_000)
            check(prefs.all { result?.get(it.pref) == true }) { "Gecko did not apply the input logging preferences" }
        }

        val restore = AutoCloseable {
            try {
                val clearing = instrumentation.onUi {
                    previous.filter { it.userValue == null }.map { GeckoPreferenceController.clearGeckoUserPref(it.pref) }
                }
                setLoggingPrefs(previous.mapNotNull { pref ->
                    when (val value = pref.userValue) {
                        is Int -> SetGeckoPreference.setIntPref(pref.pref, value, userBranch)
                        is String -> SetGeckoPreference.setStringPref(pref.pref, value, userBranch)
                        is Boolean -> SetGeckoPreference.setBoolPref(pref.pref, value, userBranch)
                        else -> null
                    }
                })
                clearing.forEach { it.poll(10_000) }
            } finally {
                instrumentation.onUi { settings.setConsoleOutputEnabled(originalConsole) }
            }
        }
        try {
            instrumentation.onUi { settings.setConsoleOutputEnabled(true) }
            setLoggingPrefs(changes)
        } catch (error: Throwable) {
            runCatching(restore::close).exceptionOrNull()?.let(error::addSuppressed)
            throw error
        }
        return restore
    }

    private fun shell(instrumentation: Instrumentation, command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private class Run(private val activity: MainActivity, private val instrumentation: Instrumentation) : AutoCloseable {
        private val automation = instrumentation.uiAutomation
        private val originalFlags = automation.serviceInfo.flags
        val assets = Assets(instrumentation)
        val mediaActions = LinkedBlockingQueue<MenuAskRequest>()
        private val selections = LinkedBlockingQueue<String>()
        private var selectionCallbacks = 0
        private var selectionObserver: GeckoSession.SelectionActionDelegate? = null
        private var detachSelectionObserver: (() -> Unit)? = null
        private var restoreInputLogging: AutoCloseable? = null
        private var lastGesture: List<B3TouchFixture.Delivery> = emptyList()
        private val recentGestures = ArrayDeque<List<B3TouchFixture.Delivery>>()
        private var navigationSequence = 0
        private val navigationEpochs = mutableMapOf<String, Int>()
        val tray = instrumentation.onUi { activity.tray }
        init {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
        }

        override fun close() {
            try {
                try {
                    restoreInputLogging?.close()
                } finally {
                    instrumentation.onUi { detachSelectionObserver?.invoke() }
                }
            } finally {
                try {
                    assets.close()
                } finally {
                    automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
                }
            }
        }

        fun enableInputLogging() {
            val session = instrumentation.onUi { checkNotNull(gecko().session) }
            restoreInputLogging = runtimeInputLogging(instrumentation, session)
        }

        fun url(target: String) = if (target == "auth-seed") assets.seedUrl else
            "$ORIGIN/b9-media.html?b30=$target&assets=${assets.port}" + (navigationEpochs[target]?.let { "&epoch=$it" } ?: "")

        fun expectedTitle(target: String) = "Fixture context $target" + (navigationEpochs[target]?.let { " $it" } ?: "")

        fun load(target: String) {
            // A repeated URL/title cannot prove that Gecko painted the newly requested document.
            if (target != "auth-seed") navigationEpochs[target] = ++navigationSequence
            instrumentation.onUi {
                tray.openOmnibox()
                val address = activity.findViewById<EditText>(ShellR.id.browser_address)
                address.setText(url(target))
                address.onEditorAction(EditorInfo.IME_ACTION_GO)
            }
            awaitTitle(target)
        }

        fun goBackToLink() {
            instrumentation.onUi { checkNotNull(gecko().session).goBack() }
            awaitTitle("link")
        }

        private fun awaitTitle(target: String) {
            await("Gecko painting $target") {
                instrumentation.onUi { activity.title.toString() == expectedTitle(target) }.takeIf { it }
            }
        }

        fun openContext(target: String, type: Int, navigate: Boolean = true): ContextElement {
            if (navigate) load(target)
            val observed = LinkedBlockingQueue<ContextElement>()
            val (session, delegate) = instrumentation.onUi {
                val session = gecko().session ?: error("No active Gecko session")
                val delegate = checkNotNull(session.contentDelegate)
                // Observe the Gecko callback and forward it to the live shell delegate.
                session.contentDelegate = forwarding(GeckoSession.ContentDelegate::class.java, delegate, object : GeckoSession.ContentDelegate {
                    override fun onContextMenu(session: GeckoSession, screenX: Int, screenY: Int, element: ContextElement) {
                        observed.add(element)
                        delegate.onContextMenu(session, screenX, screenY, element)
                    }
                })
                session to delegate
            }
            try {
                val before = inputDetails()
                longPressPage()
                val element = observed.poll(15, TimeUnit.SECONDS) ?: run {
                    val trace = shell(instrumentation, "logcat -d -v brief").lineSequence().filter {
                        "B30_INPUT" in it || "apz.gesture" in it || "apz.inputqueue" in it || "apz.controller" in it || "apz.eventstate" in it ||
                            "ContentDelegateChild" in it && "contextmenu" in it || "Adding debug configuration" in it
                    }.toList().takeLast(180).joinToString("\n")
                    error("Gecko did not send onContextMenu for $target; recent native touches=$recentGestures; " +
                        "before=$before; after=${inputDetails()};\n$trace")
                }
                check(element.type == type) { "Gecko context type for $target was ${element.type}, expected $type" }
                nativePanel(ShellR.id.browser_menu_sheet)
                return element
            } finally {
                instrumentation.onUi { session.contentDelegate = delegate }
            }
        }

        fun attachMediaObserver() = instrumentation.onUi {
            tray.menuHost.askAbout = { mediaActions.add(it) }
        }

        private data class SelectionSurface(
            val view: GeckoView, val session: GeckoSession, val width: Int, val height: Int,
            val screenX: Float, val screenY: Float,
        )

        private fun selectionSurface(): SelectionSurface? {
            if (findNativePanel(ShellR.id.browser_selection_toolbar) != null ||
                findNativePanel(ShellR.id.browser_menu_sheet) != null ||
                activity.title.toString() != expectedTitle("selection") || !activity.hasWindowFocus()) return null
            val view = tray.descendants().filterIsInstance<GeckoView>().singleOrNull { it.isShown } ?: return null
            val session = view.session ?: return null
            if (!session.isOpen || !view.hasWindowFocus() || !view.hasFocus() || !view.isLaidOut || view.isLayoutRequested ||
                view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) != false) return null
            val point = pressPoint(view)
            return SelectionSurface(view, session, view.width, view.height, point[0], point[1])
        }

        fun checkSelection(withAsk: Boolean = false) {
            // The page's two animation frames establish its title, not the Android focus
            // or surface transform after closing the previous menu and the omnibox.
            instrumentation.onUi { gecko().requestFocus() }
            var previous: SelectionSurface? = null
            val ready = await("the selection page to regain focus with a stable press point and no toolbar or keyboard") {
                val current = instrumentation.onUi { selectionSurface() }
                val stable = current?.takeIf { it == previous }
                previous = current
                stable
            }
            instrumentation.onUi {
                if (detachSelectionObserver == null) {
                    val session = ready.session
                    val delegate = checkNotNull(session.selectionActionDelegate)
                    val observer = forwarding(GeckoSession.SelectionActionDelegate::class.java, delegate, object : GeckoSession.SelectionActionDelegate {
                        override fun onShowActionRequest(session: GeckoSession, selection: GeckoSession.SelectionActionDelegate.Selection) {
                            selectionCallbacks++
                            if (selection.text.isNotBlank()) selections.add(selection.text)
                            delegate.onShowActionRequest(session, selection)
                        }
                    })
                    session.selectionActionDelegate = observer
                    selectionObserver = observer
                    detachSelectionObserver = {
                        if (session.isOpen && session.selectionActionDelegate === observer) session.selectionActionDelegate = delegate
                    }
                }
                check(ready.session.selectionActionDelegate === selectionObserver) { "Selection observer was replaced" }
                selectionCallbacks = 0
                selections.clear()
            }
            val started = SystemClock.uptimeMillis()
            longPressPage(ready)
            val quote = selections.poll(15, TimeUnit.SECONDS)
            check(quote == QUOTE) {
                val state = instrumentation.onUi {
                    "callbacks=$selectionCallbacks observer=${ready.session.selectionActionDelegate === selectionObserver} " +
                        "attached=${ready.view.session === ready.session} focus=${ready.view.hasFocus()} window=${activity.hasWindowFocus()}"
                }
                "Gecko selection mismatch after ${SystemClock.uptimeMillis() - started} ms, nonblank=${quote != null} " +
                    "touches=${lastGesture.take(8).map { it.action }} $state"
            }
            if (withAsk) {
                rowsInOrder("Copy", "Search", "Ask", "Explain", "Define", "Highlight", "Make a card", "Share", "Select all",
                    panel = ShellR.id.browser_selection_toolbar)
            } else {
                rowsInOrder("Copy", "Search", "Highlight", "Make a card", "Share", "Select all", panel = ShellR.id.browser_selection_toolbar)
                noRows("Ask", "Explain", "Define", panel = ShellR.id.browser_selection_toolbar)
            }
            checkNativeActions(ShellR.id.browser_selection_toolbar)
        }

        fun expectQuote(quotes: LinkedBlockingQueue<MenuQuote>) {
            val result = quotes.poll(10, TimeUnit.SECONDS)
            check(result != null && result.quote == QUOTE && result.url == url("selection") && result.title == expectedTitle("selection")) {
                "The owner hook received $result"
            }
        }

        private fun gecko(): GeckoView = tray.descendants().filterIsInstance<GeckoView>().single { it.isShown }

        private fun inputDetails() = instrumentation.onUi {
            fun field(owner: Any, name: String): Any? = runCatching {
                owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
            }.getOrNull()
            val page = field(tray, "attached")
            val view = gecko()
            val bounds = Rect().also(view::getGlobalVisibleRect)
            "window=${activity.hasWindowFocus()}, view=${view.hasFocus()}, title=${activity.title}, bounds=$bounds, " +
                "claimed=${page?.let { field(it, "menuTarget") }}, candidates=${page?.let { field(it, "menuTargets") }}"
        }

        private fun pressPoint(gecko: GeckoView): FloatArray {
            // The fixture target begins at (16, 12) client CSS pixels in each variant.
            val matrix = Matrix()
            checkNotNull(gecko.session).getClientToSurfaceMatrix(matrix)
            return floatArrayOf(76f, 32f).also { point ->
                matrix.mapPoints(point)
                check(point[0] in 0f..gecko.width.toFloat() && point[1] in 0f..gecko.height.toFloat()) {
                    "Fixture press is outside Gecko (${gecko.width}×${gecko.height})"
                }
                val origin = IntArray(2).also(gecko::getLocationOnScreen)
                point[0] += origin[0]
                point[1] += origin[1]
            }
        }

        private fun longPressPage(selection: SelectionSurface? = null) {
            await("the owning window before the next long press") {
                instrumentation.onUi { activity.hasWindowFocus() }.takeIf { it }
            }
            val (point, observer) = instrumentation.onUi {
                check(selection == null || selectionSurface() == selection) { "Selection surface changed before DOWN" }
                val view = gecko()
                pressPoint(view) to B3TouchFixture(view)
            }
            val down = SystemClock.uptimeMillis()
            try {
                touch(down, MotionEvent.ACTION_DOWN, point[0], point[1])
                try { SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 350) }
                finally { touch(down, MotionEvent.ACTION_UP, point[0], point[1]) }
            } finally {
                instrumentation.onUi {
                    lastGesture = observer.since(0)
                    recentGestures.addLast(lastGesture)
                    if (recentGestures.size > 3) recentGestures.removeFirst()
                    observer.close()
                }
            }
        }

        private fun touch(down: Long, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }

        fun rowsInOrder(vararg expected: String, panel: Int = ShellR.id.browser_menu_sheet) {
            val labels = nativeLabels(panel)
            check(labels.filter { it in expected } == expected.toList()) { "Expected ${expected.toList()} in order, got $labels" }
        }

        fun noRows(vararg absent: String, panel: Int = ShellR.id.browser_menu_sheet) {
            val labels = nativeLabels(panel)
            check(absent.none { it in labels }) { "Found unavailable actions in $labels" }
        }

        private fun nativeLabels(panel: Int): List<String> {
            val view = nativePanel(panel)
            return instrumentation.onUi { view.actions().map { it.spokenLabel() }.toList() }
        }

        fun expandSheet() {
            val scroll = nativePanel(ShellR.id.browser_menu_sheet)
            val sheet = scroll.parent as View
            val initialHeight = instrumentation.onUi { sheet.height }
            // Expand and close sit above the scrolling rows in their own focus order.
            val target = (48 * activity.resources.displayMetrics.density).roundToInt()
            for (label in listOf("Expand menu", "Close menu")) {
                val control = node(label)
                val bounds = Rect().also { control.getBoundsInScreen(it) }
                check(bounds.height() >= target && bounds.width() >= target) { "$label has an undersized target $bounds" }
            }
            val swipe = instrumentation.onUi {
                val position = IntArray(2).also(scroll::getLocationOnScreen)
                val x = position[0] + scroll.width / 2f
                val y = position[1] + scroll.height * 0.75f
                Triple(x, y, scroll.height / 2f)
            }
            val (x, y, distance) = swipe
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, x, y)
            try {
                for (step in 1..6) {
                    SystemClock.sleep(16)
                    touch(down, MotionEvent.ACTION_MOVE, x, y - distance * step / 6)
                }
            } finally {
                touch(down, MotionEvent.ACTION_UP, x, y - distance)
            }
            node("Collapse menu")
            await("the expanded sheet height") {
                instrumentation.onUi { sheet.height }.takeIf { it > initialHeight }
            }
            instrumentation.onUi {
                val visible = Rect()
                check(sheet.getLocalVisibleRect(visible) && visible.height() == sheet.height) {
                    "The expanded owner sheet is clipped: $visible of ${sheet.height}"
                }
            }
        }

        fun checkNativeActions(panel: Int) {
            val root = nativePanel(panel)
            val actions = instrumentation.onUi {
                val minimum = (48 * activity.resources.displayMetrics.density).roundToInt()
                val controls = root.actions().toList()
                check(controls.isNotEmpty()) { "No native actions in ${root.resources.getResourceName(panel)}" }
                for ((first, next) in controls.zipWithNext()) {
                    val origin = IntArray(2).also(first::getLocationOnScreen)
                    val following = IntArray(2).also(next::getLocationOnScreen)
                    val row = (first.parent as? LinearLayout)?.takeIf { it == next.parent && it.orientation == LinearLayout.HORIZONTAL }
                    val ordered = when (row?.layoutDirection) {
                        View.LAYOUT_DIRECTION_LTR -> origin[0] < following[0]
                        View.LAYOUT_DIRECTION_RTL -> origin[0] > following[0]
                        else -> origin[1] < following[1]
                    }
                    check(ordered) { "${first.spokenLabel()} and ${next.spokenLabel()} are out of visual order" }
                }
                controls.map { view ->
                    val label = view.spokenLabel()
                    check(view.resources.configuration.fontScale == 2f && label.isNotBlank())
                    check(view.measuredWidth >= minimum && view.measuredHeight >= minimum) {
                        "$label touch target is ${view.measuredWidth}×${view.measuredHeight}; 48 dp is $minimum px"
                    }
                    if (view is TextView && view.text.isNotBlank()) {
                        val layout = checkNotNull(view.layout) { "No text layout for $label" }
                        val width = view.width - view.compoundPaddingLeft - view.compoundPaddingRight
                        val height = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
                        check(layout.height <= height && layout.getLineEnd(layout.lineCount - 1) == view.text.length &&
                            (0 until layout.lineCount).all { line ->
                            layout.getEllipsisCount(line) == 0 && layout.getLineWidth(line) <= width + 1
                        }) { "$label clips at 200%" }
                    }
                    label
                }
            }
            for (label in actions) {
                val node = expose(label, panel)
                check(node.isVisibleToUser && node.isFocusable && node.spokenLabel() == label) { "TalkBack cannot focus $label" }
                val visibleOrder = accessiblePanel(panel)?.descendants()
                    ?.filter { it.isVisibleToUser && it.spokenLabel() in actions }
                    ?.map { it.spokenLabel() }?.toList().orEmpty()
                check(visibleOrder == actions.filter { it in visibleOrder }) { "TalkBack focus order $visibleOrder differs from $actions" }
            }
        }

        fun expose(label: String, panel: Int): AccessibilityNodeInfo {
            val view = nativePanel(panel)
            try {
                return await("the exposed Android accessibility node for $label") {
                    instrumentation.onUi {
                        val control = view.actions().first { it.spokenLabel() == label }
                        val bounds = Rect(0, 0, control.width, control.height)
                        (view as ViewGroup).offsetDescendantRectToMyCoords(control, bounds)
                        val visible = Rect()
                        check(view.getLocalVisibleRect(visible)) { "The menu viewport is not visible" }
                        when (view) {
                            is android.widget.ScrollView -> view.scrollBy(0, bounds.centerY() - visible.centerY())
                            is android.widget.HorizontalScrollView -> view.scrollBy(bounds.centerX() - visible.centerX(), 0)
                            else -> control.requestRectangleOnScreen(Rect(0, 0, control.width, control.height), true)
                        }
                    }
                    findNode(label, panel)
                }
            } catch (failure: IllegalStateException) {
                val local = instrumentation.onUi {
                    val control = view.actions().first { it.spokenLabel() == label }
                    val bounds = Rect()
                    val visible = control.getGlobalVisibleRect(bounds)
                    val info = control.createAccessibilityNodeInfo()
                    val clip = Rect().also(view::getLocalVisibleRect)
                    "scroll=${view.scrollX},${view.scrollY}; viewport=${view.width}x${view.height}; " +
                        "content=${(view as? ViewGroup)?.getChildAt(0)?.height}; clip=$clip; more=${view.canScrollVertically(1)}; local=$visible $bounds " +
                        "text=${info.text} description=${info.contentDescription} state=${info.stateDescription}"
                }
                val remote = automation.rootInActiveWindow?.descendants()?.filter {
                    it.className.toString().endsWith("Switch") || it.spokenLabel().contains(label)
                }?.map { "${it.className}: text=${it.text}, description=${it.contentDescription}, visible=${it.isVisibleToUser}" }?.toList()
                throw IllegalStateException("${failure.message}; $local; remote=$remote", failure)
            }
        }

        fun downloadPrompt(target: String) {
            try { node("Download file?") }
            catch (failure: IllegalStateException) {
                val state = instrumentation.onUi {
                    val notices = tray.descendants().filterIsInstance<TextView>().filter { it.isShown }
                        .map { it.text.toString() }.filter { "save" in it.lowercase() || "image" in it.lowercase() }.toList()
                    "focus=${activity.hasWindowFocus()}, notices=$notices"
                }
                val script = shell(instrumentation, "logcat -d -v brief -s GeckoConsole:V GeckoSession:W")
                    .lines().filter { "menu_" in it || "LemmaOwner" in it || "NetUtil" in it }.takeLast(20).joinToString(" | ")
                throw IllegalStateException("$target: ${failure.message}; $state; assets=${assets.requests}; script=$script", failure)
            }
        }

        private fun nativePanel(id: Int): View = try {
            await("the native panel ${activity.resources.getResourceName(id)}") {
                instrumentation.onUi { findNativePanel(id) }
            }
        } catch (failure: IllegalStateException) {
            val state = instrumentation.onUi {
                fun field(owner: Any, name: String): Any? = runCatching {
                    owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
                }.getOrNull()
                val page = field(tray, "attached")
                val windows = WindowInspector.getGlobalWindowViews().map { root ->
                    root.findViewById<View>(id)?.let { "shown=${it.isShown}, size=${it.width}x${it.height}" } ?: "no panel"
                }
                "focus=${activity.hasWindowFocus()}, loadStarted=${page?.let { field(it, "loadStarted") }}, " +
                    "installing=${page?.let { field(it, "menuInstalling") }}, " +
                    "extension=${page?.let { field(it, "menuExtension") } != null}, " +
                    "target=${page?.let { field(it, "menuTarget") } != null}, windows=$windows"
            }
            throw IllegalStateException("${failure.message}; $state", failure)
        }

        fun click(label: String, panel: Int? = null) {
            val control = if (panel == null) node(label) else expose(label, panel)
            check(control.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not activate $label through Android accessibility" }
        }

        fun expectSaveOptions(label: String, panel: Int) {
            click(label, panel)
            try {
                await("B36's Save options dialog after $label from ${activity.resources.getResourceEntryName(panel)}") {
                    val root = automation.rootInActiveWindow ?: return@await null
                    // The underlying B30 sheet can briefly still expose its own Save this moment row.
                    if (root.findAccessibilityNodeInfosByViewId("android:id/button2").none { it.isVisibleToUser }) return@await null
                    root.descendants().firstOrNull { it.isVisibleToUser && it.spokenLabel() == "Save this moment" }
                }
            } catch (failure: IllegalStateException) {
                val state = instrumentation.onUi {
                    fun field(owner: Any?, name: String) = owner?.let {
                        it.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(it)
                    }
                    val attachment = field(activity, "mediaSave")
                    val session = gecko().session
                    val connection = (field(attachment, "connections") as? Map<*, *>)?.get(session)
                    val documents = (field(connection, "documents") as? Map<*, *>)?.values.orEmpty()
                    val address = tray.selectedPersonalTab()?.address
                    val matchingRoots = documents.count {
                        val port = field(it, "port") as? org.mozilla.geckoview.WebExtension.Port
                        port?.sender?.isTopLevel == true && field(it, "address") == address && field(it, "hasMedia") == true
                    }
                    "selectedSession=${session != null && field(attachment, "active") === session}, " +
                        "connection=${connection != null}, documents=${documents.size}, matchingMediaRoots=$matchingRoots"
                }
                val labels = automation.rootInActiveWindow?.descendants()?.filter { it.isVisibleToUser }
                    ?.map { it.spokenLabel() }?.filter { it.isNotBlank() }?.take(12)?.toList()
                throw IllegalStateException("${failure.message}; $state; active window labels=$labels", failure)
            }
            clickDialogButton(instrumentation, activity.getString(android.R.string.cancel))
        }

        fun privateMenuLabels(): Set<String> {
            findNode("Expand menu", null)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val labels = mutableSetOf<String>()
            repeat(12) {
                val scroll = checkNotNull(accessiblePanel(ShellR.id.browser_menu_sheet))
                labels += scroll.descendants().filter { it.isVisibleToUser }.map { it.spokenLabel() }.filter { it.isNotBlank() }
                if (!scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return labels
                SystemClock.sleep(300)
            }
            error("Could not reach the end of the private menu")
        }

        fun privateMenuIsOpen() = accessiblePanel(ShellR.id.browser_menu_sheet) != null

        fun node(label: String, panel: Int? = null): AccessibilityNodeInfo =
            await("the Android accessibility node for $label") { findNode(label, panel) }

        fun visibleControl(id: Int) = accessiblePanel(id)?.takeIf { it.isVisibleToUser }

        fun expectPrivateMarker(label: String, timeoutMs: Long = 15_000) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
            // Use the B7 marker lookup, which checks Gecko's text and description independently.
            check(PersonalTabsFixture.findControl(instrumentation, label, false, timeoutMs, null)) {
                val personalFocused = instrumentation.onUi { activity.hasWindowFocus() }
                val locked = visibleControl(ShellR.id.private_tab_lock_heading) != null
                val labels = automation.rootInActiveWindow?.descendants()?.filter { it.isVisibleToUser }?.map {
                    listOfNotNull(it.text?.toString(), it.contentDescription?.toString()).distinct().joinToString(" / ")
                }?.filter { it.isNotBlank() }?.take(16)?.toList()
                "Could not find $label in the Private document; personalFocused=$personalFocused, locked=$locked, labels=$labels"
            }
        }

        fun privateSwitcherControl(id: Int, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
            val name = activity.resources.getResourceName(id)
            val profile = activity.resources.getResourceName(ShellR.id.tab_switcher_private)
            try {
                return await("the Private switcher's $name") {
                    // The Private window is in another process. Read the current tree after switching tasks.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache()
                    val switcher = visibleControl(ShellR.id.tab_switcher) ?: return@await null
                    if (switcher.findAccessibilityNodeInfosByViewId(profile).none { it.isVisibleToUser && it.isSelected }) {
                        return@await null
                    }
                    switcher.findAccessibilityNodeInfosByViewId(name).singleOrNull { it.isVisibleToUser && matches(it) }
                }
            } catch (failure: IllegalStateException) {
                val personalFocused = instrumentation.onUi { activity.hasWindowFocus() }
                val locked = visibleControl(ShellR.id.private_tab_lock_heading) != null
                val controls = accessiblePanel(ShellR.id.tab_switcher)?.descendants()?.filter {
                    it.viewIdResourceName == profile || it.viewIdResourceName?.endsWith("/tab_switcher_tab") == true ||
                        it.viewIdResourceName?.endsWith("/tab_switcher_close_tab") == true
                }?.take(8)?.map { "${it.spokenLabel()} (visible=${it.isVisibleToUser}, selected=${it.isSelected})" }?.toList()
                throw IllegalStateException("${failure.message}; personalFocused=$personalFocused, locked=$locked, controls=$controls", failure)
            }
        }

        fun tabCards(count: Int): List<AccessibilityNodeInfo> = await("$count tab switcher cards") {
            automation.rootInActiveWindow?.descendants()?.filter {
                it.isVisibleToUser && it.viewIdResourceName?.endsWith("/tab_switcher_tab") == true
            }?.toList()?.takeIf { it.size == count }
        }

        fun switcherAfterDialog(description: String): Boolean = await(description) {
            instrumentation.onUi {
                if (activity.hasWindowFocus()) tray.findViewById<View>(ShellR.id.tab_switcher)?.isShown == true else null
            }
        }

        fun hasNode(label: String) = findNode(label, null) != null

        fun checkPictureInPicture() {
            click("Picture-in-picture", ShellR.id.browser_menu_sheet)
            try {
                await("element-bound picture-in-picture") { instrumentation.onUi { activity.isInPictureInPictureMode }.takeIf { it } }
            } catch (failure: IllegalStateException) {
                throw IllegalStateException("${failure.message}; ${mediaDetails()}", failure)
            }
            try {
                // The API 35 Shell disables PiP input until its entry animation has finished.
                // Its accessibility ACTION_EXPAND reports dispatch even when exit cannot start yet.
                await("Android Shell finishing the PiP transition") {
                    val state = shell(instrumentation, "dumpsys activity service SystemUIService WMShell")
                    (Regex("PipTaskOrganizer[\\s\\S]*?mState=4(?:\\s|$)").containsMatchIn(state) &&
                        Regex("PipTouchState[\\s\\S]*?mAllowTouches=true").containsMatchIn(state) &&
                        Regex("PipTouchState[\\s\\S]*?mAllowInputEvents=true").containsMatchIn(state)).takeIf { it }
                }
                val bounds = await("the visible PiP window") {
                    automation.windows.firstOrNull { it.isInPictureInPictureMode }?.let { window ->
                        Rect().also(window::getBoundsInScreen).takeIf { !it.isEmpty }
                    }
                }
                systemTap(bounds)
                val expand = await("the finished Android PiP menu") {
                    val button = automation.windows.asSequence().mapNotNull { it.root }
                        .flatMap { it.findAccessibilityNodeInfosByViewId("com.android.systemui:id/expand_button").asSequence() }
                        .firstOrNull { it.refresh() && it.isVisibleToUser && it.isEnabled }
                    val root = automation.windows.firstOrNull { it.isInPictureInPictureMode }?.root?.also { it.refresh() }
                    // Shell removes its replacement root action when the menu's animation finishes.
                    button?.takeIf { root?.actionList?.none { it.id == AccessibilityNodeInfo.ACTION_EXPAND } == true }
                }
                systemTap(Rect().also(expand::getBoundsInScreen))
                await("returning from picture-in-picture") {
                    instrumentation.onUi { !activity.isInPictureInPictureMode }.takeIf { it }
                }
            } catch (failure: IllegalStateException) {
                val state = shell(instrumentation, "dumpsys activity service SystemUIService WMShell").lineSequence()
                    .filter { "Pip" in it || "mState=" in it || "mAllow" in it || "mMenuState=" in it }.take(80).joinToString(" | ")
                val windows = automation.windows.map { window ->
                    val bounds = Rect().also(window::getBoundsInScreen)
                    "${window.type}/${window.isInPictureInPictureMode}/$bounds/${window.root?.packageName}"
                }
                throw IllegalStateException("${failure.message}; ${mediaDetails()}; windows=$windows; shell=$state", failure)
            }
            awaitOwnerChromeAfterPictureInPicture()
        }

        private fun awaitOwnerChromeAfterPictureInPicture() {
            try {
                await("the original activity after Android PiP expansion") {
                    instrumentation.onUi { !activity.isInPictureInPictureMode && activity.hasWindowFocus() }.takeIf { it }
                }
                // PiP entry and physical SystemUI expansion were asserted above. Close retained DOM
                // fullscreen through the same real Gecko API as the owner's Exit button, then await
                // its actual callback/layout before navigating to the next fixture document.
                instrumentation.onUi { checkNotNull(gecko().session).exitFullScreen() }
                await("the native browser chrome returning after picture-in-picture") {
                    instrumentation.onUi {
                        val address = tray.findViewById<View>(ShellR.id.browser_omnibox_pill)
                        (!activity.isInPictureInPictureMode && activity.hasWindowFocus() &&
                            address?.isShown == true && address.getGlobalVisibleRect(Rect())).takeIf { it }
                    }
                }
            } catch (failure: IllegalStateException) {
                throw IllegalStateException("${failure.message}; ${mediaDetails()}", failure)
            }
        }

        private fun systemTap(bounds: Rect) {
            check(!bounds.isEmpty) { "The system control has no visible bounds" }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.exactCenterY(), 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(automation.injectInputEvent(event, true)) { "Android refused the system tap" } }
                finally { event.recycle() }
                if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(50)
            }
        }

        fun expectPlayback(playing: Boolean) {
            val label = if (playing) "Pause" else "Play"
            try { node(label, ShellR.id.browser_media_controls_panel) }
            catch (failure: IllegalStateException) {
                throw IllegalStateException("${failure.message}; ${mediaDetails()}", failure)
            }
        }

        private fun mediaDetails() = instrumentation.onUi {
            fun field(owner: Any, name: String): Any? = runCatching {
                owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
            }.getOrNull()
            val page = field(tray, "attached")
            val panel = findNativePanel(ShellR.id.browser_media_controls_panel)
            "controls=${panel?.actions()?.map { it.spokenLabel() }?.toList()}, " +
                "target=${page?.let { field(it, "menuTarget") }}, " +
                "pending=${(page?.let { field(it, "menuRequests") } as? Map<*, *>)?.size}, " +
                "fullscreen=${page != null && field(tray, "fullscreenPage") === page}, " +
                "pipTarget=${page?.let { field(it, "pipTarget") }}, " +
                "pipConfirmed=${page?.let { field(it, "pipElementConfirmed") }}"
        }

        fun checkPendingBookmark() = instrumentation.onUi {
            val menu = checkNotNull(tray.findViewById<View>(ShellR.id.browser_menu))
            check(menu.performClick())
            val sheet = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { it.findViewById<View>(ShellR.id.browser_menu_sheet) }
            val bookmark = checkNotNull(sheet).actions().first { it.spokenLabel() == "Bookmark" }
            check(!bookmark.isEnabled) { "The bookmark star accepted input before its stored state was loaded" }
            // Programmatic activation bypasses Android's disabled touch dispatch; the action guard must also refuse it.
            bookmark.performClick()
            check(sheet.isShown) { "A pending bookmark click was dispatched" }
        }

        private fun findNode(label: String, panel: Int?): AccessibilityNodeInfo? =
            (if (panel == null) automation.rootInActiveWindow else accessiblePanel(panel))
                ?.descendants()?.firstOrNull { it.isVisibleToUser && it.spokenLabel() == label }

        private fun accessiblePanel(panel: Int): AccessibilityNodeInfo? = automation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByViewId(activity.resources.getResourceName(panel))?.firstOrNull()

        fun backFromSheet() {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            await("the bottom sheet dismissing") {
                (accessiblePanel(ShellR.id.browser_menu_sheet) == null).takeIf { it }
            }
        }

        fun expectClipboard(expected: String) {
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            try {
                await("the text copied by the native action") {
                    instrumentation.onUi { clipboard?.primaryClip?.getItemAt(0)?.text?.toString() }.takeIf { it == expected }
                }
            } finally {
                instrumentation.onUi { clipboard?.clearPrimaryClip() }
            }
        }

        fun expectClipboardImage() {
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            try {
                val uri = await("the authenticated image on Android's clipboard") {
                    instrumentation.onUi { clipboard?.primaryClip?.getItemAt(0)?.uri }
                }
                val bitmap = activity.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)
                check(bitmap != null && bitmap.width > 0 && bitmap.height > 0) { "The clipboard did not contain a decoded image" }
                bitmap.recycle()
            } finally {
                instrumentation.onUi { clipboard?.clearPrimaryClip() }
            }
        }
    }

    /** Serves the synthetic assets the shared fixture server's fixed route table does not include. */
    private class Assets(instrumentation: Instrumentation) : AutoCloseable {
        private val resources = listOf("b30-swatch.png" to "image/png", "b30-protected.mp4" to "video/mp4",
            "b30-swatch.svg" to "image/svg+xml", "b30-swatch.avif" to "image/avif")
            .associate { (name, type) -> name to (type to instrumentation.context.assets.open(name).use { it.readBytes() }) }
        private val gzipExport = ByteArrayOutputStream().also { output ->
            GZIPOutputStream(output).use { it.write("Synthetic B30 export\n".toByteArray()) }
        }.toByteArray()
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        @Volatile private var active: Socket? = null
        val served = ConcurrentHashMap.newKeySet<String>()
        val authenticated = ConcurrentHashMap.newKeySet<String>()
        val requests = ConcurrentHashMap<String, Int>()
        @Volatile var pictureSizeMode: Boolean? = null
        @Volatile var sizeHeads = 0
            private set
        @Volatile var slowServing = false
            private set
        @Volatile var authCookieOutsidePath = false
            private set
        val port = listener.localPort
        val swatchUrl = "http://127.0.0.1:$port/b30-swatch.png"
        val protectedUrl = "http://127.0.0.1:$port/b30-protected.mp4"
        val seedUrl = "http://127.0.0.1:$port$AUTH_SEED"
        private val worker = thread(name = "B30 loopback assets", isDaemon = true) {
            while (!listener.isClosed) {
                val connection = try { listener.accept() } catch (failure: IOException) {
                    if (listener.isClosed) return@thread
                    throw failure
                }
                connection.use {
                    active = connection
                    try {
                        if (!listener.isClosed) respond(connection)
                    } catch (_: IOException) {
                        // Gecko can cancel an asset request while dismissing the tab.
                    } finally {
                        active = null
                    }
                }
            }
        }

        private fun respond(connection: Socket) {
            connection.soTimeout = 5_000
            val input = connection.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request = input.readLine()?.split(' ') ?: return
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = input.readLine()?.takeIf { it.isNotEmpty() } ?: break
                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
            }
            val path = request.getOrNull(1)?.substringBefore('?') ?: return
            val name = path.removePrefix("/")
            requests.merge(name, 1, Int::plus)
            val method = request.first()
            if (method != "GET" && method != "HEAD") return
            val needsCookie = path == AUTH_IMAGE || path == AUTH_DOWNLOAD
            val signedIn = headers["cookie"]?.split(';')?.any { it.trim() == "lemma_b30=fixture" } == true
            if (signedIn && !path.startsWith(AUTH_PATH)) authCookieOutsidePath = true
            val output = connection.getOutputStream()
            if (needsCookie && !signedIn) {
                output.write("HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val (type, originalBytes) = when (path) {
                AUTH_SEED -> "text/html" to "<!doctype html><title>Fixture context auth-seed</title>Cookie seeded".toByteArray()
                AUTH_IMAGE -> checkNotNull(resources["b30-swatch.png"])
                "/b30-slow.png" -> {
                    slowServing = true
                    try { Thread.sleep(6_000) } finally { slowServing = false }
                    checkNotNull(resources["b30-swatch.png"])
                }
                AUTH_DOWNLOAD -> "text/plain" to "Synthetic B30 authenticated download\n".toByteArray()
                "/b30-attachment.bin" -> "application/octet-stream" to checkNotNull(resources["b30-protected.mp4"]).second
                "/b30-export.gz" -> "application/gzip" to gzipExport
                else -> resources[name] ?: return
            }
            val pictureSize = pictureSizeMode?.takeIf { path == "/b30-swatch.png" }
            val bytes = if (pictureSize != null) originalBytes.copyOf(340_000) else originalBytes
            if (pictureSize != null && method == "HEAD") sizeHeads++
            val extra = when (path) {
                AUTH_SEED -> "Set-Cookie: lemma_b30=fixture; Path=$AUTH_PATH; HttpOnly; SameSite=Lax\r\n"
                AUTH_DOWNLOAD -> "Content-Disposition: attachment; filename=lemma-fixture-b30.txt\r\n"
                "/b30-attachment.bin" -> "Content-Disposition: attachment; filename=lemma-fixture-b30.mp4\r\n"
                "/b30-export.gz" -> "Content-Disposition: attachment; filename=lemma-fixture-b30.gz\r\n"
                else -> ""
            }
            val length = if (pictureSize == false && method == "HEAD") "" else "Content-Length: ${bytes.size}\r\n"
            output.write(("HTTP/1.1 200 OK\r\nContent-Type: $type\r\n" + length +
                extra + "Connection: close\r\nCache-Control: no-store\r\n\r\n").toByteArray(Charsets.US_ASCII))
            if (method == "GET") {
                output.write(bytes)
                served.add(name)
                if (needsCookie) authenticated.add(path)
            }
        }

        override fun close() {
            listener.close()
            active?.close()
            worker.join(6_000)
            check(!worker.isAlive) { "The B30 fixture asset listener did not stop" }
        }
    }

    private fun findNativePanel(id: Int): View? = WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull { root ->
        root.findViewById<View>(id)?.takeIf { it.isShown && it.width > 0 && it.height > 0 }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
    }

    private fun View.actions() = descendants().filter { it.visibility == View.VISIBLE && (it is Button || it is ImageButton) }

    private fun View.spokenLabel(): String = contentDescription?.toString() ?: (this as? TextView)?.text?.toString().orEmpty()

    private fun AccessibilityNodeInfo.descendants(): Sequence<AccessibilityNodeInfo> = sequence {
        yield(this@descendants)
        for (index in 0 until childCount) getChild(index)?.let { yieldAll(it.descendants()) }
    }

    private fun AccessibilityNodeInfo.spokenLabel(): String = contentDescription?.toString() ?: text?.toString().orEmpty()

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        do {
            read()?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description")
    }

    /** Java interface default methods must reach the real shell, including title, navigation and clipboard callbacks. */
    internal fun <T : Any> forwarding(type: Class<T>, original: T, observer: T): T = checkNotNull(type.cast(
        java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, arguments ->
            val override = observer.javaClass.declaredMethods.firstOrNull {
                it.name == method.name && it.parameterTypes.contentEquals(method.parameterTypes) && !it.isSynthetic
            }
            try {
                if (override == null) method.invoke(original, *(arguments ?: emptyArray()))
                else { override.isAccessible = true; override.invoke(observer, *(arguments ?: emptyArray())) }
            } catch (failure: java.lang.reflect.InvocationTargetException) { throw failure.targetException }
        },
    ))
}

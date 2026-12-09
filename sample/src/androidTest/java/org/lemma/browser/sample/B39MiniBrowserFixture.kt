// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniCompanion
import org.lemma.browser.shell.mini.MiniOmnibox
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.ToolbarShortcut
import org.lemma.browser.shell.mini.MiniTabPresentation
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer
import java.util.function.IntConsumer
import kotlin.math.roundToInt

internal object B39MiniBrowserFixture {
    private val scrollPosition = PointF(0f, 700f)

    @JvmStatic
    fun transfer(activity: MainActivity, instrumentation: Instrumentation) {
        B39FaviconFixture(page.toByteArray()).use { server ->
            val fixture = instrumentation.onUi { LoadedTab(activity, server.url) }
            try {
                await("the loaded full tab's document and scroll position") {
                    instrumentation.onUi {
                        fixture.events.title.startsWith("B39 ready ") &&
                            fixture.events.pageStarts.contains(server.url) && fixture.atSavedScroll(fixture.full.view)
                    }
                }
                val (title, originalLoads) = instrumentation.onUi { fixture.events.title to fixture.events.pageStarts.toList() }

                instrumentation.onUi {
                    val opened = fixture.mini.openTab(fixture.tab, MiniState.FLOAT)
                    check(opened == MiniTabOpenResult.Opened(fixture.tab, null))
                    check(fixture.mini.geckoView.session === fixture.tab.session)
                    check(fixture.tab.fullView.session == null)
                    fixture.full.view.visibility = View.GONE
                    fixture.verifyProtectedSessionsStayInTheirSourceViews()
                }
                await("the live mini tab at the saved scroll position") {
                    instrumentation.onUi { fixture.atSavedScroll(fixture.mini.geckoView) }
                }
                await("the original page painting in the mini view") {
                    fixturePagePainted(instrumentation, fixture.mini.geckoView)
                }
                await("the origin's favicon in the mini tab presentation") {
                    instrumentation.onUi {
                        fixture.latestFavicon?.let { icon ->
                            icon.getPixel(icon.width / 2, icon.height / 2) == server.iconColor
                        } == true && server.iconRequests > 0
                    }
                }
                instrumentation.onUi {
                    check(fixture.events.title == title && fixture.events.pageStarts == originalLoads) {
                        "Moving to the mini view reloaded or replaced the document"
                    }
                    check(server.documentRequests == 1) { "Favicon discovery replayed the page request" }
                    fixture.mini.show(MiniState.FULL)
                    check(fixture.returned === fixture.tab) { "The full host must receive the original tab" }
                    check(fixture.tab.fullView.session === fixture.tab.session && fixture.mini.geckoView.session == null)
                }
                await("the returned full tab at the saved scroll position") {
                    instrumentation.onUi { fixture.atSavedScroll(fixture.full.view) }
                }
                instrumentation.onUi {
                    check(fixture.events.title == title && fixture.events.pageStarts == originalLoads) {
                        "Returning to the full view reloaded or replaced the document"
                    }
                    fixture.tab.session.goBack(false)
                }
                await("the original document's back entry") {
                    instrumentation.onUi {
                        fixture.events.title == title.replace("B39 ready ", "B39 back ")
                    }
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun noOverlayPermission(activity: MainActivity) {
        val installed = activity.packageManager.getPackageInfo(activity.packageName, PackageManager.GET_PERMISSIONS)
        check(Manifest.permission.SYSTEM_ALERT_WINDOW !in installed.requestedPermissions.orEmpty()) {
            "The sample requests Android's draw-over-other-apps permission"
        }
    }

    @JvmStatic
    fun dropToClose(activity: MainActivity, instrumentation: Instrumentation) {
        B1LoopbackPage(page.toByteArray()).use { server ->
            val fixture = instrumentation.onUi { LoadedTab(activity, server.url) }
            try {
                instrumentation.onUi { fixture.open(MiniState.FLOAT) }
                await("the floating browser layout") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                val down = SystemClock.uptimeMillis()
                instrumentation.onUi {
                    val card = fixture.miniCard()
                    val x = card.x + fixture.px(16)
                    val y = card.y + fixture.px(20)
                    fixture.touch(down, MotionEvent.ACTION_DOWN, x, y)
                    fixture.touch(down, MotionEvent.ACTION_MOVE, x, y + fixture.px(28))
                }
                await("the target shown during the drag") {
                    instrumentation.onUi {
                        fixture.mini.controller.snapshot.dragging && fixture.dropTarget().height > 0 &&
                            fixture.dropTarget().isShown
                    }
                }
                instrumentation.onUi {
                    val target = fixture.dropTarget()
                    val card = fixture.miniCard()
                    val targetRect = Rect()
                    val cardRect = Rect()
                    check(target.getGlobalVisibleRect(targetRect) && card.getGlobalVisibleRect(cardRect) &&
                        Rect.intersects(targetRect, cardRect)
                    ) { "The fixture must exercise the close target where it overlaps the floating browser" }
                    check(target.z > card.z) { "The drag target must draw above the floating browser" }
                    check(target.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
                    fixture.finishDrop(down)
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    @JvmStatic
    fun bubbleDragToClose(activity: MainActivity, instrumentation: Instrumentation) {
        B1LoopbackPage(page.toByteArray()).use { server ->
            val fixture = instrumentation.onUi { LoadedTab(activity, server.url) }
            try {
                instrumentation.onUi { fixture.open(MiniState.BUBBLE) }
                await("the laid-out mini bubble") {
                    instrumentation.onUi { fixture.bubble().isShown && fixture.bubble().width == fixture.px(56) }
                }
                val down = SystemClock.uptimeMillis()
                val startingX = instrumentation.onUi {
                    val bubble = fixture.bubble()
                    val x = bubble.x + bubble.width / 2f
                    val y = bubble.y + bubble.height / 2f
                    val direction = if (x < fixture.mini.width / 2f) 1 else -1
                    fixture.touch(down, MotionEvent.ACTION_DOWN, x, y)
                    fixture.touch(down, MotionEvent.ACTION_MOVE, x + direction * fixture.px(28), y)
                    fixture.touch(down, MotionEvent.ACTION_MOVE, x + direction * fixture.px(56), y)
                    x - bubble.width / 2f
                }
                await("the active bubble gesture visibly moving the bubble") {
                    instrumentation.onUi {
                        fixture.mini.controller.snapshot.dragging && fixture.bubble().x != startingX &&
                            fixture.dropTarget().isShown && fixture.dropTarget().width > 0
                    }
                }
                instrumentation.onUi {
                    check(fixture.dropTarget().z > fixture.bubble().z)
                    fixture.finishDrop(down)
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    @JvmStatic
    fun narrowDockAddress(activity: MainActivity, instrumentation: Instrumentation) {
        awaitWorkspace(activity, instrumentation)
        val title = "B39 narrow dock fixture"
        val document = """
            <!doctype html>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$title</title>
            <p>$title</p>
        """.trimIndent()
        B1LoopbackPage(document.toByteArray()).use { server ->
            val fixture = instrumentation.onUi {
                LoadedTab(activity, server.url, controls = true, widthLimit = 640)
            }
            try {
                await("the original document to load in the full tab") {
                    instrumentation.onUi { fixture.events.location == server.url && fixture.events.title == title }
                }
                instrumentation.onUi {
                    fixture.mini.setWideLayout(true)
                    fixture.open(MiniState.DOCK_SIDE)
                }
                await("the original document visible in the side dock") {
                    instrumentation.onUi {
                        fixture.mini.controller.snapshot.pageVisible && fixture.events.location == server.url &&
                            fixture.mini.geckoView.session === fixture.tab.session
                    }
                }
                for (fraction in listOf(0.65f, 0.50f, 0.35f)) {
                    instrumentation.onUi { fixture.mini.controller.snapDock(fraction) }
                    await("the side dock at $fraction") {
                        instrumentation.onUi {
                            fixture.mini.controller.snapshot.pageVisible &&
                                fixture.mini.controller.snapshot.layout.dockFraction == fraction
                        }
                    }
                    instrumentation.onUi {
                        fixture.checkTouchTarget(R.id.mini_expand, "Expand")
                        fixture.checkTouchTarget(R.id.mini_close, "Close")
                        fixture.checkTouchTarget(R.id.browser_address, "Omnibox")
                    }
                }
                instrumentation.onUi {
                    val windowWidth = checkNotNull(fixture.mini.controller.snapshot.layout.bounds).width
                    check(windowWidth in 96f..225f) { "The fixture must use the narrow toolbar, got $windowWidth dp" }
                }
                await("the narrow Gecko page laid out at 360 dp and scaled to fit") {
                    instrumentation.onUi {
                        val layout = fixture.mini.controller.snapshot.layout
                        layout.pageLayoutWidth == 360f && fixture.mini.geckoView.width == fixture.px(360) &&
                            layout.pageScale < 1f && fixture.mini.geckoView.scaleX < 1f
                    }
                }
                openNarrowOmnibox(fixture, instrumentation)
                val question = "Which title is open?"
                instrumentation.onUi {
                    submitOmnibox(fixture.mini, "@ask $question", fixture.px(48))
                    check(fixture.askedQuestion == question) { "The mini omnibox discarded the typed Ask draft" }
                    check(fixture.events.location == server.url) { "Asking from mini changed the page's address" }
                }
                await("the page visible again after submitting Ask") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                val target = CATALOGUE + "b9-links.html"
                openNarrowOmnibox(fixture, instrumentation)
                instrumentation.onUi { submitOmnibox(fixture.mini, target, fixture.px(48)) }
                await("the typed URL committed in the same mini session") {
                    instrumentation.onUi {
                        fixture.events.location == target && fixture.mini.geckoView.session === fixture.tab.session &&
                            fixture.mini.findViewById<View>(R.id.omnibox_overlay) == null
                    }
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    private fun openNarrowOmnibox(fixture: LoadedTab, instrumentation: Instrumentation) {
        instrumentation.onUi {
            check(fixture.mini.findViewById<View>(R.id.browser_address).performClick()) {
                "The mini address target did not open the shared editor"
            }
        }
        await("the focused editor at the expanded mini window width") {
            instrumentation.onUi {
                val overlay = fixture.mini.findViewById<View>(R.id.omnibox_overlay) ?: return@onUi false
                val field = overlay.findViewById<EditText>(R.id.browser_address)
                overlay.isShown && overlay.width == fixture.miniCard().width &&
                    field.hasFocus() && field.width >= fixture.px(48) && !fixture.mini.controller.snapshot.pageVisible
            }
        }
    }

    private fun submitOmnibox(mini: MiniBrowserView, text: String, minWidth: Int) {
        val overlay = mini.findViewById<View>(R.id.omnibox_overlay)
        val field = overlay.findViewById<EditText>(R.id.browser_address)
        check(field.hasFocus() && field.width >= minWidth) { "The editor lost focus or its touch target before typing" }
        field.selectAll()
        val input = checkNotNull(field.onCreateInputConnection(EditorInfo())) { "The focused editor has no input connection" }
        check(input.commitText(text, 1) && field.text.toString() == text) { "The input connection did not replace the address" }
        check(input.performEditorAction(EditorInfo.IME_ACTION_GO)) { "The editor did not accept the Go action" }
    }

    @JvmStatic
    fun windowBadges(activity: MainActivity, instrumentation: Instrumentation, openTab: IntConsumer) {
        val chromePreferences = BrowserChromePreferences(activity)
        val originalShortcut = chromePreferences.toolbarShortcut
        val shell = instrumentation.onUi { activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ManualTabView }
        val mini = instrumentation.onUi {
            MiniBrowserView(activity, object : MiniBrowserHost {
                override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = Unit
                override fun openPrivateLink(address: String) = error("Unexpected Private link route")
            }).apply { bindTabSwitcher(shell) }
        }
        try {
            instrumentation.onUi { chromePreferences.toolbarShortcut = ToolbarShortcut.FORWARD }
            val members = mutableListOf<MiniPersonalTab<GeckoSession>>()
            for (index in 0..5) {
                val expected = if (index == 0) CATALOGUE else CATALOGUE + "b9-links.html?window=$index"
                if (index > 0) openTab.accept(index)
                lateinit var tab: MiniPersonalTab<GeckoSession>
                await("Personal tab $index before lending it to the mini window") {
                    instrumentation.onUi {
                        val selected = shell.selectedPersonalTab()?.takeIf { it.address == expected } ?: return@onUi false
                        val ready = shell.personalTabForMini(selected.id) ?: return@onUi false
                        tab = ready
                        true
                    }
                }
                instrumentation.onUi {
                    shell.openTabSwitcher()
                    check(!hasWindowBadge(shell, tab.id))
                    val evicted = members.firstOrNull().takeIf { members.size == 5 }
                    check(mini.openTab(tab, MiniState.BUBBLE) == MiniTabOpenResult.Opened(tab, evicted))
                    check(hasWindowBadge(shell, tab.id)) { "Admitting a tab must update its open switcher card" }
                    if (evicted != null) {
                        check(!hasWindowBadge(shell, evicted.id)) { "The evicted tab kept its badge" }
                        check(evicted.fullView.session === evicted.session)
                    }
                }
                members += tab
            }
            val openedInFull = members.last()
            val forwardAddress = CATALOGUE + "book.html"
            instrumentation.onUi { openedInFull.session.loadUri(forwardAddress) }
            awaitTabCardTitle(instrumentation, shell, openedInFull.id, "Sample book record")
            instrumentation.onUi { openedInFull.session.goBack(true) }
            awaitTabCardTitle(instrumentation, shell, openedInFull.id, "Fixture downloads and app links")

            val closedWithUndo = members[2]
            val closedWithoutUndo = members[1]
            instrumentation.onUi {
                val card = checkNotNull(findTabControl(shell, R.id.tab_switcher_tab, openedInFull.id))
                check(card.performClick())
                val fullSelection = checkNotNull(shell.selectedPersonalTab())
                check(fullSelection.id == openedInFull.id &&
                    fullSelection.address == CATALOGUE + "b9-links.html?window=${members.lastIndex}")
                check(openedInFull.fullView.session === openedInFull.session)
                check(!mini.controller.hasWindowBadge(openedInFull.id))
                val forward = checkNotNull(shell.findViewById<View>(R.id.browser_forward))
                check(forward.isEnabled && forward.performClick()) { "Forward should use the history created in mini" }
            }
            await("the returned tab to navigate Forward in the original session") {
                instrumentation.onUi {
                    shell.selectedPersonalTab()?.address == forwardAddress &&
                        openedInFull.fullView.session === openedInFull.session
                }
            }

            instrumentation.onUi {
                shell.openTabSwitcher()
                closeTabCard(shell, closedWithUndo.id)
                check(!mini.controller.hasWindowBadge(closedWithUndo.id))
                val undo = activity.findViewById<View>(R.id.tab_switcher_undo)
                check(undo.isShown && undo.performClick())
                check(!hasWindowBadge(shell, closedWithUndo.id))
                check(closedWithUndo.fullView.session === closedWithUndo.session && closedWithUndo.session.isOpen) {
                    "Undo should restore the original live session to the full browser"
                }

                closeTabCard(shell, closedWithoutUndo.id)
                check(undo.isShown)
            }
            await("B29 to finish closing the inactive mini tab after Undo expires") {
                instrumentation.onUi { !closedWithoutUndo.session.isOpen }
            }
            instrumentation.onUi {
                val activeSession = mini.geckoView.session
                check(activeSession != null && !mini.controller.hasWindowBadge(closedWithoutUndo.id))
                check(!mini.controller.selectTab(closedWithoutUndo.id))
                check(mini.geckoView.session === activeSession)

                val outstanding = mini.controller.miniTabs
                check(outstanding.isNotEmpty())
                mini.bindTabSwitcher(null)
                check(mini.controller.miniTabs.isEmpty())
                outstanding.forEach {
                    check(it.fullView.session === it.session && !hasWindowBadge(shell, it.id))
                }
                mini.bindTabSwitcher(shell)
                val borrowedAgain = outstanding.last()
                check(mini.openTab(borrowedAgain, MiniState.BUBBLE) == MiniTabOpenResult.Opened(borrowedAgain, null))
                check(hasWindowBadge(shell, borrowedAgain.id))
            }
        } finally {
            instrumentation.onUi {
                try {
                    mini.close()
                } finally {
                    chromePreferences.toolbarShortcut = originalShortcut
                }
            }
        }
    }

    private fun awaitTabCardTitle(
        instrumentation: Instrumentation, shell: ManualTabView, tabId: String, title: String,
    ) {
        await("the switcher card for the mini tab to show $title") {
            instrumentation.onUi {
                findTabControl(shell, R.id.tab_switcher_tab, tabId)?.contentDescription?.startsWith(title) == true
            }
        }
    }

    private fun closeTabCard(shell: ManualTabView, tabId: String) {
        val close = checkNotNull(findTabControl(shell, R.id.tab_switcher_close_tab, tabId))
        check(close.performClick())
    }

    private fun hasWindowBadge(view: View, tabId: String): Boolean {
        val card = findTabControl(view, R.id.tab_switcher_tab, tabId) ?: error("Missing switcher card for $tabId")
        return card.contentDescription.toString().contains(view.context.getString(R.string.mini_window_badge))
    }

    private fun findTabControl(view: View, controlId: Int, tabId: String): View? {
        if (view.id == controlId && view.tag == tabId) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findTabControl(view.getChildAt(index), controlId, tabId)?.let { return it }
            }
        }
        return null
    }

    @JvmStatic
    fun deniedNavigationDoesNotFetchIcons(activity: MainActivity, instrumentation: Instrumentation) {
        val requests = AtomicInteger()
        val denied = AtomicBoolean()
        B1LoopbackPage(page.toByteArray(), onReadStarted = { requests.incrementAndGet() }).use { server ->
            lateinit var browser: BrowserPage
            val layer = instrumentation.onUi {
                val layer = FrameLayout(activity)
                val mini = MiniBrowserView(activity, object : MiniBrowserHost {
                    override fun openInFull(tab: MiniPersonalTab<GeckoSession>) = Unit
                    override fun openPrivateLink(address: String) = error("Unexpected Private link route")
                    override fun createPersonalTab(address: String): MiniPersonalTab<GeckoSession> {
                        browser = ProfileManager(activity).openPersonal(activity, address, object : BrowserPage.Events {
                            override fun onTitle(title: String) = Unit
                            override fun onLoadRequest(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
                                if (request.uri != server.url) return null
                                denied.set(true)
                                return GeckoResult.fromValue(AllowOrDeny.DENY)
                            }
                        })
                        return geckoPersonalTab("b39-denied", browser)
                    }
                })
                layer.addView(mini, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                activity.addContentView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                mini.openLink(server.url, MiniState.FLOAT)
                layer
            }
            try {
                await("the host to deny Gecko's navigation before it commits") { denied.get() }
                SystemClock.sleep(1_000)
                check(requests.get() == 0) { "A denied page received an HTTP request" }
            } finally {
                instrumentation.onUi {
                    try {
                        (layer.getChildAt(0) as MiniBrowserView).close()
                        browser.close()
                    } finally {
                        (layer.parent as? ViewGroup)?.removeView(layer)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun fullTabDelegates(
        activity: MainActivity,
        instrumentation: Instrumentation,
        click: Consumer<String>,
    ) {
        B1LoopbackPage(fullDelegatePage.toByteArray()).use { server ->
            val fixture = instrumentation.onUi { FullTabRouting(activity, server.url) }
            try {
                await("the full delegate fixture's original tab") {
                    instrumentation.onUi { fixture.events.title == "B39 original full page" }
                }
                instrumentation.onUi(fixture::seatTabsAndShowOriginal)
                click.accept("B39 open full prompt")
                await("the full browser's prompt delegate callback") {
                    instrumentation.onUi { fixture.events.prompt == "B39 full alert" }
                }
                click.accept("B39 open full popup")
                await("the full browser's popup delegate callback") {
                    instrumentation.onUi { fixture.events.popup == CATALOGUE + "b9-links.html" }
                }
                click.accept("B39 open full download")
                await("the full browser's download response callback") {
                    instrumentation.onUi { fixture.events.download == CATALOGUE + "b9/download" }
                }
                click.accept("B39 follow full link")
                await("the original full page navigating through its ordinary delegate") {
                    instrumentation.onUi {
                        fixture.events.title == "Fixture downloads and app links" &&
                            CATALOGUE + "b9-links.html" in fixture.events.navigations
                    }
                }
                instrumentation.onUi(fixture::reseatWithUpdatedFullDelegate)
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    @JvmStatic
    fun shortDockCompanion(activity: MainActivity, instrumentation: Instrumentation) {
        awaitWorkspace(activity, instrumentation)
        B1LoopbackPage(page.toByteArray()).use { server ->
            val fixture = instrumentation.onUi {
                LoadedTab(activity, server.url, controls = true, heightLimit = 600).also {
                    it.mini.setWideLayout(false)
                    it.open(MiniState.DOCK_BOTTOM)
                }
            }
            try {
                await("the initial bottom dock") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                instrumentation.onUi {
                    val viewport = fixture.mini.height / fixture.density
                    val fraction = listOf(0.35f, 0.50f, 0.65f).firstOrNull { viewport * it in 150f..225f }
                        ?: error("The fixture needs a 150–225 dp dock, viewport was $viewport dp")
                    fixture.mini.controller.snapDock(fraction)
                }
                await("the short dock after resizing") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                instrumentation.onUi {
                    val height = fixture.mini.controller.snapshot.layout.bounds?.height ?: 0f
                    check(height in 150f..225f) { "The fixture must leave a short dock, got $height dp" }
                    val ask = arrayListOf<View>()
                    fixture.mini.findViewsWithText(ask, activity.getString(R.string.mini_ask), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                    check(ask.single().performClick()) { "Ask opens the Companion in the dock" }
                }
                await("the Companion and visible Gecko page in the same short dock") {
                    instrumentation.onUi {
                        val pageRect = Rect()
                        fixture.companionSurface.isShown && fixture.companionSurface.height > 0 &&
                            fixture.mini.geckoView.getGlobalVisibleRect(pageRect) && pageRect.height() >= fixture.px(48) - 1 &&
                            fixture.mini.controller.snapshot.pageVisible
                    }
                }
                instrumentation.onUi {
                    fixture.hideAncestor()
                    check(!fixture.mini.controller.snapshot.pageVisible) { "A hidden ancestor stops Watch immediately" }
                    check(fixture.mini.geckoView.height > 0) { "A stale nonzero height cannot make a hidden page visible" }
                    fixture.showAncestor()
                }
                await("the page visible after restoring its ancestor") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                instrumentation.onUi {
                    fixture.mini.setWorkspaceKeyboardVisible(true)
                    val collapsed = fixture.mini.controller.snapshot
                    check(collapsed.layout.dockCollapsed && !collapsed.pageVisible)
                    fixture.mini.setWorkspaceKeyboardVisible(false)
                }
                await("the Gecko page visible again after keyboard collapse") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    private class LoadedTab(
        activity: MainActivity,
        private val url: String,
        controls: Boolean = false,
        widthLimit: Int? = null,
        heightLimit: Int? = null,
    ) : AutoCloseable {
        val events = PageEvents()
        val full = ProfileManager(activity).openPersonal(activity, url, events)
        val tab = geckoPersonalTab("b39-transfer", full)
        private val layer = FrameLayout(activity)
        val density = activity.resources.displayMetrics.density
        val companionSurface = View(activity)
        var latestFavicon: Bitmap? = null
            private set
        var returned: MiniPersonalTab<GeckoSession>? = null
            private set
        var askedQuestion: String? = null
            private set
        val mini = MiniBrowserView(activity, object : MiniBrowserHost {
            override val askFromOmnibox: ((String) -> Unit)? =
                if (controls) { question -> askedQuestion = question } else null

            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) {
                returned = tab
                full.view.visibility = View.VISIBLE
            }

            override fun openPrivateLink(address: String) = error("Unexpected Private link route")

            override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) =
                MiniTabPresentation(title = events.title, address = url)

            override fun onMiniPageChanged(tabId: String?, page: MiniTabPresentation?) {
                latestFavicon = page?.favicon
            }
        }, companion = if (controls) MiniCompanion { _, _ -> companionSurface } else null)

        init {
            layer.addView(full.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            layer.addView(mini, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val viewport = activity.findViewById<View>(android.R.id.content)
            val w = widthLimit?.let { minOf(px(it), viewport.width) } ?: MATCH_PARENT
            val h = heightLimit?.let { minOf(px(it), viewport.height) } ?: MATCH_PARENT
            activity.addContentView(layer, FrameLayout.LayoutParams(w, h))
        }

        fun open(mode: MiniState) {
            check(mini.openTab(tab, mode) == MiniTabOpenResult.Opened(tab, null))
            full.view.visibility = View.GONE
        }

        fun px(dp: Int) = (dp * density).roundToInt()
        fun miniCard(): View = generateSequence(mini.geckoView as View) { it.parent as? View }
            .first { it.parent === mini }
        fun dropTarget(): View = mini.findViewById(R.id.mini_drop_target)
        fun bubble(): View = mini.findViewById(R.id.mini_bubble)
        fun hideAncestor() { layer.visibility = View.INVISIBLE }
        fun showAncestor() { layer.visibility = View.VISIBLE }

        fun checkTouchTarget(id: Int, label: String) {
            val target = Rect()
            val control = mini.findViewById<View>(id)
            check(control.getGlobalVisibleRect(target) && target.width() >= px(48) && target.height() >= px(48)) {
                "$label must retain a visible 48 dp target, got $target"
            }
        }

        fun finishDrop(down: Long) {
            val target = dropTarget()
            val x = target.x + target.width / 2f
            val y = target.y + px(28)
            touch(down, MotionEvent.ACTION_MOVE, x, y)
            touch(down, MotionEvent.ACTION_UP, x, y)
            val snapshot = mini.controller.snapshot
            check(snapshot.closed && snapshot.state == MiniState.BUBBLE && !snapshot.visible)
            check(mini.geckoView.session === tab.session) { "Closing keeps the Personal tab" }
        }

        fun touch(down: Long, action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                mini.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        fun atSavedScroll(view: View): Boolean =
            view.isShown && view.width > 0 && tab.session.matchesDocumentScroll(scrollPosition)

        fun verifyProtectedSessionsStayInTheirSourceViews() {
            val contexts = mapOf(
                "private" to TabSessionKind.PRIVATE,
                "personal" to TabSessionKind.PRIVATE,
                "lemma-drive-b39-fixture" to TabSessionKind.DRIVE,
                "ai:b39-fixture" to TabSessionKind.AI,
            )
            for ((context, kind) in contexts) {
                val settings = GeckoSessionSettings.Builder().contextId(context).usePrivateMode(true).build()
                val guardedSession = GeckoSession(settings)
                val original = GeckoView(layer.context).apply { setSession(guardedSession) }
                try {
                    check(geckoTabSessionKind(guardedSession) == kind)
                    val result = mini.openTab(geckoPersonalTab(context, original), MiniState.FLOAT)
                    check(result == MiniTabOpenResult.Refused(kind))
                    check(original.session === guardedSession && mini.geckoView.session === tab.session)
                } finally {
                    original.releaseSession()
                }
            }
        }

        override fun close() {
            try {
                mini.close()
            } finally {
                try {
                    full.close()
                } finally {
                    (layer.parent as? ViewGroup)?.removeView(layer)
                }
            }
        }
    }

    private class FullTabRouting(activity: MainActivity, url: String) : AutoCloseable {
        val events = FullDelegateEvents()
        private val profiles = ProfileManager(activity)
        private val pages = listOf(
            profiles.openPersonal(activity, url, events),
            profiles.openPersonal(activity, "about:blank") {},
            profiles.openPersonal(activity, "about:blank") {},
        )
        private val tabs = pages.mapIndexed { index, page -> geckoPersonalTab("b39-full-$index", page) }
        private val original = tabs.first()
        private val originalDelegates = Delegates(original.session)
        private val fullDelegates = tabs.associate { it.id to Delegates(it.session) }
        private val layer = FrameLayout(activity)
        private var fullTab: MiniPersonalTab<GeckoSession>? = null
        private val mini = MiniBrowserView(activity, object : MiniBrowserHost {
            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) {
                fullTab = tab
                showFull(tab)
            }

            override fun openPrivateLink(address: String) = error("Unexpected Private link route")
        }, MiniOmnibox { _, _, _ -> error("The full routing fixture does not open the omnibox") })

        init {
            pages.forEach { layer.addView(it.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
            showFull(original)
            layer.addView(mini, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            activity.addContentView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        fun seatTabsAndShowOriginal() {
            mini.openTab(original, MiniState.FLOAT)
            check(Delegates(original.session) != originalDelegates)
            pages.first().view.visibility = View.GONE
            mini.openTab(tabs[1], MiniState.FLOAT)
            mini.openTab(tabs[2], MiniState.FLOAT)
            mini.show(MiniState.FULL)
            check(fullTab === tabs[2])
            checkAllFullViewsOwnTheirTabs()
            // Selecting the penultimate ordinary full tab must not need a mini roundtrip.
            showFull(tabs[1])
            check((pages[1].view as GeckoView).session === tabs[1].session)
            check(Delegates(original.session) == originalDelegates) { "Inactive mini members keep their full delegates" }
            showFull(original)
        }

        fun reseatWithUpdatedFullDelegate() {
            val prompt = object : GeckoSession.PromptDelegate {}
            original.session.promptDelegate = prompt
            val latest = Delegates(original.session)
            mini.openTab(original, MiniState.FLOAT)
            check(original.session.promptDelegate !== prompt)
            mini.openTab(tabs[1], MiniState.FLOAT)
            check(Delegates(original.session) == latest) { "Reopening captures the full browser's current delegates" }
            mini.show(MiniState.FULL)
            check(mini.geckoView.session == null)
            tabs.forEach { check(it.fullView.session === it.session) }
            check(Delegates(original.session) == latest)
        }

        private fun checkAllFullViewsOwnTheirTabs() {
            check(mini.geckoView.session == null) { "The hidden mini view must not borrow a retained tab" }
            tabs.forEach { tab ->
                check(tab.fullView.session === tab.session) { "The ordinary full view lost ${tab.id}" }
                check(Delegates(tab.session) == fullDelegates.getValue(tab.id)) {
                    "The ordinary full view lost ${tab.id}'s delegates"
                }
            }
        }

        private fun showFull(tab: MiniPersonalTab<GeckoSession>) {
            pages.forEachIndexed { index, page -> page.view.visibility = if (tabs[index] === tab) View.VISIBLE else View.GONE }
        }

        override fun close() {
            try {
                mini.close()
            } finally {
                try {
                    pages.forEach(BrowserPage::close)
                } finally {
                    (layer.parent as? ViewGroup)?.removeView(layer)
                }
            }
        }
    }

    private data class Delegates(
        val navigation: GeckoSession.NavigationDelegate?,
        val content: GeckoSession.ContentDelegate?,
        val progress: GeckoSession.ProgressDelegate?,
        val prompts: GeckoSession.PromptDelegate?,
        val permissions: GeckoSession.PermissionDelegate?,
    ) {
        constructor(session: GeckoSession) : this(
            session.navigationDelegate, session.contentDelegate, session.progressDelegate,
            session.promptDelegate, session.permissionDelegate,
        )
    }

    private class FullDelegateEvents : BrowserPage.Events {
        var title = ""
        var prompt: String? = null
        var popup: String? = null
        var download: String? = null
        val navigations = mutableListOf<String>()
        override val promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt,
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                this@FullDelegateEvents.prompt = prompt.message
                return GeckoResult.fromValue(prompt.dismiss())
            }
        }

        override fun onTitle(title: String) { this.title = title }
        override fun onLocation(location: String) { navigations += location }
        override fun onExternalResponse(response: WebResponse): Boolean {
            download = response.uri
            return false
        }

        override fun onPopup(location: String, create: (BrowserPage.Events) -> BrowserPage): BrowserPage? {
            popup = location
            return null
        }
    }

    private class PageEvents : BrowserPage.Events {
        var title = ""
        var location = ""
        val pageStarts = mutableListOf<String>()

        override fun onTitle(title: String) { this.title = title }
        override fun onLocation(location: String) { this.location = location }
        override fun onPageStart(location: String) { pageStarts += location }
    }

    internal fun fixturePagePainted(instrumentation: Instrumentation, view: GeckoView,
                                   color: Int = Color.rgb(49, 91, 146)): Boolean {
        val painted = instrumentation.onUi {
            if (!view.isShown || view.width <= 0 || view.height <= 0) return@onUi null
            CompletableFuture<Boolean>().also { result ->
                view.capturePixels().accept({ frame ->
                    val match = try {
                        frame != null && frame.getPixel(frame.width * 9 / 10, frame.height / 2) == color
                    } finally {
                        frame?.recycle()
                    }
                    result.complete(match)
                }, { result.complete(false) })
            }
        } ?: return false
        return try {
            painted.get(1, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            false
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(50)
        }
    }

    private fun awaitWorkspace(activity: MainActivity, instrumentation: Instrumentation) {
        await("the host workspace") {
            instrumentation.onUi {
                val viewport = activity.findViewById<View>(android.R.id.content)
                viewport.width > 0 && viewport.height > 0
            }
        }
    }

    private const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
    private val fullDelegatePage = """
        <!doctype html>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B39 original full page</title>
        <button onclick="alert('B39 full alert')">B39 open full prompt</button>
        <p><a href="${CATALOGUE}b9-links.html" target="_blank">B39 open full popup</a>
        <p><a href="${CATALOGUE}b9/download">B39 open full download</a>
        <p><a href="${CATALOGUE}b9-links.html">B39 follow full link</a>
    """.trimIndent()

    private val page = """
        <!doctype html>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>B39 transfer fixture</title>
        <body bgcolor="#315b92">
        <h1>Personal tab transfer</h1>
        <script>
          const documentId = performance.timeOrigin;
          for (let index = 0; index < 200; index++) {
            const row = document.createElement('p');
            row.textContent = 'Transfer fixture row ' + index;
            document.body.append(row);
          }
          window.addEventListener('load', () => {
            if (location.hash) {
              document.title = 'B39 reloaded ' + documentId;
              return;
            }
            history.pushState({}, '', '#second');
            requestAnimationFrame(() => {
              window.scrollTo(0, 700);
              document.title = 'B39 ready ' + documentId;
            });
          }, {once: true});
          window.addEventListener('popstate', () => {
            document.title = (location.hash ? 'B39 forward ' : 'B39 back ') + documentId;
          });
        </script>
        </body>
    """.trimIndent()
}

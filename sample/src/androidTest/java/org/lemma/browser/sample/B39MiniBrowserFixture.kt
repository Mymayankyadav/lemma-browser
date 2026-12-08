// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.R
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
import org.lemma.browser.shell.mini.MiniCompanion
import org.lemma.browser.shell.mini.MiniOmnibox
import org.lemma.browser.shell.mini.MiniState
import org.lemma.browser.shell.mini.MiniTabPresentation
import org.lemma.browser.shell.tabs.MiniPersonalTab
import org.lemma.browser.shell.tabs.MiniTabOpenResult
import org.lemma.browser.shell.tabs.TabSessionKind
import org.lemma.browser.shell.tabs.geckoPersonalTab
import org.lemma.browser.shell.tabs.geckoTabSessionKind
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.roundToInt

internal object B39MiniBrowserFixture {
    private val scrollPosition = PointF(0f, 700f)

    @JvmStatic
    fun transfer(activity: MainActivity, instrumentation: Instrumentation) {
        B1LoopbackPage(page.toByteArray()).use { server ->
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
                instrumentation.onUi {
                    check(fixture.events.title == title && fixture.events.pageStarts == originalLoads) {
                        "Moving to the mini view reloaded or replaced the document"
                    }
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
                    val x = target.x + target.width / 2f
                    val y = target.y + fixture.px(28)
                    fixture.touch(down, MotionEvent.ACTION_MOVE, x, y)
                    fixture.touch(down, MotionEvent.ACTION_UP, x, y)
                    val snapshot = fixture.mini.controller.snapshot
                    check(snapshot.closed && snapshot.state == MiniState.BUBBLE && !snapshot.visible)
                    check(fixture.mini.geckoView.session === fixture.tab.session) { "Closing keeps the Personal tab" }
                }
            } finally {
                instrumentation.onUi(fixture::close)
            }
        }
    }

    @JvmStatic
    fun narrowDockAddress(activity: MainActivity, instrumentation: Instrumentation) {
        awaitWorkspace(activity, instrumentation)
        B1LoopbackPage(page.toByteArray()).use { server ->
            val fixture = instrumentation.onUi {
                LoadedTab(activity, server.url, controls = true, widthLimit = 640).also {
                    it.mini.setWideLayout(true)
                    it.open(MiniState.DOCK_SIDE)
                }
            }
            try {
                await("the side-docked browser layout") {
                    instrumentation.onUi { fixture.mini.controller.snapshot.pageVisible }
                }
                instrumentation.onUi { fixture.mini.controller.snapDock(0.35f) }
                await("the 35 percent side dock") {
                    instrumentation.onUi {
                        fixture.mini.controller.snapshot.pageVisible &&
                            fixture.mini.controller.snapshot.layout.dockFraction == 0.35f
                    }
                }
                instrumentation.onUi {
                    val layout = fixture.mini.controller.snapshot.layout
                    val windowWidth = checkNotNull(layout.bounds).width
                    check(windowWidth in 96f..225f) { "The fixture must use the narrow toolbar, got $windowWidth dp" }
                    val address = fixture.mini.findViewById<View>(R.id.browser_address)
                    val target = Rect()
                    check(address.getGlobalVisibleRect(target) && target.width() >= fixture.px(48) &&
                        target.height() >= fixture.px(48)
                    ) { "The visible omnibox must retain a 48 dp target in the 35 percent side dock" }
                    check(layout.pageLayoutWidth == 360f && fixture.mini.geckoView.width == fixture.px(360))
                    check(layout.pageScale < 1f && fixture.mini.geckoView.scaleX < 1f)
                    check(address.performClick())
                }
                await("the omnibox mounted at the expanded window width") {
                    instrumentation.onUi {
                        val omnibox = fixture.omniboxSurface
                        omnibox.isShown && omnibox.width > 0 &&
                            omnibox.width == fixture.miniCard().width && !fixture.mini.controller.snapshot.pageVisible
                    }
                }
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
        val omniboxSurface = View(activity)
        val companionSurface = View(activity)
        var returned: MiniPersonalTab<GeckoSession>? = null
            private set
        val mini = MiniBrowserView(activity, object : MiniBrowserHost {
            override fun openInFull(tab: MiniPersonalTab<GeckoSession>) {
                returned = tab
                full.view.visibility = View.VISIBLE
            }

            override fun openPrivateLink(address: String) = error("Unexpected Private link route")

            override fun presentationFor(tab: MiniPersonalTab<GeckoSession>) =
                MiniTabPresentation(title = events.title, address = url)
        }, MiniOmnibox { _, parent, _ ->
            check(controls) { "The transfer fixture does not open the omnibox" }
            parent.addView(omniboxSurface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            AutoCloseable { parent.removeView(omniboxSurface) }
        }, if (controls) MiniCompanion { _, _ -> companionSurface } else null)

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
        fun hideAncestor() { layer.visibility = View.INVISIBLE }
        fun showAncestor() { layer.visibility = View.VISIBLE }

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

    private class PageEvents : BrowserPage.Events {
        var title = ""
        val pageStarts = mutableListOf<String>()

        override fun onTitle(title: String) { this.title = title }
        override fun onPageStart(location: String) { pageStarts += location }
    }

    private fun fixturePagePainted(instrumentation: Instrumentation, view: GeckoView): Boolean {
        val painted = instrumentation.onUi {
            if (!view.isShown || view.width <= 0 || view.height <= 0) return@onUi null
            CompletableFuture<Boolean>().also { result ->
                view.capturePixels().accept({ frame ->
                    val match = try {
                        frame != null && frame.getPixel(frame.width * 9 / 10, frame.height / 2) ==
                            Color.rgb(49, 91, 146)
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

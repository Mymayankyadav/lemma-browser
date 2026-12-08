// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PointF
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager
import org.lemma.browser.shell.mini.MiniBrowserHost
import org.lemma.browser.shell.mini.MiniBrowserView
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

    private class LoadedTab(activity: MainActivity, private val url: String) : AutoCloseable {
        val events = PageEvents()
        val full = ProfileManager(activity).openPersonal(activity, url, events)
        val tab = geckoPersonalTab("b39-transfer", full)
        private val layer = FrameLayout(activity)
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
        }, MiniOmnibox { _, _, _ -> error("The transfer fixture does not open the omnibox") })

        init {
            layer.addView(full.view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            layer.addView(mini, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            activity.addContentView(layer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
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

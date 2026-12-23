// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Instrumentation
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import org.json.JSONObject
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DrivePolicy
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.ScrollDirection
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.classify.ProviderOrigins
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.BrowserSurfaceTheme
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.GeckoSession
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * B48 · "hard sites". Drive runs a scripted Claude against nine kinds of page that defeat a map-only driver, through
 * the real [StepRunner] and [GeckoDriveBrowser]. Every step asserts what reached the page (the page writes its own
 * result into its text), not what the step reported. A failure names the step.
 *
 * Pages are served at http://127.0.0.1:8765 by the host fixture server (testing/fixtures/b48-*.html); the one
 * cross-origin frame is served by the device on 127.0.0.1:8766.
 */
internal object B48HardSitesFixture {
    private const val ROOT = "http://127.0.0.1:8765"

    // ------------------------------------------------------------------------------------------------- the seat

    /** A Drive seat on one page, and the scripted Claude's hands and eyes on it. */
    internal class Seat(
        val activity: MainActivity, val test: Instrumentation, page: URI, private val allowedPorts: Set<Int>,
        taskTabs: Boolean = false, private val gate: (() -> CompletableFuture<GuardLease>)? = null,
        personalHandoff: ((String, GeckoSession, URI?) -> Unit)? = null,
        onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
        private val ask: Boolean = false,
    ) : AutoCloseable {
        private val scheduler = AndroidDriveScheduler()
        val extension: WebExtension
        lateinit var browser: GeckoDriveBrowser
        lateinit var runner: StepRunner
        private lateinit var lifecycle: DriveLifecycle
        private lateinit var chrome: DriveChrome
        var step = "start"

        init {
            val installed = CompletableFuture<WebExtension>()
            val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
            test.onUi {
                PageMapper.install(runtime).accept({ extension -> installed.complete(checkNotNull(extension)) },
                    { error -> installed.completeExceptionally(checkNotNull(error)) })
            }
            extension = installed.get(90, TimeUnit.SECONDS)
            test.onUi {
                val view = DriveGeckoView(activity)
                lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
                browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable, ::allows,
                    { false }, taskTabs, onTabSession, personalHandoff)
                if (taskTabs) browser.enableTaskTabs()
                val fixturePolicy = DrivePolicy { context ->
                    // The seat's own site rules are not under test here. What is: a payment, sign-in or
                    // human-check frame is the Owner's, and so is anything private.
                    val frame = context.frameOrigin ?: context.target?.frameOrigin
                    val provider = frame?.let(ProviderOrigins::handoff)
                    when {
                        provider != null -> provider
                        // A frame is judged by its own origin. This seat lists none: input into any other cross-origin
                        // frame is the Owner's to allow (Part E's positive case is B48FramesFixture).
                        frame != null -> StepPermission.Block
                        context.target?.sensitive == true ->
                            StepPermission.YourTurn("Enter sensitive information yourself", "Sensitive information stays in the browser.")
                        ask -> StepPermission.Ask()
                        else -> StepPermission.Allow
                    }
                }
                val policy = if (taskTabs) browser.protectTaskPolicy(fixturePolicy) { _, _ -> } else fixturePolicy
                runner = StepRunner(browser, policy, {
                    gate?.invoke() ?: CompletableFuture.completedFuture(object : GuardLease {
                        override fun finish() = CompletableFuture.completedFuture(true)
                        override fun cancel() = Unit
                    })
                }, {}, scheduler, onState = {
                    chrome.update(it, "Claude", "Hard-site fixture", SystemClock.elapsedRealtime() + 600_000)
                    if (taskTabs && it.mode == DriveMode.STOPPED) browser.close()
                })
                chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, { runner.pause(PauseReason.TAKE_OVER) },
                    { runner.giveBack() }, { runner.stop() }, { id, choice -> runner.decide(id, choice) },
                    browser::crop, browser::locate, runner::pause, browser::locateForDisplay, { browser.refreshApproval(runner, it) })
                chrome.setBrowserView(view)
                if (taskTabs) chrome.setTaskGroup(browser::tabs, browser::selectOwnerTab,
                    browser::openOwnerPrivateTab, browser::closeOwnerTab, { emptyList() }, {},
                    switchMode = browser::switchOwnerProfile, canSwitch = { personalHandoff != null },
                    openPersonal = browser::openOwnerPersonalTab,
                    pendingRequest = { runner.hasPendingWork() || browser.hasPendingRequests() })
                // The app draws edge to edge on Android 15. Anything tapped must sit inside the system bars,
                // or a real tap can land on a system window.
                activity.setContentView(FrameLayout(activity).apply {
                    addView(chrome, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    setOnApplyWindowInsetsListener { host, insets ->
                        if (Build.VERSION.SDK_INT >= 30) {
                            val bars = insets.getInsets(WindowInsets.Type.systemBars())
                            host.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        } else {
                            @Suppress("DEPRECATION")
                            host.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                                insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                        }
                        insets
                    }
                    requestApplyInsets()
                })
                browser.openOwnerPage(page)
            }
        }

        private fun allows(uri: URI) = uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port in allowedPorts &&
            uri.rawUserInfo == null

        fun useTaskControls() = test.onUi {
            chrome.setBrowserSurfaceOptions(BrowserSurfaceOptions(enabled = true, theme = BrowserSurfaceTheme.DAY, v12 = true))
        }

        /** Exercise DriveInputFrame's ACTION_DOWN handling as well as the real mode button. */
        fun tapPrivateMode() {
            test.waitForIdleSync()
            val rect = test.onUi {
                val button = b50Button(chrome, "Private")
                Rect().also { check(button.isEnabled && button.isShown && button.getGlobalVisibleRect(it)) }
            }
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, rect.exactCenterX(), rect.exactCenterY(), 0)
                try { test.sendPointerSync(event) } finally { event.recycle() }
            }
            test.waitForIdleSync()
        }

        fun checkModeUnavailable() = test.onUi {
            check(!b50Button(chrome, "Private").isEnabled)
        }

        fun openGroupRowInPersonal(number: String) {
            check(b50Button(chrome, "Drive tabs").performClick())
            val row = b50Views(chrome).filterIsInstance<Button>().single { it.text.startsWith("Private $number ·") }
            check(row.isShown && row.performLongClick())
            val action = b50Views(chrome).filterIsInstance<Button>().single {
                it.isShown && it.text == "Open in Personal tab"
            }
            check(action.performClick())
        }

        fun modeLabels(): List<String> = b50Labels(chrome)
        fun chooseMode(label: String) { b50Button(chrome, label).performClick() }

        /** B66 · the permission card: whether it shows its picture, and whether a choice can be made. */
        fun cardPicture(): Boolean = b50Views(chrome).any {
            it is ImageView && it.isShown && it.drawable != null && it.contentDescription?.startsWith("Preview of ") == true
        }
        fun cardChoice(label: String): Boolean =
            b50Views(chrome).filterIsInstance<Button>().any { it.isShown && it.text.toString() == label && it.isEnabled }

        fun at(name: String) { step = name }

        fun fail(message: String): Nothing = throw AssertionError("B48 hard-site step failed: $step: $message")

        fun expect(condition: Boolean, message: () -> String) {
            if (!condition) fail(message())
        }

        fun read(scope: PageScope = PageScope.PAGE): JSONObject? =
            runCatching { test.onUi { browser.read(PageRead(scope)) }.get(5, TimeUnit.SECONDS).data }.getOrNull()

        fun entries(map: JSONObject): List<JSONObject> = map.getJSONArray("elements").let { array ->
            (0 until array.length()).map(array::getJSONObject)
        }

        /** Poll the page map until [ready] holds. */
        fun awaitMap(timeout: Long = 30_000, ready: (JSONObject) -> Boolean): JSONObject {
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < deadline) {
                val map = read()
                if (map != null && ready(map)) return map
                SystemClock.sleep(120)
            }
            fail("the page map never showed what the page should show")
        }

        fun hasText(map: JSONObject, prefix: String) =
            entries(map).any { it.optString("role") == "text" && it.optString("name").startsWith(prefix) }

        fun awaitText(prefix: String): JSONObject = awaitMap { hasText(it, prefix) }

        fun textAfter(map: JSONObject, prefix: String): String? =
            entries(map).firstOrNull { it.optString("role") == "text" && it.optString("name").startsWith(prefix) }
                ?.optString("name")?.removePrefix(prefix)?.trim()

        fun entry(map: JSONObject, name: String): JSONObject = entries(map).firstOrNull {
            it.optString("name") == name && it.optString("role") != "text"
        } ?: fail("the map has no control named '$name': ${entries(map).map { it.optString("name") }}")

        fun ref(map: JSONObject, name: String) = ElementRef(map.getString("id"), entry(map, name).getString("ref"))

        fun run(vararg steps: DriveStep): List<StepResult> =
            test.onUi { runner.run(steps.toList()) }.get(40, TimeUnit.SECONDS)

        fun applied(drive: DriveStep): StepResult {
            val result = run(drive).single()
            expect(result.outcome == StepOutcome.APPLIED) { "$drive ended ${result.outcome} (${result.code})" }
            return result
        }

        fun refused(drive: DriveStep): StepResult {
            val result = run(drive).single()
            expect(result.outcome != StepOutcome.APPLIED) { "$drive must be refused but was applied" }
            return result
        }

        /** The scripted Claude looks at the screen: the Drive screenshot, with marks on the mapped controls. */
        fun screenshot(): DriveScreenshot {
            val deadline = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < deadline) {
                val page = runCatching {
                    test.onUi { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true, marks = true)) }.get(8, TimeUnit.SECONDS)
                }.getOrNull()
                page?.screenshot?.recycle()
                page?.visual?.let { return it }
                SystemClock.sleep(150)
            }
            fail("no screenshot could be taken")
        }

        /** A point well inside a mapped control, from the mark its number label sits on (the control's top left). */
        fun insideControl(shot: DriveScreenshot, ref: ElementRef): ScreenPoint {
            val mark = shot.marks.firstOrNull { it.ref == ref.ref } ?: fail("the screenshot has no mark for ${ref.ref}")
            return ScreenPoint((mark.left + 28).coerceAtMost(shot.width - 1), (mark.top + 28).coerceAtMost(shot.height - 1))
        }

        fun start() {
            at("the page loads")
            awaitMap { it.optString("title").isNotEmpty() }
            at("Start: the Owner hands the page to Claude")
            expect(test.onUi(runner::giveBack)) { "the seat refused to start" }
            expect(test.onUi { runner.state.mode } == DriveMode.DRIVING) { "Start must put the drive in DRIVING" }
        }

        override fun close() {
            test.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }

    internal fun seat(activity: MainActivity, test: Instrumentation, path: String, ports: Set<Int> = setOf(8765), body: (Seat) -> Unit) {
        Seat(activity, test, URI(ROOT + path), ports).use { seat ->
            seat.start()
            body(seat)
        }
    }

    // ---------------------------------------------------------------------------------------------------- sites

    /** Reuse a delivered snapshot across ordinary map churn and a real post-action read. */
    @JvmStatic
    fun publishedRefs(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-react.html") { s ->
        s.at("a guarded published map survives default reads and unsuccessful publications")
        s.awaitText("Count 0")
        fun audited(publish: Boolean) = test.onUi {
            DriveRuntimeFixture.auditedRead(s.browser, PageRead(PageScope.PAGE, publish = publish)) {}
        }.get(8, TimeUnit.SECONDS).data
        val published = audited(true)
        val click = DriveStep.Click(s.ref(published, "Add one"))
        val previous = s.screenshot()
        val cancelledCapture = test.onUi { DriveRuntimeFixture.cancelPublishingCapture(s.browser, previous) }
        s.expect(cancelledCapture.get(10, TimeUnit.SECONDS)) {
            "a cancelled screenshot publication must recycle only its provisional pixels and preserve the prior image"
        }
        val failed = test.onUi {
            DriveRuntimeFixture.auditedRead(s.browser, PageRead(publish = true)) { error("fixture audit refused") }
        }
        val failure = runCatching { failed.get(8, TimeUnit.SECONDS) }.exceptionOrNull()
        s.expect(failure?.cause?.message == "fixture audit refused") { "an audit failure must interrupt publication" }
        val cancelledAudit = CompletableFuture<Unit>()
        test.onUi {
            val cancelled = DriveRuntimeFixture.auditedRead(s.browser, PageRead(publish = true)) { cancelledAudit.complete(Unit) }
            check(cancelled.cancel(false))
        }
        cancelledAudit.get(8, TimeUnit.SECONDS)
        repeat(9) { checkNotNull(s.read()) }
        s.applied(click)
        s.awaitText("Count 1")
        s.at("a guarded post-action map and pagination reads do not replace the published map")
        s.expect(s.hasText(audited(false), "Count 1")) { "the post-action read must see the increment" }
        repeat(9) { checkNotNull(s.read()) }
        s.applied(click)
        s.awaitText("Count 2")
        s.at("a new document at the same address rejects the old ref")
        s.applied(DriveStep.Reload)
        s.awaitText("Count 0")
        val stale = s.refused(click)
        s.expect(stale.code == "stale_ref") { "the former document must return stale_ref, got ${stale.code}" }
        s.expect(s.hasText(checkNotNull(s.read()), "Count 0")) { "the new document was touched" }
    }

    /** 1 · A React-style page: div buttons with no role and one delegated listener on the root. */
    @JvmStatic
    fun react(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-react.html") { s ->
        s.at("the map names the div buttons as clickable")
        val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Add one" } }
        s.expect(s.entry(map, "Add one").optString("role") == "clickable") { "a div button must map as clickable" }
        s.expect(s.entry(map, "Add one").optString("where") == "in_view") { "every control says where it is" }

        s.at("Claude clicks Add one by ref, twice")
        s.applied(DriveStep.Click(s.ref(map, "Add one")))
        s.awaitText("Count 1")
        s.applied(DriveStep.Click(s.ref(s.read()!!, "Add one")))
        s.awaitText("Count 2")

        s.at("Claude takes a screenshot and taps Reset count by point")
        val shot = s.screenshot()
        val fresh = s.read()!!
        val tap = s.applied(DriveStep.PointTap(shot.ref, s.insideControl(shot, s.ref(fresh, "Reset count"))))
        s.awaitText("Count 0")
        s.expect(tap.changed.content) { "the tap changed the page's content and must say so" }
        s.expect(tap.settled) { "the page went quiet and must say so" }
    }

    /** 2 · A closed shadow-root widget: only the browser can see into it, and a tap reaches the button inside. */
    @JvmStatic
    fun shadow(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-shadow.html") { s ->
        s.at("the map reaches into the closed shadow root")
        val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Shadow action" } }
        s.at("Claude clicks the button inside the closed root")
        s.applied(DriveStep.Click(s.ref(map, "Shadow action")))
        s.awaitText("Shadow clicked")
    }

    /** 3 · A booking widget in a frame from another origin: mapped and identified, read-only for input. */
    @JvmStatic
    fun booking(activity: MainActivity, test: Instrumentation) {
        val childOrigin = "http://127.0.0.1:8766"
        FramePage(8766, """
            <!doctype html><title>Booking widget</title><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>body{font:18px system-ui;margin:8px} button,input{font:18px system-ui;padding:14px}</style>
            <label for="guests">Guests</label> <input id="guests" type="number" value="2">
            <button type="button" onclick="document.getElementById('result').textContent = 'Frame form applied'">Reserve table</button>
            <p id="result">Frame form pending</p>
        """.trimIndent()).use {
            seat(activity, test, "/b48-booking.html", setOf(8765, 8766)) { s ->
                s.at("the frame's controls are in the map, with the origin the browser holds for it")
                val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Reserve table" } }
                val reserve = s.entry(map, "Reserve table")
                s.expect(reserve.optString("frame") == childOrigin) { "the frame control must carry its origin: $reserve" }
                s.expect(s.entry(map, "Top control").optString("frame").isEmpty()) { "the top document has no frame origin" }
                val refs = s.entries(map).mapNotNull { it.optString("ref").takeIf(String::isNotEmpty) }
                s.expect(refs.toSet().size == refs.size) { "refs must be unique across the page and its frame: $refs" }
                s.expect(s.hasText(map, "Frame form pending")) { "the frame's own text is read" }

                s.at("Claude uses the top document's control")
                s.applied(DriveStep.Click(s.ref(map, "Top control")))
                s.awaitText("Top control used")

                // Input into a cross-origin frame needs native input proofs that only the top document has; it is refused
                // rather than sent unproved, and nothing reaches the frame.
                s.at("a click inside the cross-origin frame is refused and the frame is untouched")
                s.refused(DriveStep.Click(s.ref(s.read()!!, "Reserve table")))
                s.expect(s.hasText(s.read()!!, "Frame form pending")) { "the refused click must not reach the frame" }

                s.at("a tap on the frame by point is refused too (an unlisted frame is not the Owner's to skip)")
                val shot = s.screenshot()
                val result = s.refused(DriveStep.PointTap(shot.ref, ScreenPoint(shot.width / 2, (shot.height * 0.80).toInt())))
                s.expect(result.code == "site_not_allowed") { "a point in an unproven frame is site_not_allowed: ${result.code}" }
                s.expect(s.hasText(s.read()!!, "Frame form pending")) { "the refused tap must not reach the frame" }
            }
        }
    }

    /** 4 · A canvas button: nothing in the page names it. Claude must look, then tap where it saw it. */
    @JvmStatic
    fun canvas(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-canvas.html") { s ->
        s.at("Claude takes a screenshot: the canvas is covered solid, never shown")
        val shot = s.screenshot()
        val cx = shot.width / 2
        val cy = (shot.height * 0.15).toInt()
        val covered = shot.pixels.getPixel(cx, cy)
        s.expect(Color.red(covered) in 100..116 && Color.green(covered) in 100..116 && Color.blue(covered) in 100..116) {
            "the canvas region must be painted solid grey in the screenshot, was #${Integer.toHexString(covered)}"
        }

        s.at("Claude taps the middle of the canvas, where the button is")
        val tap = s.applied(DriveStep.PointTap(shot.ref, ScreenPoint(cx, cy)))
        s.awaitText("Canvas button hit")
        s.expect(tap.changed.content) { "the canvas tap changed the page" }

        s.at("after the page scrolls, the old screenshot is stale and a tap with it is refused")
        val before = s.screenshot()
        s.applied(DriveStep.Scroll(ScrollDirection.DOWN))
        val stale = s.refused(DriveStep.PointTap(before.ref, ScreenPoint(cx, cy)))
        s.expect(stale.outcome == StepOutcome.BLOCKED && stale.code == "stale_screenshot") { "stale tap: ${stale.outcome} ${stale.code}" }
    }

    /** 5 · A range slider: a drag changes the value; the page says what value it holds. */
    @JvmStatic
    fun slider(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-slider.html") { s ->
        s.at("the map names the slider")
        val map = s.awaitMap { m -> s.entries(m).any { it.optString("role") == "slider" } }
        val slider = s.entries(map).first { it.optString("role") == "slider" }
        val ref = ElementRef(map.getString("id"), slider.getString("ref"))
        s.at("Claude drags the thumb from the left towards the right")
        val shot = s.screenshot()
        val start = s.insideControl(shot, ref)
        val from = ScreenPoint(((shot.width * 0.12).toInt()).coerceAtLeast(1), start.y)
        val to = ScreenPoint((shot.width * 0.82).toInt(), start.y)
        s.applied(DriveStep.PointDrag(shot.ref, from, to))
        val after = s.awaitMap { m -> (s.textAfter(m, "Volume")?.toIntOrNull() ?: 0) >= 60 }
        s.expect((s.textAfter(after, "Volume")?.toIntOrNull() ?: 0) in 60..100) { "the slider value after the drag" }
    }

    /** 6 · A search with no button: Enter is the only way to run it. */
    @JvmStatic
    fun enterOnlySearch(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-search.html") { s ->
        val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Search the catalogue" } }
        s.at("Claude types the query into the field")
        s.applied(DriveStep.Type(s.ref(map, "Search the catalogue"), "pune"))
        s.at("Claude presses Enter: the form's submit, on the focused field")
        val result = s.applied(DriveStep.Key(DriveKey.ENTER))
        s.awaitText("Results for pune")
        s.expect(result.changed.url || result.changed.content) { "Enter ran the search and must say the page changed" }
        s.at("a typed key with nothing focused is refused not_focused")
        val none = s.refused(DriveStep.Key(DriveKey.ENTER))
        s.expect(none.code == "not_focused") { "no recipient: ${none.code}" }
    }

    /** 7 · A cookie banner over the page: Claude reads it, answers it, then reaches the page. */
    @JvmStatic
    fun cookieBanner(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-cookie.html") { s ->
        s.at("the banner and its choices are in the map")
        val map = s.awaitMap { m -> s.entries(m).any { it.optString("name") == "Reject all" } }
        s.expect(s.hasText(map, "We use cookies")) { "the banner's text is read" }
        s.at("Claude rejects the cookies")
        s.applied(DriveStep.Click(s.ref(map, "Reject all")))
        val gone = s.awaitText("Cookies rejected")
        s.expect(s.entries(gone).none { it.optString("name") == "Reject all" }) { "the banner must be gone" }
        s.at("the page behind it is reachable")
        s.applied(DriveStep.Click(s.ref(gone, "Open recipe")))
        s.awaitText("Recipe opened")
    }

    /** 8 · A scroller inside the page: a scroll at a point moves that scroller, not the page. */
    @JvmStatic
    fun nestedScroller(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-scroller.html") { s ->
        s.at("Claude looks, then scrolls the inner list by point")
        val shot = s.screenshot()
        val scroll = s.applied(DriveStep.PointScroll(shot.ref, ScreenPoint(shot.width / 2, (shot.height * 0.40).toInt()), 0, 700))
        val map = s.awaitMap { m -> (s.textAfter(m, "Inner scroll")?.toIntOrNull() ?: 0) > 0 }
        s.expect((s.textAfter(map, "Outer scroll")?.toIntOrNull() ?: -1) == 0) { "the page itself must not have scrolled" }
        s.expect(scroll.changed.content) { "the inner scroll changed the page's text" }
    }

    /** 9 · An infinite list: it grows as Claude scrolls, and each step reports that content changed. */
    @JvmStatic
    fun infiniteList(activity: MainActivity, test: Instrumentation) = seat(activity, test, "/b48-infinite.html") { s ->
        s.at("the list starts with its first page")
        s.awaitText("Items loaded 20")
        s.at("Claude scrolls the page and the list loads more")
        val scrolled = s.applied(DriveStep.Scroll(ScrollDirection.DOWN, 3))
        val grown = s.awaitMap { m -> (s.textAfter(m, "Items loaded")?.toIntOrNull() ?: 0) >= 40 }
        s.expect((s.textAfter(grown, "Items loaded")?.toIntOrNull() ?: 0) >= 40) { "more items loaded" }
        s.expect(scrolled.settled) { "the page went quiet after the scroll and must say so" }
        s.at("Claude scrolls by point and waits for the next page")
        val shot = s.screenshot()
        val before = s.textAfter(s.read()!!, "Items loaded")?.toIntOrNull() ?: 0
        s.applied(DriveStep.PointScroll(shot.ref, ScreenPoint(shot.width / 2, shot.height / 2), 0, 1800))
        s.applied(DriveStep.Wait(600))
        s.awaitMap { m -> (s.textAfter(m, "Items loaded")?.toIntOrNull() ?: 0) > before }
    }

    // ------------------------------------------------------------------------------------- the second origin

    /** Device-only HTTP server, bound to loopback, serving one inert synthetic frame. */
    internal class FramePage(port: Int, html: String) : AutoCloseable {
        private val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        private val body = html.toByteArray(Charsets.UTF_8)
        private val worker = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    runCatching {
                        client.soTimeout = 2_000
                        val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while (true) {
                            val line = input.readLine() ?: return@runCatching
                            if (line.isEmpty()) break
                        }
                        client.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            server.close()
            worker.join(3_000)
        }
    }
}

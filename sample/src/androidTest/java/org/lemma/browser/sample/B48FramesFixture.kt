// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.os.SystemClock
import org.json.JSONObject
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveKey
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.MappedPage
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.PreviewField
import org.lemma.browser.agent.ScreenPoint
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepResult
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import org.mozilla.geckoview.WebExtension
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.floor
import kotlin.math.roundToInt

/** Synthetic cross-origin fixture. Select B48FramesFixture#testCrossOriginForm. */
class B48FramesFixture : GuardedBrowserFixtureTest() {
    fun testCrossOriginForm() = crossOriginForm(publish = false)
    fun testPublishedFrameRefsSurviveRepeatedReads() = crossOriginForm(publish = true)
    fun testFocusedSecretInChildReportsSecureField() = crossOriginForm(publish = false, secureFocus = true)
    fun testPointTapInAdmittedFrameApplies() = crossOriginForm(publish = false, admitPoint = true)
    fun testPointTapInUnlistedFrameIsRefused() = crossOriginForm(publish = false, admitPoint = false)
    fun testNestedCrossOriginForm() = crossOriginForm(publish = true, nested = true)
    fun testGatedChildFormRequiresApproval() = crossOriginForm(publish = true, gated = true)
    fun testStepAfterThePageMovedPressesOnce() = crossOriginForm(publish = false, moves = true)

    private fun crossOriginForm(
        publish: Boolean, secureFocus: Boolean = false, admitPoint: Boolean? = null, nested: Boolean = false, gated: Boolean = false,
        moves: Boolean = false,
    ) {
        val childOrigin = "http://127.0.0.1:8766"
        val secureControls = if (secureFocus) """
            <button type="button" onclick="document.getElementById('secret').focus()">Focus field</button>
            <input id="secret" type="password" aria-label="Fixture secret">
        """ else ""
        val pointControls = if (admitPoint != null) """
            <button type="button" style="height:60px;width:160px" onclick="document.getElementById('result')
                .textContent='Frame point applied'">Child point</button>
        """ else ""
        val gatedControl = if (gated) """
            <form action="/gated" method="post"><input type="hidden" name="city" value="Pune">
              <button type="submit">Submit child form</button>
            </form>
        """ else ""
        val countedControl = if (moves) """
            <button type="button" onclick="window.presses = (window.presses || 0) + 1; document.getElementById('result')
                .textContent = 'Frame presses ' + window.presses">Count press</button>
        """ else ""
        val childHtml = """
            <!doctype html><title>Child form</title>
            <form><label for="city">Frame city</label><input id="city" type="text">
            <button type="button" onclick="document.getElementById('result').textContent =
                document.getElementById('city').value === 'Pune' ? 'Frame form applied' : 'Wrong input'">
                Apply frame form</button></form>$pointControls$countedControl<p id="result">Frame form pending</p>$secureControls$gatedControl
        """.trimIndent()
        FixturePage(8766, childHtml).use { child ->
            // In the two point cases the frame's right and bottom edges coincide with the viewport's.
            // Every Drive capture paints a mask witness at CSS [2, 2, 18, 18] (page-capture.js), and marks
            // skip anything that overlaps a mask rectangle. At the default 8 px body margin the top button
            // would sit under that witness and get no badge, so it starts well below it.
            val pointLayout = if (admitPoint == null) "" else """
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>iframe {position:fixed; left:0; bottom:0; width:100vw; height:70vh; border:0}
                  body > button {margin-top:48px}</style>
            """.trimIndent()
            fun open(outerOrigin: String, ancestor: URI? = null) {
                FixturePage(0, """
                    <!doctype html><title>Cross origin frame fixture</title>
                    $pointLayout
                    <button>Top control</button>
                    <iframe title="Fixture child" src="$outerOrigin/" width="300" height="250"></iframe>
                    ${if (moves) "<div style=\"height:3000px\"></div>" else ""}
                """.trimIndent()).use { top ->
                    exercise(URI("http://127.0.0.1:${top.port}/"), childOrigin, publish, secureFocus, admitPoint, ancestor,
                        child.takeIf { gated }, moves)
                }
            }
            if (nested) {
                FixturePage(0, """
                    <!doctype html><title>Middle frame</title>
                    <iframe title="Leaf" src="$childOrigin/" width="254" height="190"></iframe>
                """.trimIndent()).use { middle ->
                    val origin = URI("http://127.0.0.1:${middle.port}")
                    open(origin.toString(), origin)
                }
            } else {
                open(childOrigin)
            }
        }
    }

    private fun exercise(
        top: URI, childOrigin: String, publish: Boolean, secureFocus: Boolean, admitPoint: Boolean?, ancestor: URI?,
        gated: FixturePage?, moves: Boolean,
    ) {
        val activity = b52DriveActivity()
        val instrumentation = instrumentation
        val installed = CompletableFuture<WebExtension>()
        val runtime = instrumentation.onUi { DriveRuntimeFixture.runtime(activity) }
        instrumentation.onUi {
            PageMapper.install(runtime).accept({ extension -> installed.complete(checkNotNull(extension)) },
                { error -> installed.completeExceptionally(checkNotNull(error)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        val scheduler = AndroidDriveScheduler()
        val approvalOffered = CompletableFuture<DriveApproval>()
        val proofs = gated?.let { DriveRuntimeFixture.ProofTrace() }
        val armed = AtomicInteger()
        lateinit var view: DriveGeckoView
        lateinit var browser: GeckoDriveBrowser
        lateinit var runner: StepRunner
        lateinit var lifecycle: DriveLifecycle
        lateinit var chrome: DriveChrome

        val allowedPorts = setOfNotNull(top.port, 8766, ancestor?.port)
        val expectedAncestors = listOfNotNull(ancestor?.toString())
        fun allowed(uri: URI): Boolean = uri.scheme == "http" && uri.host == "127.0.0.1" &&
            uri.port in allowedPorts && uri.rawUserInfo == null
        instrumentation.onUi {
            view = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
            browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable, ::allowed, { false },
                onTabSession = { _, session -> proofs?.attach(session, extension) })
            // A step in the frame is judged by the origin the browser itself holds for that frame (StepTarget.frameOrigin),
            // never by the top document's page address (StepContext.page stays the top document).
            runner = StepRunner(browser, { context ->
                if (allowed(context.page) && context.destination?.let(::allowed) != false &&
                    (context.target == null || context.target?.frameOrigin == childOrigin && admitPoint != false &&
                        context.target?.frameAncestors == expectedAncestors)) {
                    if (context.target?.formMethod != null) StepPermission.Ask(awaitRequest = true) else StepPermission.Allow
                }
                else StepPermission.Block
            }, { context ->
                // This synthetic fixture must never approve a child step under the top site's identity.
                check(allowed(context.page))
                check(context.target == null || context.target?.frameOrigin == childOrigin)
                val lease = object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                }
                if (armed.incrementAndGet() > 1 || !moves) CompletableFuture.completedFuture(lease)
                else CompletableFuture<GuardLease>().also { ready ->
                    // The step is prepared. Move the page under it before the browser may act.
                    checkNotNull(view.session).panZoomController.scrollBy(ScreenLength.zero(), ScreenLength.fromPixels(20.0),
                        PanZoomController.SCROLL_BEHAVIOR_AUTO)
                    scheduler.after(1_000) { ready.complete(lease) }
                }
            }, {}, scheduler, onState = {
                chrome.update(it, "Claude", "Cross-origin fixture", SystemClock.elapsedRealtime() + 60_000)
                it.approval?.let(approvalOffered::complete)
            })
            chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, { runner.pause(PauseReason.TAKE_OVER) },
                { runner.giveBack() }, { runner.stop() }, { id, choice -> runner.decide(id, choice) },
                browser::crop, browser::locate, runner::pause, browser::locateForDisplay, { browser.refreshApproval(runner, it) })
            chrome.setBrowserView(view)
            activity.setContentView(chrome)
            browser.openOwnerPage(top)
        }
        try {
            fun read(): JSONObject = instrumentation.onUi { browser.read(PageRead(PageScope.PAGE)) }
                .get(4, TimeUnit.SECONDS).data
            fun entries(map: JSONObject): List<JSONObject> = map.getJSONArray("elements").let { array ->
                (0 until array.length()).map(array::getJSONObject)
            }
            fun target(map: JSONObject, name: String): JSONObject = entries(map).single {
                it.optString("name") == name && it.optString("role") != "text"
            }
            fun ref(map: JSONObject, name: String): ElementRef = ElementRef(map.getString("id"), target(map, name).getString("ref"))
            fun awaitMap(predicate: (JSONObject) -> Boolean): JSONObject {
                val deadline = SystemClock.elapsedRealtime() + 30_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    val map = runCatching { read() }.getOrNull()
                    if (map != null && predicate(map)) return map
                    SystemClock.sleep(100)
                }
                error("Cross-origin fixture map did not contain the expected document or controls")
            }
            awaitMap { it.optString("title") == "Cross origin frame fixture" }
            check(instrumentation.onUi(runner::giveBack))
            // Give back adds the native driving band beside the weighted page. A map of the first button
            // alone can precede that traversal. Keep the same map deadline and publish only after layout.
            val laidOut = CompletableFuture<Unit>()
            if (gated != null) instrumentation.onUi {
                chrome.postOnAnimation { chrome.postOnAnimation { laidOut.complete(Unit) } }
            }
            fun submitReady(map: JSONObject) = entries(map).any {
                it.optString("name") == "Submit child form" && it.optString("frame") == childOrigin &&
                    it.optString("role") == "button" && it.optString("type") == "submit" &&
                    it.optString("where") == "in_view" && it.optString("ref").isNotEmpty() &&
                    it.optJSONObject("states")?.optBoolean("disabled") != true
            }
            val ready = awaitMap { map ->
                entries(map).any { it.optString("name") == "Apply frame form" } &&
                    (gated == null || laidOut.isDone && submitReady(map) && instrumentation.onUi {
                        check(runner.state.mode == DriveMode.DRIVING) { "Drive paused before the child submission" }
                        browser.isAvailable() && view.isLaidOut && view.width > 0 && view.height > 0 &&
                            !view.isLayoutRequested && !chrome.isLayoutRequested
                    })
            }
            val mapped = if (!publish) ready else instrumentation.onUi {
                DriveRuntimeFixture.auditedRead(browser, PageRead(PageScope.PAGE, publish = true)) {}
            }.get(8, TimeUnit.SECONDS).data
            val field = target(mapped, "Frame city")
            val button = target(mapped, "Apply frame form")
            check(field.getString("frame") == childOrigin && button.getString("frame") == childOrigin)
            check(target(mapped, "Top control").optString("frame").isEmpty())
            val refs = entries(mapped).mapNotNull { it.optString("ref").takeIf(String::isNotEmpty) }
            check(refs.toSet().size == refs.size)

            fun run(step: DriveStep): StepResult = instrumentation.onUi { runner.run(listOf(step)) }
                .get(35, TimeUnit.SECONDS).single()
            fun applied(step: DriveStep): StepResult = run(step).also { result ->
                check(result.outcome == StepOutcome.APPLIED) {
                    "${step.kind} did not apply: ${result.outcome} (${result.code})"
                }
            }
            if (gated != null) {
                check(submitReady(mapped)) { "Published child submit control is unavailable" }
                val (submitted, ended) = instrumentation.onUi {
                    val receipt = runner.run(listOf(DriveStep.Click(ref(mapped, "Submit child form"))))
                    // A refused step can finish without opening a sheet. Capture only the native outcome
                    // and bounded proof stages on the runner thread, never form contents or addresses.
                    receipt to receipt.handle { results, failure ->
                        val step = results?.singleOrNull()
                        "outcome=${step?.outcome} code=${step?.code} error=${failure?.javaClass?.simpleName} " +
                            "mode=${runner.state.mode} pause=${runner.state.pauseReason} proofs=[$proofs]"
                    }
                }
                val approval = try {
                    CompletableFuture.anyOf(approvalOffered, ended).get(25, TimeUnit.SECONDS)
                } catch (timeout: TimeoutException) {
                    throw AssertionError("No child approval in 25s. Done=${submitted.isDone} posts=${gated.submissions.get()}", timeout)
                }
                check(approval is DriveApproval) { "Child submission ended before approval. $approval posts=${gated.submissions.get()}" }
                check(approval.target?.fields == listOf(PreviewField("city", "Pune", false))) {
                    "Part E Done 3: the Owner must see the held child form fields"
                }
                check(gated.submissions.get() == 0 && !submitted.isDone) { "The frame request must remain held before approval" }
                SystemClock.sleep(StepRunner.APPROVAL_TAP_GUARD_MS)
                check(instrumentation.onUi { runner.decide(approval.id, ApprovalChoice.ALLOW_ONCE) })
                val result = submitted.get(35, TimeUnit.SECONDS).single()
                check(result.outcome == StepOutcome.APPLIED) { "The approved child submission did not apply: $result" }
                check(gated.submissions.get() == 1) { "Only the approved request may reach the fixture server" }
                awaitMap { map -> entries(map).any { it.optString("name") == "Gated child form applied" } }
                return
            }
            if (admitPoint != null) {
                // A Drive screenshot exists only once the browser has proved a stable, painted, masked capture
                // (PageMapper drops it, with visual == null, while the plan, compositor frame or geometry is still
                // moving, as on a cold first page). Wait for that proof, as B48HardSitesFixture.screenshot() does;
                // every assertion below runs once, on the screenshot the browser actually retained.
                fun provenScreenshot(): MappedPage {
                    val deadline = SystemClock.elapsedRealtime() + 20_000
                    while (SystemClock.elapsedRealtime() < deadline) {
                        val page = runCatching {
                            instrumentation.onUi { browser.read(PageRead(PageScope.VIEWPORT, screenshot = true, marks = true)) }
                                .get(8, TimeUnit.SECONDS)
                        }.getOrNull()
                        page?.screenshot?.recycle()
                        if (page?.visual != null) return page
                        SystemClock.sleep(150)
                    }
                    error("The point fixture never produced a proven Drive screenshot")
                }
                val page = provenScreenshot()
                val shot = checkNotNull(page.visual)
                // Only the top button can have a mark. The opaque frame must remain masked.
                val topRef = ref(page.data, "Top control").ref
                shot.marks.single { it.ref == topRef }
                val child = target(page.data, "Child point")
                check(child.getString("frame") == childOrigin && child.getString("role") == "button")
                check(shot.marks.none { it.ref == child.getString("ref") })
                val frame = entries(page.data).single {
                    it.optString("role") == "frame" && it.optBoolean("opaque")
                }.getJSONArray("rect")
                val rect = child.getJSONArray("rect")
                // Both rectangles are in the top viewport's CSS pixels. Check the actual integer
                // surface pixel used by PointInput.map after scaling the child button's centre.
                fun centre(axis: Int, surface: Int): Int {
                    val start = rect.getDouble(axis)
                    val end = rect.getDouble(axis + 2)
                    val extent = frame.getDouble(axis + 2)
                    check(extent.isFinite() && frame.getDouble(axis) >= 0 && start >= frame.getDouble(axis) &&
                        start < end && end <= extent)
                    val pixel = ((start + end) * 0.5 * surface * shot.scale / extent).roundToInt()
                    val hit = floor(pixel / shot.scale) * extent / surface
                    check(hit > start && hit < end)
                    return pixel
                }
                val point = ScreenPoint(centre(0, shot.viewWidth), centre(1, shot.viewHeight))
                check(shot.contains(point))
                val result = run(DriveStep.PointTap(shot.ref, point))
                if (admitPoint) {
                    check(result.outcome == StepOutcome.APPLIED && result.changed.content) {
                        "Part B Done 3–4: the admitted child point must apply and report its effect: $result"
                    }
                    awaitMap { map -> entries(map).any { it.optString("name") == "Frame point applied" } }
                } else {
                    check(result.outcome == StepOutcome.BLOCKED && result.code == "site_not_allowed") {
                        "The unlisted frame must refuse the point: $result"
                    }
                    check(entries(read()).none { it.optString("name") == "Frame point applied" })
                }
                return
            }
            if (secureFocus) {
                applied(DriveStep.Click(ref(mapped, "Focus field")))
                for (step in listOf(DriveStep.Key(DriveKey.ENTER), DriveStep.TypeFocused("Pune"))) {
                    val result = run(step)
                    check(result.outcome == StepOutcome.BLOCKED && result.code == "secure_field") {
                        "Part C Done 3: focused secret refusals must survive the child and runner: $result"
                    }
                }
                return
            }
            if (moves) {
                applied(DriveStep.Click(ref(mapped, "Count press")))
                check(armed.get() == 2) { "A page that moved after the preparation needs one second preparation: ${armed.get()}" }
                awaitMap { map -> entries(map).any { it.optString("name") == "Frame presses 1" } }
                return
            }
            if (publish) repeat(9) { read() }
            applied(DriveStep.Type(ref(mapped, "Frame city"), "Pune"))
            val afterType = read()
            if (publish) repeat(9) { read() }
            val result = applied(DriveStep.Click(ref(if (publish) mapped else afterType, "Apply frame form")))
            check(result.changed.content && !result.changed.url && !result.changed.title) {
                "Part C Done 5: child-only text must change the step's content receipt: $result"
            }
            awaitMap { map -> entries(map).any { it.optString("name") == "Frame form applied" } }
        } finally {
            instrumentation.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }

    /** Device-only HTTP server, bound to loopback, serving one inert synthetic fixture. */
    private class FixturePage(port: Int, html: String) : AutoCloseable {
        private val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        private val body = html.toByteArray(Charsets.UTF_8)
        val submissions = AtomicInteger()
        private val worker = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { client ->
                    runCatching {
                        client.soTimeout = 2_000
                        val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val request = input.readLine() ?: return@runCatching
                        var contentLength = 0
                        while (true) {
                            val line = input.readLine() ?: return@runCatching
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toInt()
                            }
                        }
                        val response = if (request.startsWith("POST /gated ")) {
                            check(contentLength in 1..1024)
                            val fields = CharArray(contentLength) { input.read().toChar() }.concatToString()
                            submissions.incrementAndGet()
                            check(fields == "city=Pune")
                            "<!doctype html><p>Gated child form applied</p>".toByteArray(Charsets.UTF_8)
                        } else body
                        client.getOutputStream().apply {
                            write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${response.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            write(response)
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

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.agent.AndroidDriveScheduler
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveLifecycle
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.ElementRef
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.GuardLease
import org.lemma.browser.agent.PageMapper
import org.lemma.browser.agent.PageRead
import org.lemma.browser.agent.PageScope
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.StepPermission
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.LemmaTokens
import org.lemma.browser.core.DriveRuntimeFixture
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.mozilla.geckoview.WebExtension
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * B45 · the workflow simulation. A fake Claude sits at the two boundaries the real Claude uses:
 * [SampleCompanion] at the `CompanionTransport` (Ask), and a scripted caller at `StepRunner` /
 * `GeckoDriveBrowser` (Let Claude drive). Every step drives the real UI and asserts what is on screen;
 * a failure names the step that failed.
 */
internal object B45WorkflowFixture {
    private const val ROOT = "http://127.0.0.1:8765"

    private fun <T> onUi(test: Instrumentation, run: () -> T): T = B34CompanionFixture.onUi(test, run)

    private fun await(test: Instrumentation, step: String, timeout: Long = 10_000, detail: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            if (runCatching { onUi(test, condition) }.getOrDefault(false)) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("B45 workflow step failed: $step ${runCatching { onUi(test, detail) }.getOrDefault("")}")
    }

    private fun status(activity: MainActivity) = activity.findViewById<TextView>(R.id.companion_status).text.toString()

    /** The v12 + menu: the window that carries its message, so a row is never confused with a panel chip. */
    private fun addMenu(activity: MainActivity): View? = WindowInspector.getGlobalWindowViews().firstOrNull {
        B34CompanionFixture.textPresent(it, activity.getString(R.string.b47d_add_message))
    }

    private fun menuRow(root: View, label: String): View? {
        if (root.isShown && root.isClickable && root.contentDescription == label) return root
        if (root is ViewGroup) for (index in 0 until root.childCount) menuRow(root.getChildAt(index), label)?.let { return it }
        return null
    }

    private fun addContext(activity: MainActivity, test: Instrumentation, kind: String) {
        await(test, "the Add context button") {
            B34CompanionFixture.described(activity.companion, "Add context")?.performClick() == true
        }
        await(test, "the + menu row '$kind'") {
            addMenu(activity)?.let { menuRow(it, kind) }?.performClick() == true
        }
    }

    /** The composer's context chips, by their TalkBack names ("Remove <what it holds>"). */
    private fun removeChips(view: View): List<String> {
        val found = mutableListOf<String>()
        fun walk(v: View) {
            val description = v.contentDescription?.toString()
            if (v.isShown && description != null && description.startsWith("Remove ")) found.add(description)
            if (v is ViewGroup) for (index in 0 until v.childCount) walk(v.getChildAt(index))
        }
        walk(view)
        return found
    }

    private fun touch(view: View, action: Int, x: Float, y: Float) = B34CompanionFixture.motion(view, action, x, y)

    // ---------------------------------------------------------------------------------------------------- Ask

    @JvmStatic
    fun ask(activity: MainActivity, test: Instrumentation) = B34CompanionFixture.withHttpsPage(activity, test) { _, address ->
        val fake = checkNotNull(activity.companionFixture)
        val preferences = BrowserChromePreferences(activity)
        val previousLook = onUi(test) { preferences.v12Look.also { preferences.v12Look = true } }
        val links = LinkedBlockingQueue<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW || intent.data?.host != "claude.ai") return null
                links.add(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_OK, null)
            }
        }
        test.addMonitor(monitor)
        try {
            // 1. Open Ask on the fixture page: the sheet shows its state and the composer.
            onUi(test) { activity.companion.open() }
            await(test, "Ask opens on the fixture page, not attached") {
                B34CompanionFixture.header(activity).contains("not attached") &&
                    activity.findViewById<View>(R.id.companion_compose).isShown && activity.findViewById<View>(R.id.companion_send).isShown
            }

            // 2. The typed question survives hiding the keyboard (the drawer never closes or loses the text).
            onUi(test) {
                val compose = activity.findViewById<EditText>(R.id.companion_compose)
                compose.requestFocus()
                compose.setText("Typed before the keyboard hides")
                activity.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(compose.windowToken, 0)
            }
            SystemClock.sleep(600)
            await(test, "the drawer and the typed question stay after the keyboard hides") {
                activity.findViewById<View>(R.id.companion_panel).isShown &&
                    activity.findViewById<EditText>(R.id.companion_compose).text.toString() == "Typed before the keyboard hides"
            }
            onUi(test) { activity.findViewById<EditText>(R.id.companion_compose).setText("") }

            // 3. Add context with nothing selected: the + menu leaves Selection out instead of offering a dead end
            //    (B47: "+ › Show Claude lists Selection only when there is a selection").
            await(test, "the Add context button") {
                B34CompanionFixture.described(activity.companion, "Add context")?.performClick() == true
            }
            await(test, "the + menu offers Whole page and leaves Selection out", detail = {
                "menu=${addMenu(activity) != null} Whole page=${addMenu(activity)?.let { menuRow(it, "Whole page") } != null} " +
                    "Selection=${addMenu(activity)?.let { menuRow(it, "Selection") } != null}"
            }) {
                val menu = addMenu(activity)
                menu != null && menuRow(menu, "Whole page") != null && menuRow(menu, "Selection") == null
            }

            // 4. Add context: Whole page becomes a chip with the page text, and removing it works.
            //    (B47: under v12 the chip names what it holds, "This page".)
            onUi(test) { check(checkNotNull(menuRow(checkNotNull(addMenu(activity)), "Whole page")).performClick()) }
            await(test, "the Whole page chip", detail = { "status='${status(activity)}'" }) {
                B34CompanionFixture.described(activity.companion, "Remove This page") != null
            }

            // 5. Add context: Part of page, picked on the page. (B47: the v12 + menu has no Area row; "Part of page"
            //    picks an element, and drawing over the page is "Draw on screen", step 6.)
            await(test, "the Add context button") {
                B34CompanionFixture.described(activity.companion, "Add context")?.performClick() == true
            }
            await(test, "the + menu offers Part of page and has no Area row", detail = {
                "menu=${addMenu(activity) != null} Part of page=${addMenu(activity)?.let { menuRow(it, "Part of page") } != null} " +
                    "Area=${addMenu(activity)?.let { menuRow(it, "Area") } != null}"
            }) {
                val menu = addMenu(activity)
                menu != null && menuRow(menu, "Part of page") != null && menuRow(menu, "Area") == null
            }
            val chipsBefore = onUi(test) { removeChips(activity.companion) }
            onUi(test) { check(checkNotNull(menuRow(checkNotNull(addMenu(activity)), "Part of page")).performClick()) }
            val picker = activity.getString(R.string.companion_pick_element)
            await(test, "the element picker over the page") {
                B34CompanionFixture.described(activity.companion, picker)?.width?.let { it > 0 } == true
            }
            onUi(test) {
                // The fixture's heading "Compare plans" spans 10-34 CSS px from the top of the page (body margin 10 px,
                // 20 px type); the picker takes the smallest element under the tap.
                val overlay = checkNotNull(B34CompanionFixture.described(activity.companion, picker))
                val y = 22f * activity.resources.displayMetrics.density
                touch(overlay, MotionEvent.ACTION_DOWN, overlay.width * .3f, y)
                touch(overlay, MotionEvent.ACTION_UP, overlay.width * .3f, y)
            }
            await(test, "the Part of page chip", detail = {
                "chips=${removeChips(activity.companion)} status='${status(activity)}'"
            }) { removeChips(activity.companion).size > chipsBefore.size }

            // 6. Draw to Ask: the Lemma toolbar is there, Ask enables once strokes exist, and the drawing becomes a chip.
            addContext(activity, test, "Draw on screen")
            await(test, "the Draw to Ask toolbar") { activity.findViewById<View>(R.id.b35_drawing_overlay)?.isShown == true }
            val ask = { activity.findViewById<Button>(R.id.b45_draw_ask) }
            check(onUi(test) { ask().text.toString() == "Ask" && activity.findViewById<View>(R.id.b45_draw_cancel).isShown })
            check(onUi(test) { !ask().isEnabled }) { "Ask must start disabled: nothing is drawn" }
            await(test, "the page can be drawn on", timeout = 30_000, detail = {
                "status='${activity.findViewById<TextView>(R.id.b45_draw_status)?.text}'"
            }) {
                val overlay = checkNotNull(activity.findViewById<ViewGroup>(R.id.b35_drawing_overlay))
                val pad = overlay.getChildAt(0)
                touch(pad, MotionEvent.ACTION_DOWN, pad.width * .2f, pad.height * .5f)
                touch(pad, MotionEvent.ACTION_MOVE, pad.width * .5f, pad.height * .55f)
                touch(pad, MotionEvent.ACTION_MOVE, pad.width * .8f, pad.height * .5f)
                touch(pad, MotionEvent.ACTION_UP, pad.width * .8f, pad.height * .5f)
                ask().isEnabled
            }
            onUi(test) { check(ask().performClick()) }
            await(test, "the Drawing chip after Ask", timeout = 30_000, detail = {
                "status='${activity.findViewById<TextView>(R.id.b45_draw_status)?.text}'"
            }) { activity.findViewById<View>(R.id.b35_drawing_chip)?.isShown == true }

            // 7. Send (hand-off), the fake Claude answers, and the answer is on screen.
            val question = "Which plan costs less?"
            onUi(test) {
                activity.findViewById<EditText>(R.id.companion_compose).setText(question)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test, "the question reaches the fake Claude through the transport", detail = {
                "requests=${fake.captureRequests.size} prompt=${fake.prompt} status='${status(activity)}'"
            }) { fake.prompt != null && fake.captureRequests.any { JSONObject(it).getString("kind") == "handoff_turn" } }
            onUi(test) {
                val turn = fake.captureRequests.map(::JSONObject).last { it.getString("kind") == "handoff_turn" }.getJSONObject("turn")
                check(turn.getString("question") == question)
                check(turn.getJSONArray("capture_ids").length() >= 3) { "Whole page, Part of page and Drawing must all travel" }
                fake.say("Annual plan costs less [1].", turnCode = SampleCompanion.HANDOFF)
            }
            await(test, "the answer is on screen") { B34CompanionFixture.textPresent(activity.companion, "Annual plan costs less [1].") }

            // 8. The hand-off fallback: the relay cannot sign (no Core identity), the question still reaches Claude.
            val before = onUi(test) { fake.prompts.size }
            val fallback = "Why does the annual plan cost less?"
            onUi(test) { fake.sendAuthorityFails = true }
            addContext(activity, test, "Whole page")
            await(test, "the Whole page chip for the fallback") { B34CompanionFixture.described(activity.companion, "Remove This page") != null }
            onUi(test) {
                activity.findViewById<EditText>(R.id.companion_compose).setText(fallback)
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            await(test, "the fallback opens Claude with the question", detail = {
                "prompts=${fake.prompts.size} status='${status(activity)}'"
            }) { fake.prompts.size > before }
            onUi(test) {
                val prompt = fake.prompts.last()
                check(prompt.startsWith(fallback)) { prompt }
                check("About this page:" in prompt && address in prompt) { prompt }
                check("Annual plan costs less" in prompt) { "The attachment text must travel: $prompt" }
                check(!status(activity).contains("Could not send your question.")) { status(activity) }
            }
            await(test, "the sheet says Claude was opened") { status(activity).contains("Opened Claude") }

            // 9. No Claude app: the same question goes through the claude.ai link.
            onUi(test) {
                fake.chatAvailable = false
                activity.findViewById<EditText>(R.id.companion_compose).setText("Link fallback question")
                check(activity.findViewById<View>(R.id.companion_send).performClick())
            }
            val link = links.poll(10, TimeUnit.SECONDS)
            check(link != null) { "B45 workflow step failed: the claude.ai link was not opened" }
            check(link.dataString.orEmpty().startsWith("https://claude.ai/new?q=Link%20fallback%20question")) { link.dataString.orEmpty() }
        } finally {
            test.removeMonitor(monitor)
            onUi(test) {
                fake.sendAuthorityFails = false
                fake.chatAvailable = true
                preferences.v12Look = previousLook
            }
        }
    }

    // ------------------------------------------------------------------------------------------ Let Claude drive

    @JvmStatic
    fun drive(activity: MainActivity, test: Instrumentation) {
        B47DrivePillFixture.run(activity, test)
        val page = URI("$ROOT/bf2-input.html")
        val installed = CompletableFuture<WebExtension>()
        val runtime = test.onUi { DriveRuntimeFixture.runtime(activity) }
        test.onUi {
            PageMapper.install(runtime).accept({ extension -> installed.complete(checkNotNull(extension)) },
                { error -> installed.completeExceptionally(checkNotNull(error)) })
        }
        val extension = installed.get(90, TimeUnit.SECONDS)
        lateinit var view: DriveGeckoView
        lateinit var browser: GeckoDriveBrowser
        lateinit var runner: StepRunner
        lateinit var lifecycle: DriveLifecycle
        lateinit var chrome: DriveChrome
        val scheduler = AndroidDriveScheduler()
        val audit = mutableListOf<DriveAuditEvent>()
        test.onUi {
            view = DriveGeckoView(activity)
            lifecycle = DriveLifecycle(activity, view) { runner.pause(it) }
            browser = GeckoDriveBrowser(view, runtime, extension, lifecycle::isAvailable,
                { uri -> uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 8765 }, { false })
            runner = StepRunner(browser, { context ->
                if (context.target?.name == "Complete fixture handoff") StepPermission.YourTurn("Complete the fixture", "The owner finishes this step.")
                else StepPermission.Allow
            }, { context ->
                check(context.page.host == "127.0.0.1")
                CompletableFuture.completedFuture(object : GuardLease {
                    override fun finish() = CompletableFuture.completedFuture(true)
                    override fun cancel() = Unit
                })
            }, { audit.add(it) }, scheduler, onState = {
                chrome.update(it, "Claude", "Catalogue fixture", SystemClock.elapsedRealtime() + 600_000)
            })
            chrome = DriveChrome(activity, LemmaTokens.warmPaper, scheduler, { runner.pause(org.lemma.browser.agent.PauseReason.TAKE_OVER) },
                { runner.giveBack() }, { runner.stop() }, { id, choice -> runner.decide(id, choice) },
                browser::crop, browser::locate, runner::pause, browser::locateForDisplay, { browser.refreshApproval(runner, it) })
            chrome.setBrowserView(view)
            chrome.setToolbar(Button(activity).apply { text = "Fixture toolbar" })
            activity.setContentView(chrome)
            browser.openOwnerPage(page)
        }
        var step = "start"
        fun at(name: String) { step = name }
        fun snapshot(): JSONObject {
            var map: JSONObject? = null
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (map == null && SystemClock.elapsedRealtime() < deadline) {
                map = runCatching { test.onUi { browser.read(PageRead(PageScope.PAGE)) }.get(4, TimeUnit.SECONDS).data }.getOrNull()
                if (map == null) SystemClock.sleep(100)
            }
            return checkNotNull(map) { "B45 workflow step failed: no page map at '$step'" }
        }
        fun ref(map: JSONObject, name: String): ElementRef {
            val elements = map.getJSONArray("elements")
            val found = (0 until elements.length()).map(elements::getJSONObject).first { it.optString("name") == name && it.optString("role") != "text" }
            return ElementRef(map.getString("id"), found.getString("ref"))
        }
        fun hasText(map: JSONObject, prefix: String): Boolean {
            val elements = map.getJSONArray("elements")
            return (0 until elements.length()).map(elements::getJSONObject).any { it.optString("role") == "text" && it.optString("name").startsWith(prefix) }
        }
        fun perform(vararg steps: DriveStep) = test.onUi { runner.run(steps.toList()) }.get(35, TimeUnit.SECONDS).map { it.outcome }
        fun applied(drive: DriveStep) = check(perform(drive).single() == StepOutcome.APPLIED) { "B45 workflow step failed: $step ($drive)" }
        try {
            at("the fixture page loads")
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (runCatching { test.onUi { browser.read() }.get(4, TimeUnit.SECONDS) }.getOrNull()?.data?.optString("title") != "Drive input fixture") {
                check(SystemClock.elapsedRealtime() < deadline) { "B45 workflow step failed: the fixture page did not load" }
                SystemClock.sleep(150)
            }
            at("Start: the owner hands the page to Claude")
            check(test.onUi(runner::giveBack))
            check(test.onUi { runner.state.mode } == DriveMode.DRIVING) { "Start must put the drive in DRIVING" }
            check(test.onUi { chrome.isShown })

            at("Claude clicks Activate result")
            applied(DriveStep.Click(ref(snapshot(), "Activate result")))
            check(hasText(snapshot(), "Observed 1/")) { "The click must reach the page" }

            at("Claude types into Shelf")
            applied(DriveStep.Type(ref(snapshot(), "Shelf"), "Science"))
            check(hasText(snapshot(), "Observed 1/1/0/0/0 · Science")) { "The typed text must reach the page" }

            at("Claude navigates to the next page and back")
            applied(DriveStep.Navigate(URI("$ROOT/book.html")))
            val nextTitle = snapshot().getString("title")
            check(nextTitle != "Drive input fixture")
            applied(DriveStep.Back)
            check(snapshot().getString("title") == "Drive input fixture")

            at("a step that needs the owner is Your turn")
            check(perform(DriveStep.Click(ref(snapshot(), "Complete fixture handoff"))) == listOf(StepOutcome.YOUR_TURN))
            check(test.onUi { runner.state.mode } == DriveMode.YOUR_TURN)
            check(test.onUi { runner.state.handOff?.target } != null) { "Your turn must name what the owner should do" }

            at("the owner gives the page back and Claude resumes")
            check(test.onUi(runner::giveBack))
            check(test.onUi { runner.state.mode } == DriveMode.DRIVING)
            applied(DriveStep.Scroll(org.lemma.browser.agent.ScrollDirection.DOWN))

            at("Stop ends the session")
            val stopTarget = test.onUi {
                val views = arrayListOf<View>()
                chrome.findViewsWithText(views, "Stop Claude's drive session", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                views.firstOrNull()
            }
            check(stopTarget != null) { "B45 workflow step failed: the band has no Stop control" }
            test.onUi { runner.stop() }
            check(test.onUi { runner.state.mode } == DriveMode.STOPPED)
            check(perform(DriveStep.Click(ref(snapshot(), "Activate result"))).single() != StepOutcome.APPLIED) { "A stopped drive must refuse steps" }
            check(audit.any { it.kind == StepKind.CLICK && it.outcome == StepOutcome.APPLIED })
        } finally {
            test.onUi {
                runner.stop()
                lifecycle.close()
                browser.close()
            }
        }
    }
}

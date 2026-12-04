// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.test.InstrumentationTestRunner
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.abs

/** One explicitly armed measurement in a private, instrumentation-owned Gecko session. */
internal class B3OwnerProbe private constructor(
    private val activity: Activity,
    private val instrumentation: Instrumentation,
    private val site: Site,
) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    private enum class Site(val url: String, vararg val hosts: String) {
        AMAZON("https://www.amazon.in/", "www.amazon.in"),
        FLIPKART("https://www.flipkart.com/", "www.flipkart.com"),
        YOUTUBE("https://www.youtube.com/", "www.youtube.com", "m.youtube.com"),
        GMAIL("https://mail.google.com/", "mail.google.com"),
        FIXTURE("http://127.0.0.1:8765/b3-input.html");

        fun includes(url: String): Boolean {
            if (this == FIXTURE) return url == this.url
            val uri = Uri.parse(url)
            return uri.scheme == "https" && uri.encodedAuthority in hosts
        }
    }

    private enum class Action { TAP, PHYSICAL, TYPE, SCROLL, DROPDOWN }

    private data class Command(val action: Action, val selector: String, val option: String? = null)

    companion object {
        private const val TAG = "LemmaB3"
        private const val NATIVE_APP = "lemma.b3_probe"
        private const val EXTENSION_ID = "b3-probe@lemma.invalid"
        private const val SAMPLE_TEXT = "sample green"
        private const val WAIT_MS = 15_000L
        private const val STARTUP_MS = 180_000L
        private const val OWNER_WAIT_MS = 300_000L

        @JvmStatic
        @Suppress("DEPRECATION")
        fun run(activity: Activity, instrumentation: Instrumentation) {
            val extras = (instrumentation as InstrumentationTestRunner).arguments
            val site = Site.entries.firstOrNull { it != Site.FIXTURE && it.name.equals(extras.getString("b3Site"), true) }
            requireNotNull(site) { "Set b3Site to amazon, flipkart, youtube or gmail" }
            val action = Action.entries.firstOrNull { it.name.equals(extras.getString("b3Action"), true) }
            requireNotNull(action) { "Set b3Action to tap, type, scroll, dropdown or physical" }
            val selector = extras.getString("b3Selector")
            require(!selector.isNullOrBlank() && selector.length <= 512) { "Supply a CSS selector in b3Selector" }
            val option = extras.getString("b3Option")
            require(action != Action.DROPDOWN || !option.isNullOrBlank()) { "Supply the visible option label in b3Option" }
            B3OwnerProbe(activity, instrumentation, site).useProbe {
                val command = Command(action, selector, option)
                awaitOwner(command)
                val observation = measure(command)
                showResult(observation)
            }
        }

        @JvmStatic
        fun verifyFixture(activity: Activity, instrumentation: Instrumentation) {
            B3OwnerProbe(activity, instrumentation, Site.FIXTURE).useProbe {
                val initialPort = await("loopback probe", STARTUP_MS) { port }
                observeFixtureReports()
                val typed = measure(Command(Action.TYPE, "#field"))
                check(typed.trusted > 0 && typed.untrusted == 0 && typed.effect) {
                    val field = instrumentation.onUi { fixtureReport?.optString("value") }
                    "Expected trusted owner typing, observed $typed with fixture value '$field'"
                }
                await("fixture independently reports the fixed text") {
                    Unit.takeIf { fixtureReport?.optString("value") == SAMPLE_TEXT }
                }
                // The owner runs each measurement against a fresh page. Reset the fixture after typing.
                instrumentation.onUi {
                    fixtureReport = null
                    session.reload()
                }
                await("fresh loopback probe after typing", STARTUP_MS) { port?.takeIf { it !== initialPort } }
                verifyLayoutRefusal()
                for (command in listOf(
                    Command(Action.TAP, "#target"),
                    Command(Action.PHYSICAL, "#window-control"),
                    Command(Action.SCROLL, "#scroll"),
                    Command(Action.DROPDOWN, "#dropdown", "Dropdown green"),
                )) {
                    val observed = measure(command)
                    check(observed.trusted > 0 && observed.untrusted == 0 && observed.effect) {
                        "Unexpected loopback probe result for ${command.action}: $observed"
                    }
                }
            }
        }
    }

    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var status: TextView
    private lateinit var button: Button
    private var port: WebExtension.Port? = null
    private var pageUrl: String? = null
    private var sequence = 0
    private var preparation: JSONObject? = null
    private var onValidation: ((JSONObject) -> Unit)? = null
    private var observation: Observation? = null
    private var pointerStarted = false
    private var fieldFocused = false
    private var awaitingOwner = false
    private var fixtureReport: JSONObject? = null

    private fun useProbe(exercise: B3OwnerProbe.() -> Unit) {
        val runtime = instrumentation.onUi { GeckoRuntime.getDefault(activity.applicationContext) }
        val controller = runtime.webExtensionController
        val extension = awaitExtension(STARTUP_MS) {
            controller.ensureBuiltIn("resource://android/assets/b3-probe/", EXTENSION_ID)
        }
        try {
            val enabled = awaitExtension { controller.setAllowedInPrivateBrowsing(extension, true) }
            await("owned sample view", STARTUP_MS) {
                findGeckoView(activity.window.decorView)?.takeIf { it.session != null && it.hasWindowFocus() }
            }
            instrumentation.onUi {
                attachToView()
                session.webExtensionController.setMessageDelegate(enabled, this, NATIVE_APP)
                session.loadUri(site.url)
            }
            exercise()
        } finally {
            try {
                instrumentation.onUi {
                    if (::session.isInitialized) {
                        closePort()
                        session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
                        activity.finish()
                    }
                }
            } finally {
                awaitExtension { controller.uninstall(extension) }
            }
        }
    }

    private fun attachToView() {
        view = checkNotNull(findGeckoView(activity.window.decorView))
        session = checkNotNull(view.session)
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                closePort()
                pageUrl = url
            }
        }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                pageUrl = url
            }
        }
        status = TextView(activity).apply {
            setLines(2)
            text = "B3 ${site.name} · Waiting for page"
        }
        button = Button(activity).apply { text = "Measure"; isEnabled = false }
        val content = activity.findViewById<FrameLayout>(android.R.id.content)
        val page = content.getChildAt(0)
        val chrome = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(status)
            addView(button)
        }
        chrome.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val pageLayout = page.layoutParams as FrameLayout.LayoutParams
            val height = bottom - top
            if (pageLayout.bottomMargin != height) {
                pageLayout.bottomMargin = height
                page.layoutParams = pageLayout
            }
        }
        content.addView(chrome, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (sender.session !== session || !sender.isTopLevel || !site.includes(sender.url)) {
            port.disconnect()
            return
        }
        closePort()
        this.port = port
        port.setDelegate(this)
        if (awaitingOwner) button.isEnabled = true
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (port === this.port) {
            this.port = null
            if (awaitingOwner) button.isEnabled = false
        }
    }

    private fun closePort() {
        port?.disconnect()
        port = null
        if (awaitingOwner) button.isEnabled = false
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val data = message as? JSONObject ?: return
        if (port !== this.port || data.optInt("request") != sequence) return
        when (data.optString("kind")) {
            "ready", "refused" -> preparation = data
            "validated", "invalidated" -> onValidation?.invoke(data)
            "observed" -> observation = Observation(data.getInt("trusted"), data.getInt("untrusted"), data.getBoolean("effect"))
            "pointer-started" -> pointerStarted = true
            "focus" -> fieldFocused = data.getBoolean("focused")
        }
    }

    private fun awaitOwner(command: Command) {
        val pressed = CompletableFuture<Unit>()
        instrumentation.onUi {
            val target = command.option?.let { "${command.selector} → $it" } ?: command.selector
            status.text = "B3 ${site.name} · ${command.action.name.lowercase()}\n$target"
            awaitingOwner = true
            button.isEnabled = port != null
            button.setOnClickListener {
                awaitingOwner = false
                button.isEnabled = false
                pressed.complete(Unit)
            }
        }
        pressed.get(OWNER_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private fun showResult(observed: Observation) {
        val done = CompletableFuture<Unit>()
        instrumentation.onUi {
            status.text = "Trusted: ${observed.trusted} · Untrusted: ${observed.untrusted} · Effect: ${observed.effect}"
            button.text = "Done"
            button.isEnabled = true
            button.setOnClickListener { done.complete(Unit) }
        }
        try {
            done.get(OWNER_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // The measurement is already recorded if the owner leaves the result on screen.
        }
    }

    private data class Observation(val trusted: Int, val untrusted: Int, val effect: Boolean)

    private data class Prepared(val port: WebExtension.Port, val local: RectF)

    private fun prepare(command: Command): Prepared {
        val active = instrumentation.onUi {
            observation = null
            preparation = null
            pointerStarted = false
            fieldFocused = false
            val active = checkNotNull(port) { "The measurement page is not open" }
            active.postMessage(JSONObject().put("request", ++sequence)
                .put("action", command.action.name.lowercase()).put("selector", command.selector))
            active
        }
        val prepared = await("geometry from the measurement page") { preparation }
        check(prepared.getString("kind") == "ready") { prepared.getString("reason") }
        return Prepared(active, await("current target in the owned view") { resolve(active, prepared) })
    }

    private fun measure(command: Command): Observation {
        val prepared = prepare(command)
        val active = prepared.port
        val touches = instrumentation.onUi { B3TouchFixture(view) }
        try {
            val gesture = checkNotNull(beginGesture(command, prepared, touches)) { "The target moved before input" }
            if (command.action == Action.PHYSICAL) {
                if (site == Site.FIXTURE) sendFixtureWindowTap(gesture.downTime, gesture.start)
                else instrumentation.onUi { status.text = "Touch the selected control now" }
            } else {
                finishGesture(command, prepared, touches, gesture)
            }
            val timeout = if (command.action == Action.PHYSICAL && site != Site.FIXTURE) OWNER_WAIT_MS else WAIT_MS
            try {
                await("${command.action.name.lowercase()} event", timeout) {
                    observation?.takeIf { command.action != Action.TYPE || it.effect }
                }
                // Let the remaining events from the same gesture reach the probe.
                SystemClock.sleep(400)
            } catch (_: TimeoutException) {
                // An action without a matching DOM event is an observation too.
            }
            return instrumentation.onUi {
                val deliveries = touches.since(0)
                val marked = command.action != Action.PHYSICAL
                val down = deliveries.firstOrNull { it.action == MotionEvent.ACTION_DOWN && it.marked == marked &&
                    it.touchscreen && prepared.local.contains(it.local.x, it.local.y) }
                check(down != null && deliveries.any { it.action == MotionEvent.ACTION_UP && it.marked == marked &&
                    it.touchscreen && it.downTime == down.downTime }) { "No matching native touch reached the owned view" }
                (observation ?: Observation(0, 0, false)).also {
                    Log.i(TAG, "site=${site.name} action=${command.action} trusted=${it.trusted} " +
                        "untrusted=${it.untrusted} effect=${it.effect} marked=$marked")
                }
            }
        } finally {
            instrumentation.onUi {
                session.promptDelegate = null
                touches.close()
                if (port === active) active.postMessage(JSONObject().put("action", "stop").put("request", ++sequence))
            }
        }
    }

    private fun verifyLayoutRefusal() {
        val disclosure = prepare(Command(Action.TAP, "#disclosure")).local
        val dropdown = Command(Action.TAP, "#dropdown")
        val saved = prepare(dropdown)
        val point = PointF(disclosure.centerX(), disclosure.centerY())
        sendFixtureWindowTap(SystemClock.uptimeMillis(), point)
        await("disclosure changed layout after the probe snapshot") { Unit.takeIf { fixtureReport?.optBoolean("menu") == true } }
        val touches = instrumentation.onUi { B3TouchFixture(view) }
        try {
            check(beginGesture(dropdown, saved, touches) == null) { "The probe accepted stale layout" }
            check(instrumentation.onUi { touches.count == 0 }) { "The stale probe rectangle received native input" }
            Log.i(TAG, "refused=stale-probe-layout native_deliveries=0")
        } finally {
            instrumentation.onUi { touches.close() }
        }
        SystemClock.sleep(300)
        sendFixtureWindowTap(SystemClock.uptimeMillis(), point)
        await("disclosure closed after layout regression") { Unit.takeIf { fixtureReport?.optBoolean("menu") == false } }
    }

    private fun observeFixtureReports() = instrumentation.onUi {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (title?.startsWith("B3:") == true) fixtureReport = JSONObject(title.removePrefix("B3:"))
            }
        }
    }

    private fun viewReady(active: WebExtension.Port): Boolean = port === active &&
        pageUrl?.let(site::includes) == true && view.session === session && view.isAttachedToWindow &&
        view.isShown && view.isEnabled && view.hasWindowFocus() && view.display?.displayId == Display.DEFAULT_DISPLAY

    private fun resolve(active: WebExtension.Port, measurement: JSONObject): RectF? {
        if (!viewReady(active)) return null
        val scroll = PointF(measurement.getDouble("pageLeft").toFloat(), measurement.getDouble("pageTop").toFloat())
        if (!session.matchesDocumentScroll(scroll)) return null
        val bounds = RectF()
        session.getClientBounds(bounds)
        if (abs(bounds.width() - measurement.getDouble("width")) > 1 ||
            abs(bounds.height() - measurement.getDouble("height")) > 1) return null
        val values = measurement.getJSONArray("rect")
        val rect = RectF(values.getDouble(0).toFloat(), values.getDouble(1).toFloat(),
            values.getDouble(2).toFloat(), values.getDouble(3).toFloat())
        if (rect.isEmpty || rect.left < -1 || rect.top < -1 ||
            rect.right > bounds.right + 1 || rect.bottom > bounds.bottom + 1 || !rect.intersect(bounds)) return null
        val transform = Matrix()
        session.getClientToSurfaceMatrix(transform)
        transform.mapRect(rect)
        val visible = Rect()
        return rect.takeIf { view.getLocalVisibleRect(visible) && RectF(visible).contains(it) }
    }

    private data class Gesture(val downTime: Long, val start: PointF, val measurement: JSONObject)

    private fun beginGesture(command: Command, prepared: Prepared, touches: B3TouchFixture): Gesture? {
        val active = prepared.port
        val reply = CompletableFuture<Gesture?>()
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        instrumentation.onUi {
            check(viewReady(active)) { "The measurement page changed before input" }
            view.requestFocus()
            onValidation = validate@{ measurement ->
                onValidation = null
                if (reply.isDone || SystemClock.elapsedRealtime() >= deadline) return@validate
                try {
                    val local = if (measurement.getString("kind") == "validated") resolve(active, measurement) else null
                    val gesture = if (local == null || local != prepared.local) null else {
                        fieldFocused = measurement.getBoolean("focused")
                        val y = if (command.action == Action.SCROLL) local.top + local.height() * 0.8f else local.centerY()
                        val down = Gesture(SystemClock.uptimeMillis(), PointF(local.centerX(), y), measurement)
                        if (command.action == Action.DROPDOWN) installChoiceDelegate(command, active)
                        if (command.action != Action.PHYSICAL) touches.dispatch(down.downTime, MotionEvent.ACTION_DOWN, down.start)
                        down
                    }
                    reply.complete(gesture)
                } catch (failure: Exception) {
                    reply.completeExceptionally(failure)
                }
            }
            active.postMessage(JSONObject().put("request", sequence).put("action", "validate"))
        }
        return try {
            reply.get(WAIT_MS, TimeUnit.MILLISECONDS)
        } finally {
            reply.cancel(false)
            instrumentation.onUi { onValidation = null }
        }
    }

    private fun finishGesture(
        command: Command,
        prepared: Prepared,
        touches: B3TouchFixture,
        gesture: Gesture,
    ) {
        val active = prepared.port
        val scrolling = command.action == Action.SCROLL
        val (downTime, down, measurement) = gesture
        val endY = prepared.local.top + prepared.local.height() * 0.2f
        var last = down
        try {
            if (scrolling) {
                for (step in 1..6) {
                    SystemClock.sleep(16)
                    last = PointF(down.x, down.y + (endY - down.y) * step / 6f)
                    instrumentation.onUi {
                        check(viewReady(active)) { "The measurement page changed during the swipe" }
                        touches.dispatch(downTime, MotionEvent.ACTION_MOVE, last)
                    }
                }
            }
            SystemClock.sleep(20)
            instrumentation.onUi {
                check(viewReady(active) && (scrolling || resolve(active, measurement) == prepared.local))
                touches.dispatch(downTime, MotionEvent.ACTION_UP, last)
            }
        } catch (failure: Exception) {
            runCatching { instrumentation.onUi { touches.dispatch(downTime, MotionEvent.ACTION_CANCEL, last) } }
                .onFailure(failure::addSuppressed)
            throw failure
        }
        if (command.action == Action.TYPE) {
            val keyboard = checkNotNull(activity.getSystemService(InputMethodManager::class.java))
            val commit = await("selected editor focus") {
                view.queueText(instrumentation, SAMPLE_TEXT) {
                    pointerStarted && fieldFocused && viewReady(active) && view.isFocused &&
                        keyboard.isActive(view) && keyboard.isAcceptingText
                }
            }
            try {
                check(commit.get(5, TimeUnit.SECONDS)) { "Gecko did not accept the fixed text" }
            } finally {
                commit.cancel(false)
            }
        }
    }

    private fun sendFixtureWindowTap(downTime: Long, point: PointF) {
        val screen = instrumentation.onUi {
            val offset = IntArray(2)
            view.getLocationOnScreen(offset)
            PointF(point.x + offset[0], point.y + offset[1])
        }
        B3TouchFixture.sendPlatformPointer(instrumentation, downTime, MotionEvent.ACTION_DOWN, screen)
        SystemClock.sleep(20)
        B3TouchFixture.sendPlatformPointer(instrumentation, downTime, MotionEvent.ACTION_UP, screen)
    }

    private fun installChoiceDelegate(command: Command, active: WebExtension.Port) {
        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<PromptResponse> {
                this@B3OwnerProbe.session.promptDelegate = null
                val choice = if (session === this@B3OwnerProbe.session && viewReady(active) &&
                    (prompt.type == ChoicePrompt.Type.SINGLE || prompt.type == ChoicePrompt.Type.MENU)
                ) findChoices(prompt.choices, checkNotNull(command.option)).singleOrNull() else null
                return GeckoResult.fromValue(if (choice == null) prompt.dismiss() else prompt.confirm(choice))
            }
        }
    }

    private fun findChoices(choices: Array<ChoicePrompt.Choice>, label: String): List<ChoicePrompt.Choice> =
        choices.filter { !it.disabled && !it.separator }.flatMap { choice ->
            choice.items?.let { findChoices(it, label) } ?: listOf(choice).filter { it.label == label && !it.selected }
        }

    private fun <T : Any> await(description: String, timeout: Long = WAIT_MS, read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            instrumentation.onUi(read)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw TimeoutException("Timed out waiting for $description")
    }

    private fun <T> awaitExtension(timeout: Long = WAIT_MS, begin: () -> GeckoResult<T>): T {
        val future = CompletableFuture<T>()
        instrumentation.onUi {
            // Results use the looper where they were created. Keep that looper free to deliver callbacks.
            begin().accept({ value -> future.complete(value) }, { failure -> future.completeExceptionally(failure) })
        }
        return future.get(timeout, TimeUnit.MILLISECONDS)
    }
}

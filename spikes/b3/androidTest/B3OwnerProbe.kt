// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.test.InstrumentationTestRunner
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.lemma.browser.core.PersonalRuntimeFixture
import org.lemma.browser.shell.B3ProbePortDrain
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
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
            if (this == FIXTURE) return url == this.url || url == REGRESSION_FIXTURE_URL
            val uri = Uri.parse(url)
            return uri.scheme == "https" && uri.encodedAuthority in hosts
        }
    }

    private enum class Action { TAP, PHYSICAL, TYPE, SCROLL, DROPDOWN }

    private data class Command(val action: Action, val selector: String, val option: String? = null)

    private class MeasurementRefused(message: String) : IllegalStateException(message)

    companion object {
        private const val TAG = "LemmaB3"
        private const val NATIVE_APP = "lemma.b3_probe"
        private const val EXTENSION_ID = "b3-probe@lemma.invalid"
        private const val SAMPLE_TEXT = "sample green"
        private const val REGRESSION_FIXTURE_URL = "http://127.0.0.1:8765/b3-probe-regressions.html"
        private const val EDITOR_CHANGED = "The selected editor is no longer eligible for typing"
        private const val SINGLE_GESTURE_REQUIRED = "Measurement requires exactly one matching native touch gesture"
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
                await("rendered loopback fixture") {
                    loopbackFixtureState()?.takeIf { it.rendered }
                }
                restoreFixtureViewport(0)
                val initialViewHeight = instrumentation.onUi { view.height }
                val typed = measure(Command(Action.TYPE, "#field"))
                check(typed.trusted > 0 && typed.untrusted == 0 && typed.effect) {
                    val field = instrumentation.onUi { fixtureReport?.optString("value") }
                    "Expected trusted owner typing, observed $typed with fixture value '$field'"
                }
                await("fixture independently reports the fixed text") {
                    Unit.takeIf { fixtureReport?.optString("value") == SAMPLE_TEXT }
                }
                restoreFixtureViewport(initialViewHeight)
                // Alternate documents after typing. Reloading can restore the focused editor's viewport.
                verifyTruncatedInput(initialViewHeight)
                instrumentation.onUi {
                    fixtureReport = null
                    session.loadUri(site.url)
                }
                val freshPort = await("fresh loopback probe after typing", STARTUP_MS) {
                    port?.takeIf { it !== initialPort && it.sender.url == site.url }
                }
                await("fresh fixture with visible disclosure and dropdown, blue selected first") {
                    loopbackFixtureState()?.takeIf {
                        viewReady(freshPort) && fixtureViewportReady(initialViewHeight) && it.readyForDisclosure()
                    }
                }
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
                await("fixture reports green moved to the original index") {
                    fixtureReport?.takeIf { it.optString("dropdown") == "green" && it.optInt("dropdownIndex") == 0 }
                }
                verifyRegressions(initialViewHeight)
            }
        }
    }

    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private lateinit var status: TextView
    private lateinit var button: Button
    private val drain = B3ProbePortDrain()
    private var closing = false
    private var port: WebExtension.Port? = null
    private var pageUrl: String? = null
    private var pageLoaded = false
    private var sequence = 0
    private val preparation = B3ProbePreparation<JSONObject>()
    private var onProbeReply: ((JSONObject) -> Unit)? = null
    private var eventSeen = false
    private var editorAuthorized = false
    private var nativeEditorFocused = false
    private var nativeEditorEpoch = 0L
    private val textCommits = AtomicInteger()
    private var awaitingOwner = false
    private var fixtureReport: JSONObject? = null

    private fun useProbe(exercise: B3OwnerProbe.() -> Unit) {
        val controller = instrumentation.onUi { PersonalRuntimeFixture.webExtensionController(activity) }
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
                if (site == Site.FIXTURE) observeFixtureReports()
                session.webExtensionController.setMessageDelegate(enabled, this, NATIVE_APP)
                session.loadUri(site.url)
            }
            exercise()
        } finally {
            // Keep the original wait budget for the entire teardown. Uninstalling the extension
            // while the session is draining can destroy the peer before it can acknowledge.
            awaitExtension {
                closeProbe(extension).then(
                    { controller.uninstall(extension) },
                    { failure -> controller.uninstall(extension).then { GeckoResult.fromException<Void>(failure) } },
                )
            }
        }
    }

    private fun closeProbe(extension: WebExtension): GeckoResult<Void> {
        if (!::session.isInitialized) return GeckoResult.fromValue(null)
        closing = true
        val done = GeckoResult<Void>()
        val retired = runCatching {
            closePort()
            session.webExtensionController.setMessageDelegate(extension, null, NATIVE_APP)
        }
        drain.closeThen {
            try {
                try {
                    if (view.session === session) view.releaseSession()
                } finally {
                    try {
                        session.close()
                    } finally {
                        activity.finish()
                    }
                }
                retired.getOrThrow()
                done.complete(null)
            } catch (failure: Throwable) {
                done.completeExceptionally(failure)
            }
        }
        return done
    }

    private fun attachToView() {
        val catalogueView = checkNotNull(findGeckoView(activity.window.decorView))
        val parent = catalogueView.parent as ViewGroup
        val index = parent.indexOfChild(catalogueView)
        val layout = catalogueView.layoutParams
        view = GeckoView(activity)
        session = PersonalRuntimeFixture.openPrivateProbeSession(activity)
        // Give the probe its own input target. The catalogue's view and session still belong to MainActivity.
        view.setSession(session)
        parent.removeViewAt(index)
        parent.addView(view, index, layout)
        check(view.session === session && session.settings.usePrivateMode) {
            "B3 must measure an attached private session"
        }
        check(view.requestFocus()) { "Could not focus the owned probe view" }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                closePort()
                pageUrl = url
                pageLoaded = false
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                pageLoaded = success && pageUrl?.let(site::includes) == true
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
            isFocusableInTouchMode = site == Site.FIXTURE
            text = "B3 ${site.name} · Waiting for page"
        }
        button = Button(activity).apply { text = "Measure"; isEnabled = false }
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val shell = content.getChildAt(0) as LinearLayout
        val chrome = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(button)
        }
        // The shell already applies keyboard insets. Measure the probe controls inside that layout.
        shell.addView(chrome, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closing || sender.session !== session || !sender.isTopLevel || !site.includes(sender.url)) {
            port.disconnect()
            return
        }
        closePort()
        this.port = port
        drain.track(port)
        port.setDelegate(this)
        if (awaitingOwner) button.isEnabled = true
    }

    override fun onDisconnect(port: WebExtension.Port) {
        drain.disconnecting(port)
        if (port === this.port) {
            this.port = null
            if (awaitingOwner) button.isEnabled = false
        }
    }

    private fun closePort() {
        val previous = port
        port = null
        if (awaitingOwner) button.isEnabled = false
        previous?.let(drain::retire)
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        val data = message as? JSONObject ?: return
        if (port !== this.port || data.optInt("request") != sequence) return
        when (data.optString("kind")) {
            "ready", "refused" -> preparation.reply = data
            "validated", "invalidated", "editor-checked", "result" -> onProbeReply?.invoke(data)
            "observed" -> eventSeen = true
            "editor-invalidated" -> editorAuthorized = false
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
            eventSeen = false
            preparation.reply = null
            editorAuthorized = false
            checkNotNull(port) { "The measurement page is not open" }
        }
        if (site == Site.FIXTURE) awaitFixtureInputReady(active, command.selector)
        instrumentation.onUi { requestGeometry(active, command) }
        await("geometry from the measurement page") { preparation.reply }
        var lastSnapshot: JSONObject? = null
        val local = try {
            await("current target in the owned view") {
                // The loopback viewport can change after the first reply while Gecko processes an IME resize.
                val requestFresh = if (site == Site.FIXTURE && viewReady(active)) {
                    { requestGeometry(active, command) }
                } else null
                preparation.poll(requestFresh) { snapshot ->
                    if (snapshot.getString("kind") != "ready") {
                        val reason = snapshot.getString("reason")
                        val fixture = if (site == Site.FIXTURE && reason == "the selected control is outside the viewport or covered") {
                            " (${command.action} ${command.selector}, viewport=${fixtureReport?.fixtureViewport()}, " +
                                "rects=${fixtureReport?.optJSONObject("rects")}, view=${view.width}x${view.height})"
                        } else ""
                        throw MeasurementRefused(reason + fixture)
                    }
                    lastSnapshot = snapshot
                    resolve(active, snapshot)
                }
            }
        } catch (failure: ExecutionException) {
            // onUi runs the poll in a FutureTask. Preserve the refusal expected by verifyRefused.
            throw (failure.cause as? MeasurementRefused ?: failure)
        } catch (timeout: TimeoutException) {
            if (site != Site.FIXTURE) throw timeout
            val diagnostic = instrumentation.onUi {
                val bounds = RectF().also(session::getClientBounds)
                val originMatches = lastSnapshot?.let {
                    session.matchesDocumentScroll(PointF(it.getDouble("pageLeft").toFloat(), it.getDouble("pageTop").toFloat()))
                }
                "reply=$lastSnapshot, client=$bounds, originMatches=$originMatches, " +
                    "viewReady=${viewReady(active)}, view=${view.width}x${view.height}"
            }
            throw TimeoutException("${timeout.message} for ${command.selector} ($diagnostic)").apply { initCause(timeout) }
        }
        return Prepared(active, local)
    }

    private fun requestGeometry(active: WebExtension.Port, command: Command) {
        active.postMessage(JSONObject().put("request", ++sequence)
            .put("action", command.action.name.lowercase()).put("selector", command.selector).put("option", command.option))
    }

    private fun measure(command: Command, afterGesture: ((Gesture) -> Unit)? = null): Observation {
        val prepared = prepare(command)
        val active = prepared.port
        val touches = instrumentation.onUi { B3TouchFixture(view) }
        val picker = if (site == Site.FIXTURE && command.action == Action.DROPDOWN) {
            check(command.option == "Dropdown green")
            B3ChoiceFixture(activity, session) {
                // The native picker owns window focus while it is open. Keep the page/session binding.
                port === active && pageUrl == active.sender.url && pageLoaded &&
                    view.session === session && view.isAttachedToWindow && view.isShown
            }
        } else null
        try {
            val gesture = checkNotNull(beginGesture(command, prepared, touches, picker)) { "The target moved before input" }
            if (command.action == Action.PHYSICAL) {
                if (site == Site.FIXTURE) sendFixtureWindowTap(gesture.downTime, gesture.start)
                else instrumentation.onUi { status.text = "Touch the selected control now" }
            } else {
                finishGesture(command, prepared, touches, gesture)
            }
            if (picker != null) {
                await("focused native picker for ${command.selector}") { Unit.takeIf { picker.hasFocusedDialog() } }
                instrumentation.onUi { picker.chooseGreen() }
                await("browser focus after choosing ${command.selector}") { Unit.takeIf { viewReady(active) } }
            }
            afterGesture?.invoke(gesture)
            val timeout = if (command.action == Action.PHYSICAL && site != Site.FIXTURE) OWNER_WAIT_MS else WAIT_MS
            try {
                await("${command.action.name.lowercase()} event", timeout) { Unit.takeIf { eventSeen } }
                // Let the page finish processing input before requesting its final state.
                SystemClock.sleep(400)
            } catch (_: TimeoutException) {
                // An action without a matching DOM event is an observation too.
            }
            return requestProbe(active, "finalize") { result ->
                check(result.getString("kind") == "result")
                val marked = command.action != Action.PHYSICAL
                val expectedDownTime = gesture.downTime.takeIf { marked }
                if (!touches.observedSingleGesture(marked, prepared.local, expectedDownTime)) {
                    throw MeasurementRefused(SINGLE_GESTURE_REQUIRED)
                }
                Observation(result.getInt("trusted"), result.getInt("untrusted"), result.getBoolean("effect")).also {
                    Log.i(TAG, "site=${site.name} action=${command.action} trusted=${it.trusted} " +
                        "untrusted=${it.untrusted} effect=${it.effect} marked=$marked")
                }
            }
        } finally {
            instrumentation.onUi {
                try {
                    picker?.close()
                } finally {
                    session.promptDelegate = null
                    touches.close()
                    editorAuthorized = false
                    if (port === active) active.postMessage(JSONObject().put("action", "stop").put("request", sequence))
                    sequence++
                }
            }
        }
    }

    private fun verifyTruncatedInput(initialViewHeight: Int) {
        loadRegressionFixture(initialViewHeight)
        val commitsBefore = textCommits.get()
        val truncated = measure(Command(Action.TYPE, "#truncated-text"))
        check(truncated.trusted == 1 && truncated.untrusted == 0 && !truncated.effect) {
            val diagnostic = instrumentation.onUi {
                "commits=${textCommits.get() - commitsBefore}, nativeEditorEpoch=$nativeEditorEpoch, " +
                    "nativeEditorFocused=$nativeEditorFocused, fixtureInputs=${fixtureReport?.optInt("truncatedInputEvents")}"
            }
            "Truncated input result: $truncated ($diagnostic)"
        }
        val truncatedReport = await("fixture reports its input handler ran") {
            fixtureReport?.takeIf { it.getInt("truncatedInputEvents") > 0 }
        }
        check(textCommits.get() == commitsBefore + 1 && truncatedReport.getString("truncatedValue") == "sample" &&
            truncatedReport.getInt("truncatedInputEvents") == 1 && truncatedReport.getInt("truncatedTrusted") == 1 &&
            truncatedReport.getBoolean("truncatedFocused") && truncatedReport.getInt("truncatedClicks") == 0
        ) {
            "Expected one Android text commit and one trusted input in the focused editor"
        }
        restoreFixtureViewport(initialViewHeight)
    }

    private fun verifyRegressions(initialViewHeight: Int) {
        loadRegressionFixture(initialViewHeight)

        val reverted = measure(Command(Action.DROPDOWN, "#reverted-dropdown", "Dropdown green"))
        check(reverted.trusted == 1 && reverted.untrusted == 0 && !reverted.effect) {
            "Reverted choice result: $reverted; ${instrumentation.onUi { fixtureDiagnostic() }}"
        }
        val dropdownReport = await("fixture reports its choice handler ran") {
            fixtureReport?.takeIf { it.getInt("dropdownChanges") > 0 }
        }
        check(dropdownReport.getString("dropdown") == "blue" && dropdownReport.getInt("dropdownTrusted") == 1)

        verifyRefused(SINGLE_GESTURE_REQUIRED) {
            measure(Command(Action.TAP, "#mixed-target")) { gesture ->
                await("first fixture click") { Unit.takeIf { fixtureReport?.optInt("mixedTrusted") == 1 } }
                SystemClock.sleep(ViewConfiguration.getDoubleTapTimeout().toLong())
                sendFixtureWindowTap(SystemClock.uptimeMillis(), gesture.start)
                await("both fixture clicks") { Unit.takeIf { fixtureReport?.optInt("mixedTrusted") == 2 } }
            }
        }

        val before = textCommits.get()
        verifyRefused("the selector did not match a supported control") { measure(Command(Action.TYPE, "#revealed-editor")) }
        verifyRefused("the selector did not match a supported control") { measure(Command(Action.TYPE, "#account-entry")) }
        verifyRefused(EDITOR_CHANGED) { measure(Command(Action.TYPE, "#changing-editor")) }
        val editorReport = await("fixture reports the focused field changed to URL") {
            fixtureReport?.takeIf { it.getBoolean("editorFocused") && it.getString("editorType") == "url" }
        }
        check(textCommits.get() == before && editorReport.getInt("editorInputEvents") == 0 &&
            editorReport.getInt("shownPasswordInputEvents") == 0 && editorReport.getInt("usernameInputEvents") == 0) {
            "A refused editor received a text commit"
        }
    }

    private fun loadRegressionFixture(initialViewHeight: Int) {
        val previous = instrumentation.onUi {
            val active = checkNotNull(port)
            fixtureReport = null
            session.loadUri(REGRESSION_FIXTURE_URL)
            active
        }
        val active = await("fresh regression probe", STARTUP_MS) {
            port?.takeIf { it !== previous && it.sender.url == REGRESSION_FIXTURE_URL }
        }
        restoreFixtureViewport(initialViewHeight)
        var consecutiveReady = 0
        await("rendered regression controls in view") {
            val report = fixtureReport?.takeIf {
                it.optBoolean("rendered") && it.optInt("truncatedInputEvents", -1) == 0
            } ?: return@await null
            val bounds = report.getJSONArray("gestureBounds")
            val controls = B3FixtureBounds(bounds.getDouble(0), bounds.getDouble(1), bounds.getDouble(2), bounds.getDouble(3))
            val ready = viewReady(active) && fixtureViewportReady(initialViewHeight) && report.fixtureViewport().contains(controls)
            consecutiveReady = if (ready) consecutiveReady + 1 else 0
            Unit.takeIf { consecutiveReady >= 2 }
        }
    }

    private fun verifyRefused(reason: String, measure: () -> Observation) {
        try {
            error("Expected a refused measurement, observed ${measure()}")
        } catch (refused: MeasurementRefused) {
            check(refused.message == reason) { "Expected '$reason', observed '${refused.message}'" }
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

    private fun observeFixtureReports() {
        val keyboard = session.textInput.delegate
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate by keyboard {
            override fun restartInput(session: GeckoSession, reason: Int) {
                if (session === this@B3OwnerProbe.session) {
                    when (reason) {
                        GeckoSession.TextInputDelegate.RESTART_REASON_FOCUS -> {
                            nativeEditorEpoch++
                            nativeEditorFocused = true
                        }
                        GeckoSession.TextInputDelegate.RESTART_REASON_BLUR -> {
                            nativeEditorFocused = false
                            editorAuthorized = false
                        }
                    }
                }
                keyboard.restartInput(session, reason)
            }
        })
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (title?.startsWith("B3:") == true) fixtureReport = JSONObject(title.removePrefix("B3:"))
            }
        }
    }

    private fun loopbackFixtureState(): B3FixtureState? {
        val report = fixtureReport?.takeIf { it.optString("page") == "b3-input" } ?: return null
        val rects = report.getJSONObject("rects")
        val disclosure = rects.getJSONArray("disclosure")
        val dropdown = rects.getJSONArray("dropdown")
        val documentX = report.getDouble("documentX")
        val documentY = report.getDouble("documentY")
        // Fixture rectangles are in layout coordinates. Add document scroll to compare with the visual viewport.
        val disclosureControls = B3FixtureBounds(
            left = documentX + minOf(disclosure.getDouble(0), dropdown.getDouble(0)),
            top = documentY + minOf(disclosure.getDouble(1), dropdown.getDouble(1)),
            right = documentX + maxOf(disclosure.getDouble(2), dropdown.getDouble(2)),
            bottom = documentY + maxOf(disclosure.getDouble(3), dropdown.getDouble(3)),
        )
        return B3FixtureState(
            report.getBoolean("rendered"), report.getString("value"),
            report.getString("dropdown"), report.getInt("dropdownIndex"),
            report.fixtureViewport(), disclosureControls,
        )
    }

    private fun JSONObject.fixtureViewport() = B3FixtureViewport(
        getDouble("width"), getDouble("height"),
        getDouble("documentX") + getDouble("offsetX"), getDouble("documentY") + getDouble("offsetY"),
    )

    private fun restoreFixtureViewport(height: Int) {
        instrumentation.onUi {
            // A hidden IME can restart while Gecko still owns the old editor. Keep native
            // focus on non-editing chrome through preparation of the next gesture.
            check(status.requestFocus()) { "Could not release the previous fixture editor" }
            val keyboard = checkNotNull(activity.getSystemService(InputMethodManager::class.java))
            keyboard.hideSoftInputFromWindow(view.windowToken, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.window.insetsController?.hide(WindowInsets.Type.ime())
        }
        // A reload can connect the new document before the keyboard animation restores the viewport.
        var lastHeight = -1
        var stableSince = 0L
        await("loopback viewport restored to $height px after Gecko releases the editor") {
            if (nativeEditorFocused || !fixtureViewportReady(height) || view.height != lastHeight) {
                lastHeight = view.height
                stableSince = SystemClock.elapsedRealtime()
                null
            } else Unit.takeIf { SystemClock.elapsedRealtime() - stableSince >= 400 }
        }
    }

    private fun fixtureViewportReady(height: Int, viewport: B3FixtureViewport? = fixtureReport?.fixtureViewport()): Boolean {
        if (viewport == null) return false
        val keyboardHidden = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            view.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false
        val client = RectF().also(session::getClientBounds)
        return keyboardHidden && view.height >= height &&
            abs(client.width() - viewport.width) <= 1 && abs(client.height() - viewport.height) <= 1
    }

    private fun awaitFixtureInputReady(active: WebExtension.Port, selector: String) {
        await("loaded fixture with settled viewport before $selector") {
            val viewport = fixtureReport?.takeIf { it.optBoolean("rendered") }?.fixtureViewport() ?: return@await null
            val scroll = PointF(viewport.pageX.toFloat(), viewport.pageY.toFloat())
            Unit.takeIf {
                pageLoaded && pageUrl == active.sender.url && viewReady(active) &&
                    fixtureViewportReady(0, viewport) && session.matchesDocumentScroll(scroll)
            }
        }
    }

    private fun fixtureDiagnostic(): String {
        val report = fixtureReport
        val imeVisible = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.rootWindowInsets?.isVisible(WindowInsets.Type.ime())
        } else null
        return "page=$pageUrl, port=${port?.sender?.url}, loaded=$pageLoaded, " +
            "windowFocus=${view.hasWindowFocus()}, viewFocus=${view.isFocused}, imeVisible=$imeVisible, " +
            "view=${view.width}x${view.height}, client=${RectF().also(session::getClientBounds)}, " +
            "viewport=${report?.fixtureViewport()}, gestureBounds=${report?.optJSONArray("gestureBounds")}, " +
            "dropdown=${report?.optString("dropdown")}, dropdownChanges=${report?.optInt("dropdownChanges")}, " +
            "dropdownTrusted=${report?.optInt("dropdownTrusted")}"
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

    private data class Gesture(
        val downTime: Long, val start: PointF, val measurement: JSONObject, val previousEditorEpoch: Long,
    )

    private fun beginGesture(
        command: Command,
        prepared: Prepared,
        touches: B3TouchFixture,
        picker: B3ChoiceFixture? = null,
    ): Gesture? {
        val active = prepared.port
        instrumentation.onUi {
            check(viewReady(active)) { "The measurement page changed before input" }
            check(view.requestFocus()) { "Could not focus the measurement view before input" }
        }
        return requestProbe(active, "validate") { measurement ->
            if (!view.isFocused || measurement.getString("kind") != "validated") return@requestProbe null
            val local = resolve(active, measurement)
            if (local == null || local != prepared.local) return@requestProbe null
            val y = if (command.action == Action.SCROLL) local.top + local.height() * 0.8f else local.centerY()
            val down = Gesture(SystemClock.uptimeMillis(), PointF(local.centerX(), y), measurement, nativeEditorEpoch)
            if (command.action == Action.DROPDOWN) {
                if (picker != null) session.promptDelegate = picker else installChoiceDelegate(command, active)
            }
            if (command.action != Action.PHYSICAL) touches.dispatch(down.downTime, MotionEvent.ACTION_DOWN, down.start)
            down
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
            commitEditor(prepared, touches, gesture)
        }
    }

    private fun commitEditor(prepared: Prepared, touches: B3TouchFixture, gesture: Gesture) {
        val active = prepared.port
        val keyboard = checkNotNull(activity.getSystemService(InputMethodManager::class.java))
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        var lastState = "no editor response"
        while (SystemClock.elapsedRealtime() < deadline) {
            val commit = requestProbe(active, "authorize-editor", maxOf(1L, deadline - SystemClock.elapsedRealtime())) { answer ->
                if (!touches.observedSingleGesture(true, prepared.local, gesture.downTime)) {
                    throw MeasurementRefused(SINGLE_GESTURE_REQUIRED)
                }
                check(answer.getString("kind") == "editor-checked")
                val state = answer.getString("state")
                lastState = state
                editorAuthorized = state == "allowed"
                if (state == "pending") return@requestProbe null
                if (!editorAuthorized) throw MeasurementRefused(EDITOR_CHANGED)
                val editorEpoch = nativeEditorEpoch
                fun nativeEditorReady() = site != Site.FIXTURE ||
                    nativeEditorFocused && editorEpoch > gesture.previousEditorEpoch && nativeEditorEpoch == editorEpoch
                // A focused DOM element and a Java InputConnection can precede
                // Gecko's editable dispatcher's focus acknowledgment.
                if (!nativeEditorReady()) return@requestProbe null
                view.queueText(instrumentation, SAMPLE_TEXT, editorFocused = {
                    editorAuthorized && nativeEditorReady() && viewReady(active) && view.isFocused && keyboard.isActive(view) &&
                        keyboard.isAcceptingText && touches.observedSingleGesture(true, prepared.local, gesture.downTime)
                }, beforeCommit = { textCommits.incrementAndGet() })
            }
            if (commit != null) {
                try {
                    if (!commit.get(5, TimeUnit.SECONDS)) throw MeasurementRefused(EDITOR_CHANGED)
                    return
                } finally {
                    commit.cancel(false)
                }
            }
            SystemClock.sleep(80)
        }
        val input = instrumentation.onUi {
            "viewFocused=${view.isFocused}, viewHeight=${view.height}, imeActive=${keyboard.isActive(view)}, " +
                "acceptingText=${keyboard.isAcceptingText}, nativeEditorFocused=$nativeEditorFocused, " +
                "nativeEditorEpoch=$nativeEditorEpoch, previousEditorEpoch=${gesture.previousEditorEpoch}"
        }
        throw MeasurementRefused("The selected plain editor did not become ready after touch ($lastState, $input)")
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

    private fun <T> requestProbe(
        active: WebExtension.Port,
        action: String,
        timeout: Long = WAIT_MS,
        receive: (JSONObject) -> T,
    ): T {
        val reply = CompletableFuture<T>()
        val deadline = SystemClock.elapsedRealtime() + timeout
        try {
            instrumentation.onUi {
                check(viewReady(active)) { "The measurement page changed before $action" }
                check(onProbeReply == null)
                onProbeReply = respond@{ message ->
                    onProbeReply = null
                    if (reply.isDone || SystemClock.elapsedRealtime() >= deadline) return@respond
                    try {
                        reply.complete(receive(message))
                    } catch (failure: Exception) {
                        reply.completeExceptionally(failure)
                    }
                }
                active.postMessage(JSONObject().put("request", sequence).put("action", action))
            }
            return reply.get(timeout, TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            reply.cancel(false)
            instrumentation.onUi { onProbeReply = null }
        }
    }

    private fun <T : Any> await(description: String, timeout: Long = WAIT_MS, read: () -> T?): T {
        val deadline = SystemClock.elapsedRealtime() + timeout
        do {
            instrumentation.onUi(read)?.let { return it }
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < deadline)
        val diagnostic = if (site == Site.FIXTURE) instrumentation.onUi { " (${fixtureDiagnostic()})" } else ""
        throw TimeoutException("Timed out waiting for $description$diagnostic")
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

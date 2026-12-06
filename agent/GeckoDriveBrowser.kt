// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.json.JSONObject
import org.lemma.browser.rules.Origin
import org.lemma.browser.securefill.CodeDigits
import org.lemma.browser.securefill.FillExposureBoundary
import org.lemma.browser.securefill.FillKind
import org.lemma.browser.securefill.PasswordFill
import org.lemma.browser.securefill.PasswordTarget
import org.lemma.browser.securefill.PreparedSecureFill
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** The activity owns a private Gecko seat and supplies its foreground and origin checks. */
class GeckoDriveBrowser(
    val view: DriveGeckoView,
    private val runtime: GeckoRuntime,
    private val extension: WebExtension,
    private val foreground: () -> Boolean,
    private val allowsUri: (URI) -> Boolean,
    private val receiveDownload: (WebResponse) -> Boolean,
    private val onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
) : DriveBrowser, AutoCloseable {
    private inner class Tab(val id: String, val chat: Boolean, val session: GeckoSession, val mapper: PageMapper) {
        var uri: URI? = null
        var title = ""
        var navigation = 0L
        var location = 0L
        var loading = false
        var loaded = false
        var history: GeckoSession.HistoryDelegate.HistoryList? = null
        var scrollY = 0

        fun historyTarget(offset: Int): URI? =
            history?.let { parseUri(it.getOrNull(it.currentIndex + offset)?.uri) }
    }

    private inner class Prepared(
        override val context: StepContext,
        val source: Tab,
        val originalActive: String,
        val revision: Long,
        val input: JSONObject? = null,
    ) : PreparedBrowserStep

    private inner class SecureTarget(
        override val context: StepContext,
        private val tab: Tab,
        private val ticket: Int,
        override val boxes: Int,
    ) : PreparedSecureFill {
        private val seat = seatEpoch
        private val document = tab.mapper.documentEpoch
        override val targetBinding = "$seat/$document/$ticket"

        private fun ownsEditor() = tabs[activeId] === tab && seatEpoch == seat && tab.uri == context.page &&
            !tab.loading && tab.mapper.documentEpoch == document

        private fun command(operation: String, index: Int? = null, count: Int? = null): CompletableFuture<JSONObject> =
            if (!ownsEditor()) done(JSONObject()) else tab.mapper.input("secure-$operation",
                JSONObject().put("ticket", ticket).put("index", index).put("count", count))

        private fun check(operation: String, index: Int? = null, count: Int? = null): CompletableFuture<Boolean> =
            command(operation, index, count).thenApply { it.optBoolean("data") }

        override fun isCurrent() = check("current")

        private fun release(complete: Boolean = false) {
            if (editor === tab.session) editor = null
            // A same-document navigation revokes input but leaves its renderer fence installed.
            if (tab.mapper.documentEpoch == document && tab.mapper.isReady) {
                tab.mapper.input("secure-clear", JSONObject().put("ticket", ticket).put("complete", complete))
            }
        }

        override fun typeCode(digits: CodeDigits, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
            fun allowed() = ownsEditor() && editor === tab.session && stillAuthorized()
            fun type(index: Int): CompletableFuture<Boolean> {
                if (!allowed()) return done(false)
                if (index == digits.size) return done(true)
                val box = if (boxes == 1) 0 else index
                val count = if (boxes == 1) index else 0
                return check("digit", box, count).thenCompose { ready ->
                    if (!ready || !allowed() || !fillExposure.protect(tab.id, document) ||
                        !view.secureDigit(digits.digitAt(index))) done(false)
                    else poll(::allowed) { check("receipt", box) }.thenCompose { received ->
                        if (received) type(index + 1) else done(false)
                    }
                }
            }
            if (!ownsEditor() || !stillAuthorized() || !view.requestFocus()) return done(false)
            editor = tab.session
            return check("arm", count = digits.size).thenCompose { armed ->
                if (!armed) done(false)
                else poll(::allowed) { check("keys-ready") }.thenCompose { ready ->
                    if (ready) type(0) else done(false)
                }
            }.whenComplete { filled, failure ->
                release(failure == null && filled == true && runCatching { allowed() }.getOrDefault(false))
            }
        }

        override fun fillPassword(
            origin: Origin,
            fill: PasswordFill,
            stillAuthorized: () -> Boolean,
            finished: CompletionStage<Unit>,
        ): CompletableFuture<Boolean> {
            fun allowed() = ownsEditor() && editor === tab.session && stillAuthorized()
            if (!ownsEditor() || !stillAuthorized() || !view.requestFocus()) return done(false)
            editor = tab.session
            val autofill = tab.session.autofillSession
            return command("password").thenCompose { reply ->
                val proof = reply.optJSONObject("data") ?: return@thenCompose done(false)
                val rect = readRect(proof) ?: return@thenCompose done(false)
                val screen = RectF(rect.left, rect.top, rect.right, rect.bottom)
                val transform = Matrix()
                tab.session.getClientToScreenMatrix(transform)
                transform.mapRect(screen)
                fun focused(): Autofill.Node? = autofill.focused?.takeIf { node ->
                    node.domain == origin.value && node.hint == Autofill.Hint.PASSWORD &&
                        abs(node.screenRect.left - screen.left) <= 3f && abs(node.screenRect.right - screen.right) <= 3f &&
                        abs(node.screenRect.top - screen.top) <= 3f && abs(node.screenRect.bottom - screen.bottom) <= 3f
                }
                poll(::allowed) { done(focused() != null) }.thenCompose { ready ->
                    val field = focused()?.takeIf { ready } ?: return@thenCompose done(false)
                    check("password-dispatch").thenCompose { current ->
                        fun canRequest() = allowed() && focused() === field
                        if (!current || !canRequest()) done(false)
                        else {
                            val target = PasswordTarget(origin, checkNotNull(context.target).ref, tab.id, autofill.dataFor(field).id)
                            val applied = CompletableFuture<Boolean>()
                            fun pending() = !applied.isDone && ownsEditor() && editor === tab.session
                            val invalidation = tab.mapper.onEditorInvalidated(ticket) { applied.complete(false) }
                            val gate = view.armSecureAutofill(autofill, target.virtualId) { applyValue ->
                                // The manager can return its dataset before its window dismisses.
                                poll(::pending) { done(canRequest()) }.thenCompose { foreground ->
                                    if (!foreground) done(false) else check("password-commit")
                                }.thenCompose { approved ->
                                    if (!approved || !pending() || !canRequest() ||
                                        !fillExposure.protect(tab.id, document) || !applyValue()) done(false)
                                    else poll(::pending) { check("password-filled") }
                                }.whenComplete { observed, error -> applied.complete(error == null && observed == true) }
                            }
                            applied.whenComplete { _, _ ->
                                gate.close()
                                invalidation.close()
                            }
                            finished.whenComplete { _, _ -> scheduler.dispatch { applied.complete(false) } }
                            try {
                                fill.fill(target, ::canRequest, finished).whenComplete { requested, error ->
                                    if (error != null || requested != true) scheduler.dispatch { applied.complete(false) }
                                }
                            } catch (_: RuntimeException) {
                                applied.complete(false)
                            }
                            applied
                        }
                    }
                }
            }.whenComplete { _, _ -> release() }
        }
    }

    private inner class Opening(val tab: Tab, val previous: Tab)

    private data class FormCrop(val tabId: String, val target: ElementRef, val bitmap: Bitmap)
    private data class StagedRequest(val step: Prepared, val lease: RequestApprovalLease)

    private data class Touch(val point: PointF, val downAt: Long)
    private data class Download(
        val tabId: String,
        val uri: URI,
        val authorized: () -> Boolean,
        var received: Boolean = false,
    )

    private val scheduler = AndroidDriveScheduler()
    private val tabs = linkedMapOf<String, Tab>()
    private val profile = "lemma-drive-${UUID.randomUUID()}"
    private var tabSequence = 0
    private var activeId: String? = null
    private var seatEpoch = 0L
    private var editor: GeckoSession? = null
    private var textCommit: AtomicBoolean? = null
    private var touch: Touch? = null
    private var choiceCleanup: (() -> Unit)? = null
    private var download: Download? = null
    private var elementOperation: Any? = null
    private var agentLoad: GeckoSession? = null
    private var opening: Opening? = null
    private var formCrop: FormCrop? = null
    private var stagedRequest: StagedRequest? = null
    private val requestTransports = mutableMapOf<RequestApprovalLease, Tab>()
    private var closed = false
    private var secureFillEnabled = false
    private val fillExposure = FillExposureBoundary()

    /** Open the owner's initial page before Drive starts. Subsequent command loads use StepRunner. */
    fun openOwnerPage(uri: URI) {
        check(tabs.isEmpty() && !closed && uri.isWebUri() && allowsUri(uri))
        val tab = createTab("t1", false)
        tab.session.loadUri(uri.toASCIIString())
    }

    internal data class ReadBinding(val context: StepContext, val seatEpoch: Long, val documentEpoch: Long)

    internal fun readBinding(): ReadBinding? = tabs[activeId]?.let { tab ->
        tab.uri?.takeIf { canExpose(tab) && isAvailable() && !tab.loading && tab.mapper.isReady && allowsUri(it) }?.let {
            ReadBinding(StepContext(DriveStep.ReadMap, tab.id, it), seatEpoch, tab.mapper.documentEpoch)
        }
    }

    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> =
        readBinding()?.let { read(it, request) } ?: unavailablePage()

    internal fun read(binding: ReadBinding, request: PageRead): CompletableFuture<MappedPage> {
        val tab = tabs[activeId]
        if (tab == null || readBinding() != binding) return unavailablePage()
        return tab.mapper.read(request, view).thenApply {
            if (readBinding() != binding) {
                it.screenshot?.recycle()
                throw IllegalStateException("The page changed while reading")
            }
            tab.title = it.data.optString("title")
            it
        }
    }

    internal fun readTarget(binding: ReadBinding, request: PageRead): CompletableFuture<StepTarget?> {
        val tab = tabs[activeId] ?: return done(null)
        val ref = request.element ?: return done(null)
        if (readBinding() != binding) return done(null)
        val options = JSONObject().put("snapshot", request.snapshot).put("ref", ref).put("describe", true)
        return tab.mapper.input("locate", options).thenApply { reply ->
            val info = reply.optJSONObject("data") ?: return@thenApply null
            if (readBinding() != binding) return@thenApply null
            StepTarget(ElementRef(info.getString("snapshot"), ref), info.getString("role"), info.getString("name"),
                "", false, null, null, emptyList(), true, readRect(info) ?: TargetRect(0f, 0f, 0f, 0f))
        }
    }

    private fun unavailablePage() = CompletableFuture<MappedPage>().apply {
        completeExceptionally(IllegalStateException("The owned Gecko page is unavailable"))
    }

    /** Redacted crop for the native approval overlay. It is scoped to the current target. */
    fun crop(target: StepTarget): CompletableFuture<Bitmap?> {
        val tab = tabs[activeId] ?: return done(null)
        if (!isAvailable()) return done(null)
        formCrop?.takeIf { it.tabId == tab.id && it.target == target.ref }?.let {
            return done(it.bitmap.copy(Bitmap.Config.ARGB_8888, false))
        }
        return findTarget(tab, target.ref).thenCompose { geometry ->
            val rect = geometry?.let(::readRect)
            if (rect != target.rect || view.session !== tab.session) done(null)
            else tab.mapper.crop(view, target.ref, rect)
        }
    }

    fun locate(target: StepTarget): CompletableFuture<RectF?> {
        val tab = tabs[activeId] ?: return done(null)
        return findTarget(tab, target.ref).thenApply { data ->
            if (view.session === tab.session) data?.let { toSurface(tab, it) } else null
        }
    }

    private fun findTarget(tab: Tab, target: ElementRef): CompletableFuture<JSONObject?> =
        if (!canExpose(tab)) done(null) else tab.mapper.input("locate",
            JSONObject().put("snapshot", target.snapshotId).put("ref", target.ref))
            .handle { answer, _ -> answer?.optJSONObject("data") }

    override fun tabs(): List<DriveTab> = tabs.values.map { tab ->
        val title = if (canExpose(tab)) tab.title.ifEmpty { tab.uri?.host.orEmpty() } else "Private page"
        DriveTab(tab.id, title, tab.chat, tab.id == activeId)
    }

    private fun canExpose(tab: Tab) = fillExposure.permits(tab.id, tab.mapper.documentEpoch)

    override fun needsOwnerAfterSecureFill() = tabs[activeId]?.let { !canExpose(it) } == true

    override fun isAvailable(): Boolean =
        !closed && foreground() && tabs[activeId]?.session === view.session && view.isAttachedToWindow &&
            view.isShown && view.hasWindowFocus() && !view.keyboardVisible()

    override fun enableSecureFill() {
        secureFillEnabled = true
        view.secureAutofillOnly = true
        tabs.values.forEach { it.mapper.secureFillEnabled = true }
    }

    override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
        clearFormCrop()
        stagedRequest = null
        val initial = tabs[activeId] ?: return done(null)
        if (!canExpose(initial)) return done(null)
        val source = when (step) {
            is DriveStep.CloseTab -> tabs[step.tabId]
            is DriveStep.SwitchTab -> tabs[step.tabId]
            else -> initial
        } ?: return done(null)
        if (!canExpose(source)) return done(null)
        val page = source.uri ?: return done(null)
        if (!isAvailable() || !allowsUri(page) || source.loading) return done(null)
        if (step is DriveStep.SecureFill) return prepareSecureFill(step, source, page)
        val destination = when (step) {
            is DriveStep.Navigate -> step.uri
            is DriveStep.OpenTab -> step.uri
            DriveStep.Back -> source.historyTarget(-1) ?: return done(null)
            DriveStep.Forward -> source.historyTarget(1) ?: return done(null)
            else -> null
        }
        if (destination != null && (!destination.isWebUri() || !allowsUri(destination))) return done(null)
        val target = when (step) {
            is DriveStep.Click -> step.target
            is DriveStep.Type -> step.target
            is DriveStep.Select -> step.target
            is DriveStep.Check -> step.target
            is DriveStep.Download -> step.target
            else -> null
        }
        val tabId = if (step is DriveStep.OpenTab) "t${tabSequence + 1}" else source.id
        val revision = source.navigation
        if (target == null) return done(Prepared(StepContext(step, tabId, page, destination), source, initial.id, revision))
        val action = step.kind.name.lowercase(java.util.Locale.ROOT)
        val options = JSONObject().put("action", action).put("snapshot", target.snapshotId).put("ref", target.ref)
        if (step is DriveStep.Select) options.put("option", step.option.ref)
        if (step is DriveStep.Check) options.put("checked", step.checked)
        return source.mapper.input("prepare", options).thenApply { answer ->
            val data = answer.optJSONObject("data") ?: return@thenApply null
            val metadata = parseTarget(target, data) ?: return@thenApply null
            if (source.navigation != revision || initial.id != activeId ||
                metadata.destination?.let { !allowsUri(it) } == true
            ) return@thenApply null
            Prepared(StepContext(step, tabId, page, metadata.destination, metadata), source, initial.id, revision, data)
        }
    }

    private fun prepareSecureFill(
        step: DriveStep.SecureFill,
        tab: Tab,
        page: URI,
    ): CompletableFuture<PreparedBrowserStep?> {
        if (!secureFillEnabled) return done(null)
        val seat = seatEpoch
        val document = tab.mapper.documentEpoch
        val options = JSONObject().put("snapshot", step.target.snapshotId).put("ref", step.target.ref)
            .put("kind", step.secret.wireName)
        return tab.mapper.input("secure-prepare", options).thenApply { reply ->
            val data = reply.optJSONObject("data") ?: return@thenApply null
            val ticket = data.optInt("ticket", -1)
            val boxes = data.optInt("boxes", -1)
            if (seat != seatEpoch || document != tab.mapper.documentEpoch || page != tab.uri ||
                ticket < 1 || boxes != 1 && (step.secret != FillKind.CODE || boxes !in 4..8)
            ) return@thenApply null
            val rect = readRect(data) ?: return@thenApply null
            val name = if (step.secret == FillKind.CODE) "One-time code" else "Password field"
            val target = StepTarget(step.target, "textbox", name, "", true, null, null, emptyList(), true, rect)
            SecureTarget(StepContext(step, tab.id, page, target = target), tab, ticket, boxes)
        }
    }

    override fun holdRequest(
        step: PreparedBrowserStep,
        network: GuardLease,
        expected: RequestEndpoint?,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> {
        val prepared = step as? Prepared ?: return done(null)
        if (!isAvailable() || tabs[activeId] !== prepared.source || prepared.context.target == null) return done(null)
        fun ownsTab() = isAvailable() && tabs[activeId] === prepared.source
        return GeckoRequestGate.arm(extension, prepared.source.mapper, prepared.context, network, allowsUri, expected) { from, to ->
            if (!ownsTab()) done(null)
            else armRedirect(from, to).thenApply { redirect ->
                if (ownsTab()) redirect else {
                    runCatching { redirect?.cancel() }
                    null
                }
            }
        }.thenApply { lease ->
            if (lease != null) {
                stagedRequest = StagedRequest(prepared, lease)
                requestTransports[lease] = prepared.source
                lease.transportClosed.whenComplete { _, _ -> requestTransports.remove(lease) }
            }
            lease
        }
    }

    override fun perform(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<Boolean> {
        val prepared = step as? Prepared ?: return done(false)
        val context = prepared.context
        val tab = prepared.source
        fun beforeDispatch() = stillAuthorized() && isAvailable() && activeId == prepared.originalActive &&
            tabs[tab.id] === tab && tab.navigation == prepared.revision && tab.uri == context.page
        if (!beforeDispatch()) return done(false)
        val destination = context.destination
        return when (val action = context.step) {
            is DriveStep.Navigate -> load(tab, stillAuthorized, target = action.uri) { tab.session.loadUri(action.uri.toASCIIString()) }
            DriveStep.Back -> if (tab.historyTarget(-1) == destination) load(tab, stillAuthorized, target = destination) { tab.session.goBack() } else done(false)
            DriveStep.Forward -> if (tab.historyTarget(1) == destination) load(tab, stillAuthorized, target = destination) { tab.session.goForward() } else done(false)
            DriveStep.Reload -> load(tab, stillAuthorized, start = tab.session::reload)
            is DriveStep.OpenTab -> {
                if (tabs.size >= StepRunner.MAX_TABS || context.tabId != "t${tabSequence + 1}") return done(false)
                val newTab = createTab(context.tabId, true)
                val pending = Opening(newTab, tab)
                opening = pending
                load(newTab, stillAuthorized) { newTab.session.loadUri(action.uri.toASCIIString()) }
                    .whenComplete { applied, _ ->
                        if (opening === pending) {
                            opening = null
                            if (applied != true) discardOpening(pending)
                        }
                    }
            }
            is DriveStep.SwitchTab -> {
                select(tab)
                done(true)
            }
            is DriveStep.CloseTab -> {
                if (tabs.size == 1) return done(false)
                if (tab.id == activeId) select(tabs.values.first { it !== tab })
                closeTab(tab)
                done(true)
            }
            is DriveStep.Scroll -> {
                val initialY = tab.scrollY
                val direction = if (action.direction == ScrollDirection.DOWN) 1.0 else -1.0
                tab.session.panZoomController.scrollBy(
                    ScreenLength.zero(), ScreenLength.fromVisualViewportHeight(direction * action.viewports),
                    PanZoomController.SCROLL_BEHAVIOR_AUTO,
                )
                poll(stillAuthorized) { done(tab.scrollY != initialY) }
            }
            else -> {
                val target = prepared.context.target
                if (stagedRequest?.step !== prepared || target == null) elementInput(prepared, ::beforeDispatch, stillAuthorized)
                else crop(target).thenCompose { bitmap ->
                    if (bitmap == null || !beforeDispatch()) {
                        bitmap?.recycle()
                        done(false)
                    } else {
                        // The old document can become unavailable as soon as Gecko stages the request.
                        formCrop = FormCrop(tab.id, target.ref, bitmap)
                        elementInput(prepared, ::beforeDispatch, stillAuthorized)
                    }
                }
            }
        }
    }

    private fun elementInput(
        prepared: Prepared,
        before: () -> Boolean,
        authorized: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val data = prepared.input ?: return done(false)
        if (!data.optBoolean("eligible")) return done(false)
        val tab = prepared.source
        val request = stagedRequest?.takeIf { it.step === prepared }?.lease
        val args = JSONObject().put("ticket", data.getInt("ticket")).put("requestClick", request != null)
        val step = prepared.context.step
        if (elementOperation != null) return done(false)
        val operation = Any()
        elementOperation = operation
        val documentEpoch = tab.mapper.documentEpoch
        val validationStarted = SystemClock.uptimeMillis()
        fun current() = elementOperation === operation && before() && tab.mapper.documentEpoch == documentEpoch
        fun gestureCurrent() = current() && SystemClock.uptimeMillis() - validationStarted < 2_500
        fun running() = elementOperation === operation && authorized()
        return tab.mapper.input("validate", args).thenCompose { response ->
            val proof = response.optJSONObject("data") ?: return@thenCompose done(false)
            val point = toSurface(tab, proof)?.let { PointF(it.centerX(), it.centerY()) }
            if (!gestureCurrent() || point == null) return@thenCompose done(false)
            if (proof.optBoolean("already")) return@thenCompose done(true)
            if (step is DriveStep.Select) installChoice(tab, args, proof, ::current)
            val downloads = if (step is DriveStep.Download) {
                val uri = prepared.context.destination ?: return@thenCompose done(false)
                Download(tab.id, uri, ::running).also { download = it }
            } else null
            if (step is DriveStep.Type) editor = tab.session
            agentLoad = tab.session
            val checkRelease = {
                val dispatch = request?.openDispatch()?.toCompletableFuture() ?: done(true)
                dispatch.thenCompose { open ->
                    if (!open || !gestureCurrent()) done(false)
                    else tab.mapper.input("hit", args).thenApply { reply ->
                        val live = reply.optJSONObject("data")
                        gestureCurrent() && live != null && toSurface(tab, live)?.contains(point.x, point.y) == true
                    }
                }
            }
            tap(point, ::gestureCurrent, checkRelease) {
                toSurface(tab, proof)?.contains(point.x, point.y) == true
            }.thenCompose { tapped ->
                if (!tapped) return@thenCompose done(false)
                if (request != null) return@thenCompose done(true)
                if (downloads != null) return@thenCompose poll(::running, 8_000L) { done(downloads.received) }
                val committed = if (step is DriveStep.Type) type(tab, args, step.text, ::current) else done(true)
                committed.thenCompose { typed ->
                    if (!typed) done(false)
                    else poll(::running) {
                        if (tab.navigation != prepared.revision) return@poll done(step is DriveStep.Click && tab.loaded)
                        val effectArgs = if (step is DriveStep.Type) JSONObject()
                            .put("ticket", args.getInt("ticket")).put("text", step.text) else args
                        tab.mapper.input("effect", effectArgs).handle { observed, _ ->
                            observed?.optJSONObject("data")?.optBoolean("effective") == true
                        }
                    }
                }
            }
        }.whenComplete { _, _ ->
            if (elementOperation === operation) clearNativeInput()
            if (request == null && tab.mapper.isReady && tab.mapper.documentEpoch == documentEpoch) tab.mapper.input("clear", args)
        }
    }

    private fun type(
        tab: Tab,
        args: JSONObject,
        text: String,
        authorized: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val token = AtomicBoolean(true)
        textCommit = token
        val revocation = tab.mapper.onEditorInvalidated(args.getInt("ticket")) { token.set(false) }
        fun canCommit() = token.get() && authorized()
        return poll(::canCommit, 4_000L) {
            tab.mapper.input("editor", args).thenApply {
                it.optJSONObject("data")?.optBoolean("focused") == true && plainConnection() != null
            }
        }.thenCompose { ready ->
            if (!ready || !canCommit()) return@thenCompose done(false)
            val connection = plainConnection() ?: return@thenCompose done(false)
            val handler = connection.handler ?: view.handler ?: return@thenCompose done(false)
            val result = CompletableFuture<Boolean>()
            val posted = handler.post {
                val focused = CompletableFuture<Boolean>()
                scheduler.dispatch {
                    focused.complete(canCommit() && plainConnection() === connection)
                }
                val allowed = runCatching { focused.get(1, TimeUnit.SECONDS) }.getOrDefault(false)
                val committed = allowed && token.compareAndSet(true, false) &&
                    runCatching { connection.commitText(text, 1) }.getOrDefault(false)
                scheduler.dispatch { result.complete(committed) }
            }
            if (!posted) result.complete(false)
            result
        }.whenComplete { _, _ -> revocation.close() }
    }

    private fun plainConnection(): InputConnection? {
        if (!view.isFocused) return null
        val info = EditorInfo()
        val connection = view.onCreateInputConnection(info) ?: return null
        val type = info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return connection.takeIf {
            type == InputType.TYPE_CLASS_TEXT && info.initialSelStart >= 0 && info.initialSelEnd >= 0
        }
    }

    private fun tap(
        point: PointF,
        authorized: () -> Boolean,
        beforeRelease: () -> CompletionStage<Boolean>,
        positionValid: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val gesture = Touch(point, SystemClock.uptimeMillis())
        touch = gesture
        if (!view.touch(gesture.downAt, MotionEvent.ACTION_DOWN, point)) {
            touch = null
            return done(false)
        }
        fun release(ready: Boolean) {
            if (touch !== gesture) {
                result.complete(false)
            } else {
                touch = null
                val allowed = ready && authorized() && positionValid()
                val delivered = view.touch(gesture.downAt, if (allowed) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, point)
                result.complete(allowed && delivered)
            }
        }
        scheduler.after(24) {
            if (touch !== gesture || !authorized() || !positionValid()) {
                release(false)
            } else {
                try {
                    beforeRelease().whenComplete { ready, error ->
                        scheduler.dispatch { release(ready == true && error == null) }
                    }
                } catch (_: RuntimeException) {
                    release(false)
                }
            }
        }
        val deadline = scheduler.after(2_500) { if (touch === gesture) release(false) }
        return result.whenComplete { _, _ -> deadline.close() }
    }

    private fun installChoice(tab: Tab, args: JSONObject, proof: JSONObject, authorized: () -> Boolean) {
        val id = proof.getString("choiceId")
        val label = proof.getString("choice")
        val previous = tab.session.promptDelegate
        val delegate = object : GeckoSession.PromptDelegate {
            override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                choiceCleanup?.invoke()
                choiceCleanup = null
                if (session !== tab.session || !authorized()) return GeckoResult.fromValue(prompt.dismiss())
                val choices = flattenChoices(prompt.choices)
                val choice = choices.singleOrNull { !it.disabled && it.id == id && it.label == label }
                    ?: return GeckoResult.fromValue(prompt.dismiss())
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                tab.mapper.input("confirm-choice", args).whenComplete { message, _ ->
                    val fresh = message?.optJSONObject("data")
                    val response = if (!authorized() || fresh?.optString("choiceId") != id) prompt.dismiss()
                    else when (prompt.type) {
                        ChoicePrompt.Type.MULTIPLE -> prompt.confirm(choices.filter { it.selected || it === choice }.toTypedArray())
                        ChoicePrompt.Type.SINGLE, ChoicePrompt.Type.MENU -> prompt.confirm(choice)
                        else -> prompt.dismiss()
                    }
                    result.complete(response)
                }
                return result
            }
        }
        choiceCleanup = { if (tab.session.promptDelegate === delegate) tab.session.promptDelegate = previous }
        tab.session.promptDelegate = delegate
    }

    private fun flattenChoices(choices: Array<ChoicePrompt.Choice>): List<ChoicePrompt.Choice> =
        choices.filterNot { it.separator }.flatMap { choice ->
            choice.items?.let(::flattenChoices) ?: listOf(choice)
        }

    private fun load(
        tab: Tab,
        authorized: () -> Boolean,
        target: URI? = null,
        start: () -> Unit,
    ): CompletableFuture<Boolean> {
        val revision = tab.navigation
        val location = tab.location
        val historyIndex = tab.history?.currentIndex
        agentLoad = tab.session
        start()
        return poll(authorized, 10_000L) {
            val movedInDocument = target != null && tab.uri == target &&
                (tab.location != location || tab.history?.currentIndex != historyIndex)
            done(!tab.loading && tab.loaded && (tab.navigation != revision ||
                movedInDocument && tab.historyTarget(0) == target))
        }
    }

    private fun poll(
        authorized: () -> Boolean,
        timeout: Long = 1_800L,
        check: () -> CompletableFuture<Boolean>,
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        val expiresAt = scheduler.nowMillis() + timeout
        fun next() {
            if (!authorized() || scheduler.nowMillis() >= expiresAt) {
                result.complete(false)
                return
            }
            check().whenComplete { value, error ->
                if (error == null && value == true) result.complete(authorized())
                else scheduler.after(35, ::next)
            }
        }
        next()
        return result
    }

    private fun createTab(id: String, chat: Boolean): Tab {
        check(Looper.myLooper() == Looper.getMainLooper() && !closed && tabs.size < StepRunner.MAX_TABS)
        check(id == "t${++tabSequence}")
        val session = GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).contextId(profile).build())
        lateinit var tab: Tab
        val mapper = PageMapper(session, extension, allowsUri) { tab.uri }
        mapper.secureFillEnabled = secureFillEnabled
        tab = Tab(id, chat, session, mapper)
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (tab.id == activeId) seatEpoch++
                tab.location++
                tab.uri = parseUri(url)
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> =
                GeckoResult.fromValue(if (parseUri(request.uri)?.let(allowsUri) == true) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (tab.id == activeId) seatEpoch++
                tab.navigation++
                tab.title = ""
                tab.loading = true
                tab.loaded = false
                tab.mapper.invalidateDocument()
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.loaded = success
                if (agentLoad === session) agentLoad = null
            }
        }
        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                tab.scrollY = scrollY
            }
        }
        session.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onHistoryStateChange(session: GeckoSession, historyList: GeckoSession.HistoryDelegate.HistoryList) {
                tab.history = historyList
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val pending = download
                if (pending?.tabId == id && !pending.received && parseUri(response.uri) == pending.uri &&
                    pending.authorized() && runCatching { receiveDownload(response) }.getOrDefault(false)
                ) pending.received = true
                else runCatching { response.body?.close() }
            }
        }
        val defaultInput = session.textInput.delegate
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate by defaultInput {
            override fun showSoftInput(session: GeckoSession) {
                if (editor !== session) defaultInput.showSoftInput(session)
            }
        })
        onTabSession(id, session)
        session.open(runtime)
        tabs[id] = tab
        select(tab)
        return tab
    }

    private fun select(tab: Tab) {
        if (view.session !== tab.session) {
            view.releaseSession()
            view.setSession(tab.session)
        }
        if (activeId != tab.id) seatEpoch++
        activeId = tab.id
    }

    private fun closeTab(tab: Tab) {
        tabs.remove(tab.id)
        requestTransports.filterValues { it === tab }.keys.forEach { lease -> runCatching { lease.cancel() } }
        tab.mapper.close()
        if (tab.session.isOpen) tab.session.close()
    }

    private fun discardOpening(pending: Opening) {
        if (tabs[pending.tab.id] !== pending.tab) return
        if (activeId == pending.tab.id) select(pending.previous)
        closeTab(pending.tab)
    }

    private fun clearFormCrop() {
        formCrop?.bitmap?.recycle()
        formCrop = null
    }

    override fun cancelInput() {
        clearFormCrop()
        stagedRequest = null
        requestTransports.keys.toList().forEach { lease -> runCatching { lease.cancel() } }
        val load = agentLoad
        agentLoad = null
        val pending = opening
        opening = null
        clearNativeInput()
        load?.takeIf { it.isOpen }?.stop()
        if (pending != null) discardOpening(pending)
    }

    private fun clearNativeInput() {
        elementOperation = null
        textCommit?.set(false)
        textCommit = null
        touch?.let { view.touch(it.downAt, MotionEvent.ACTION_CANCEL, it.point) }
        touch = null
        choiceCleanup?.invoke()
        choiceCleanup = null
        editor = null
        download = null
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelInput()
        view.releaseSession()
        for (tab in tabs.values) {
            tab.mapper.close()
            tab.session.close()
        }
        tabs.clear()
        activeId = null
    }

    private fun toSurface(tab: Tab, proof: JSONObject): RectF? {
        val expected = proof.optJSONObject("view") ?: return null
        val rect = readRect(proof) ?: return null
        val client = RectF()
        tab.session.getClientBounds(client)
        if (abs(client.width() - expected.getDouble("width")) > 1 ||
            abs(client.height() - expected.getDouble("height")) > 1
        ) return null
        val transform = Matrix()
        val clientOrigin = floatArrayOf(0f, 0f)
        val pageOrigin = floatArrayOf(expected.getDouble("pageLeft").toFloat(), expected.getDouble("pageTop").toFloat())
        tab.session.getPageToSurfaceMatrix(transform)
        transform.mapPoints(pageOrigin)
        tab.session.getClientToSurfaceMatrix(transform)
        transform.mapPoints(clientOrigin)
        if (abs(pageOrigin[0] - clientOrigin[0]) > 1 || abs(pageOrigin[1] - clientOrigin[1]) > 1) return null
        val local = RectF(rect.left, rect.top, rect.right, rect.bottom)
        transform.mapRect(local)
        val visible = Rect()
        return local.takeIf { view.getLocalVisibleRect(visible) && RectF(visible).contains(it) }
    }

    private fun readRect(data: JSONObject): TargetRect? {
        val array = data.optJSONArray("rect") ?: return null
        val points = FloatArray(4) { array.optDouble(it).toFloat() }
        if (points.any { !it.isFinite() } || points[0] >= points[2] || points[1] >= points[3]) return null
        return TargetRect(points[0], points[1], points[2], points[3])
    }

    private fun parseTarget(ref: ElementRef, data: JSONObject): StepTarget? {
        val form = data.optJSONObject("form")
        val fields = form?.optJSONArray("fields")
        return StepTarget(
            ref, data.optString("role"), data.optString("name"), data.optString("type"), data.optBoolean("sensitive"),
            parseUri(form?.opt("uri") as? String ?: data.opt("destination") as? String),
            form?.optString("method"),
            List(fields?.length() ?: 0) { index ->
                val field = checkNotNull(fields).getJSONObject(index)
                val masked = field.getBoolean("masked")
                PreviewField(field.getString("name"), if (masked) "••••" else field.getString("value"), masked)
            },
            form?.optBoolean("complete") ?: true,
            readRect(data) ?: return null,
            data.opt("choice") as? String,
            data.optBoolean("downloadTarget"),
            displayAddress = parseUri(data.opt("displayAddress") as? String),
            displaySourceOrigin = parseUri(data.opt("displaySource") as? String)?.driveOrigin(),
        )
    }

    private fun parseUri(value: String?): URI? =
        value?.let { runCatching { URI(it) }.getOrNull() }?.takeIf(URI::isWebUri)

    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
}

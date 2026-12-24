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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.agent.media.MediaSource
import org.lemma.browser.agent.media.screenMediaDownload
import org.lemma.browser.agent.classify.ProviderOrigins
import org.lemma.browser.agent.frames.FrameMaps
import org.lemma.browser.agent.keys.KeyInput
import org.lemma.browser.agent.settle.PageSettle
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.DriveTabTitles
import org.lemma.browser.agent.tabs.ObservationWindow
import org.lemma.browser.agent.tabs.PersonalDriveTabs
import org.lemma.browser.agent.tabs.PersonalReadGate
import org.lemma.browser.agent.tabs.SettlementAuthority
import org.lemma.browser.rules.Origin
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.agent.visual.DriveScreenshots
import org.lemma.browser.agent.visual.PictureTake
import org.lemma.browser.agent.visual.PictureTries
import org.lemma.browser.agent.visual.PointInput
import org.lemma.browser.agent.visual.PointTarget
import org.lemma.browser.agent.visual.PressPictures
import org.lemma.browser.agent.visual.ScreenshotMarks
import org.lemma.browser.agent.visual.ScreenshotTaker
import org.lemma.browser.agent.visual.SeatScreenshots
import org.lemma.browser.core.BrowserRuntime
import org.lemma.browser.core.shownTitle
import org.lemma.browser.securefill.CodeDigits
import org.lemma.browser.securefill.FillExposureBoundary
import org.lemma.browser.securefill.FillKind
import org.lemma.browser.securefill.PreparedSecureFill
import org.lemma.browser.securefill.SecureInput
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.LemmaAutofillNodeIdentity
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import org.lemma.browser.guard.NetworkGuard
import java.net.URI
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** A refreshed approval, with the verified crop included for a held request. */
class ApprovalPreview(val bitmap: Bitmap?)

/** The activity owns a private Gecko seat and supplies its foreground and origin checks. */
class GeckoDriveBrowser(
    val view: DriveGeckoView,
    private val runtime: GeckoRuntime,
    private val extension: WebExtension,
    private val foreground: () -> Boolean,
    private val allowsUri: (URI) -> Boolean,
    private val receiveDownload: (WebResponse) -> Boolean,
    private val allowOwnedPopups: Boolean,
    private val onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
    private val handoffPersonal: ((String, GeckoSession, URI?) -> Unit)? = null,
) : DriveBrowser, AutoCloseable {
    constructor(
        view: DriveGeckoView,
        runtime: GeckoRuntime,
        extension: WebExtension,
        foreground: () -> Boolean,
        allowsUri: (URI) -> Boolean,
        receiveDownload: (WebResponse) -> Boolean,
        onTabSession: (String, GeckoSession) -> Unit = { _, _ -> },
    ) : this(view, runtime, extension, foreground, allowsUri, receiveDownload, false, onTabSession)

    private inner class Tab(
        val id: String, val chat: Boolean, val session: GeckoSession, val mapper: PageMapper, val opener: Tab?,
    ) {
        var uri: URI? = null
        /** The page's own title, for the owner's screen only. It lives as long as this document. */
        var title: String? = null
        var navigation = 0L
        var location = 0L
        var loading = false
        var loaded = false
        var history: GeckoSession.HistoryDelegate.HistoryList? = null
        var scrollX = 0
        var scrollY = 0

        fun historyTarget(offset: Int): URI? {
            val entries = history ?: return null
            val index = entries.currentIndex
            val current = uri ?: return null
            if (parseUri(entries.getOrNull(index)?.uri) != current) return null
            return parseUri(entries.getOrNull(index + offset)?.uri)
        }
    }

    private inner class Prepared(
        override val context: StepContext,
        val source: Tab,
        val originalActive: String,
        val revision: Long,
        val input: JSONObject? = null,
        val point: PointPlan? = null,
        val key: KeyPlan? = null,
    ) : PreparedBrowserStep {
        /** B48 Part C: the page's state just before the input, for what the step changed. Started at dispatch. */
        var baseline: CompletableFuture<JSONObject?>? = null
        var baselineAuthority: SettlementAuthority? = null
        private val sourceProof = source.mapper.proofFor(context.displaySourceOrigin)
        val documentEpoch = source.mapper.documentEpoch
        val boundaryEpoch = seatEpoch
        val tabVersion = taskTabs?.identity(source.id)?.binding?.tabVersion
        var repeats: (StepContext) -> Boolean = { false }
            private set
        override fun authorizeRepeat(allows: (StepContext) -> Boolean) { repeats = allows }
        override val auditOrigin: String? get() = sourceProof?.origin
        fun revokeAuditOrigin() { sourceProof?.revoke() }

        override fun screenPresentation(): CompletableFuture<Boolean> {
            fun current() = isAvailable() && activeId == originalActive && tabs[source.id] === source &&
                source.navigation == revision && source.uri == context.page && source.mapper.documentEpoch == documentEpoch &&
                (!requiresTabBinding || boundaryEpoch == seatEpoch && tabVersion == taskTabs?.identity(source.id)?.binding?.tabVersion)
            if (!current()) return done(false)
            if (input == null) {
                val options = JSONObject().put("destination", context.destination?.driveOrigin())
                return source.mapper.input("origins", options).handle { reply, failure ->
                    val proof = reply?.optJSONObject("data")
                    failure == null && current() && proof != null &&
                        (context.displaySourceOrigin == null || proof.opt("source") == true) &&
                        (context.displayDestinationOrigin == null || proof.opt("destination") == true)
                }
            }
            val ticket = input.optInt("ticket").takeIf { it > 0 } ?: return done(false)
            return source.mapper.input("screen", JSONObject().put("ticket", ticket)).handle { reply, failure ->
                failure == null && current() && reply?.opt("data") == true
            }
        }

        override fun screenAuditOrigin(): CompletableFuture<String?> {
            fun sourceIsCurrent() = tabs[source.id] === source && source.navigation == revision && source.uri == context.page
            val origin = auditOrigin?.takeIf { sourceIsCurrent() } ?: return done(null)
            return source.mapper.input("origins", JSONObject()).handle { reply, failure ->
                origin.takeIf {
                    failure == null && sourceIsCurrent() && auditOrigin == origin &&
                        reply?.optJSONObject("data")?.opt("source") == true
                }
            }
        }
    }

    private inner class SecureTarget(
        override val context: StepContext,
        private val tab: Tab,
        private val ticket: Int,
        override val boxes: Int,
        private val renderer: String,
    ) : PreparedSecureFill {
        private val seat = seatEpoch
        private val document = tab.mapper.documentEpoch
        private var retirement: CompletableFuture<Boolean>? = null
        private var lastDelivery: PageMapper.SecureDelivery? = null
        override val targetBinding = "$seat/$document/$ticket"

        private fun ownsEditor() = retirement == null && tabs[activeId] === tab && seatEpoch == seat && tab.uri == context.page &&
            !tab.loading && tab.mapper.documentEpoch == document

        private fun command(operation: String, options: JSONObject = JSONObject()): CompletableFuture<JSONObject> =
            if (!ownsEditor()) done(JSONObject()) else tab.mapper.input("secure-$operation",
                options.put("ticket", ticket))

        private fun check(operation: String, options: JSONObject = JSONObject()): CompletableFuture<Boolean> =
            command(operation, options).thenApply { it.optBoolean("data") }

        override fun isCurrent() = check("current")

        override fun revokeInput(): CompletableFuture<Boolean> {
            retirement?.let { return it }
            if (editor === tab.session) editor = null
            val delivery = lastDelivery
            val settled = delivery?.settled?.thenApply { true } ?: done(true)
            retirement = settled
            tab.mapper.revokeSecureInput(ticket, document, delivery)
            return settled
        }

        private fun deliveryReceipt(finalCodeDigit: Boolean = false): PageMapper.SecureDelivery? {
            if (!isAvailable() || !ownsEditor() || editor !== tab.session) return null
            return tab.mapper.trackSecureDelivery(ticket, renderer, finalCodeDigit)?.also { lastDelivery = it }
        }

        private fun pageEffectCommand(
            operation: String, input: SecureInput, options: JSONObject = JSONObject(), focusView: Boolean = false,
        ): CompletableFuture<JSONObject> {
            if (!ownsEditor() || !input.beginPageEffect()) return done(JSONObject())
            if (focusView) editor = tab.session
            val receipt = deliveryReceipt() ?: return done(JSONObject())
            // Register settlement before native focus can re-enter Stop/expiry or
            // dispatch a page listener. A refusal still needs the renderer's clear.
            if (focusView && (!runCatching { view.requestFocus() }.getOrDefault(false) ||
                    !ownsEditor() || input.remainingMillis() <= 0)) {
                tab.mapper.revokeSecureInput(ticket, document, receipt)
                return receipt.settled.thenApply { JSONObject() }
            }
            return tab.mapper.input("secure-$operation", options.put("ticket", ticket), receipt)
        }

        override fun typeCode(digits: CodeDigits, input: SecureInput): CompletableFuture<Boolean> {
            fun budget() = if (ownsEditor() && editor === tab.session) input.remainingMillis() else 0L
            fun type(index: Int): CompletableFuture<Boolean> {
                if (index == digits.size) return done(true)
                if (budget() <= 0) return done(false)
                val proof = NativeEditorProof(ticket, document)
                val args = JSONObject().put("ticket", ticket).put("index", index).put("nonce", proof.nonce)
                return pageEffectCommand("prove", input, args).thenCompose { reply ->
                    val echo = reply.optJSONObject("data")
                    if (!proof.consume(echo?.opt("ticket"), echo?.opt("nonce"), tab.mapper.documentEpoch) ||
                        budget() <= 0 || !fillExposure.protect(tab.id, document)
                    ) return@thenCompose done(false)
                    val remaining = input.beginDelivery()
                    if (remaining <= 0) return@thenCompose done(false)
                    val digit = digits.digitAt(index)
                    val commit = args.put("digit", digit).put("budgetMillis", remaining)
                    val delivery = deliveryReceipt(finalCodeDigit = index + 1 == digits.size) ?: return@thenCompose done(false)
                    tab.mapper.input("secure-commit", commit, delivery).thenCompose { result ->
                        if (result.optBoolean("data")) type(index + 1) else done(false)
                    }
                }
            }
            if (!ownsEditor() || input.remainingMillis() <= 0) return done(false)
            return pageEffectCommand("start", input, JSONObject().put("count", digits.size), focusView = true).thenCompose { reply ->
                if (reply.optBoolean("data")) type(0) else done(false)
            }.whenComplete { _, _ -> revokeInput() }
        }

        override fun fillPassword(
            requestDataset: (Int, () -> Boolean) -> CompletionStage<Boolean>,
            input: SecureInput,
            finished: CompletionStage<Unit>,
        ): CompletableFuture<Boolean> {
            fun budget() = if (ownsEditor() && editor === tab.session) input.remainingMillis() else 0L
            fun allowed() = budget() > 0
            if (!ownsEditor() || input.remainingMillis() <= 0) return done(false)
            val autofill = tab.session.autofillSession
            val sourceOrigin = context.page.driveOrigin()
            return pageEffectCommand("password", input, focusView = true).thenCompose { reply ->
                val identity = reply.opt("data") as? String ?: return@thenCompose done(false)
                fun focused(): Autofill.Node? = autofill.focused?.takeIf { node ->
                    node.domain == sourceOrigin && node.hint == Autofill.Hint.PASSWORD &&
                        LemmaAutofillNodeIdentity.uuid(node) == identity
                }
                poll(::allowed) { done(focused() != null) }.thenCompose { ready ->
                    val field = focused()?.takeIf { ready } ?: return@thenCompose done(false)
                    check("password-dispatch").thenCompose { current ->
                        fun canRequest() = allowed() && focused() === field
                        if (!current || !canRequest()) done(false)
                        else {
                            val virtualId = autofill.dataFor(field).id
                            val applied = CompletableFuture<Boolean>()
                            fun pending() = !applied.isDone && ownsEditor() && editor === tab.session
                            val invalidation = tab.mapper.onEditorInvalidated(ticket) { applied.complete(false) }
                            val gate = view.armSecureAutofill(autofill, virtualId) { applyValue ->
                                // The manager can return its dataset before its window dismisses.
                                poll(::pending) { done(canRequest()) }.thenCompose { foreground ->
                                    if (!foreground) done(false) else check("password-prove").thenCompose { fresh ->
                                        val remaining = budget()
                                        if (!fresh || remaining <= 0) done(false)
                                        else check("password-commit", JSONObject().put("budgetMillis", remaining))
                                    }
                                }.thenCompose { approved ->
                                    if (!approved || !pending() || !canRequest() || !fillExposure.protect(tab.id, document) ||
                                        input.beginDelivery() <= 0
                                    ) return@thenCompose done(false)
                                    val receipt = deliveryReceipt() ?: return@thenCompose done(false)
                                    if (!applyValue()) {
                                        tab.mapper.settleSecureDelivery(receipt)
                                        done(false)
                                    } else poll(::pending) { check("password-filled") }.thenApply { observed ->
                                        if (observed) tab.mapper.settleSecureDelivery(receipt)
                                        observed
                                    }
                                }.whenComplete { observed, error -> applied.complete(error == null && observed == true) }
                            }
                            applied.whenComplete { _, _ ->
                                gate.close()
                                invalidation.close()
                            }
                            finished.whenComplete { _, _ -> scheduler.dispatch { applied.complete(false) } }
                            try {
                                requestDataset(virtualId, ::canRequest).whenComplete { requested, error ->
                                    if (error != null || requested != true) scheduler.dispatch { applied.complete(false) }
                                }
                            } catch (_: RuntimeException) {
                                applied.complete(false)
                            }
                            applied
                        }
                    }
                }
            }.whenComplete { _, _ -> revokeInput() }
        }
    }

    private inner class Opening(val tab: Tab, val previous: Tab)

    /** B48 Part B: a point step's aim, in the view's own pixels, bound to the screenshot it was aimed with. */
    private class PointPlan(
        val image: DriveScreenshot, val aim: PointTarget.Aim, val from: PointF, val to: PointF?, val scale: Float,
    )

    /** B48 Part C: a key step's key and its repeat count. */
    private class KeyPlan(val key: DriveKey, val repeat: Int)

    private data class FormCrop(val tabId: String, val target: ElementRef, val request: RequestApprovalLease, val bitmap: Bitmap)
    private data class StagedRequest(val step: Prepared, val lease: RequestApprovalLease)
    private class ElementOperation(val cancel: () -> Unit)

    private class Touch(val point: PointF, val downAt: Long)
    private data class Download(
        val tabId: String,
        val uri: URI,
        val authorized: () -> Boolean,
        val media: MediaDownloadEvidence?,
        val activityAt: java.util.concurrent.atomic.AtomicLong,
        val cancelled: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(),
        var received: Boolean = false,
        var checking: Boolean = false,
        var finished: Boolean = false,
        var body: java.io.InputStream? = null,
    )

    private val scheduler = AndroidDriveScheduler()
    override fun observeSecurePromptFocus(ownsFocus: () -> Boolean) { view.securePromptOwnsFocus = ownsFocus }
    private val tabs = linkedMapOf<String, Tab>()
    private val popups = GeckoPopupHandoff()
    private val profile = "lemma-drive-${UUID.randomUUID()}"
    private var tabSequence = 0
    private var activeId: String? = null
    private var seatEpoch = 0L
    private var taskTabs: org.lemma.browser.agent.tabs.DriveTabs? = null
    private var personalAccess: PersonalDriveTabs? = null
    private var tabBoundary: (Boolean) -> Unit = {}
    private var observationRetired: (() -> Unit)? = null
    internal var beforeObservedDispatch: (() -> Boolean)? = null
    internal var publishedRevision: String? = null
        private set

    internal fun watchObservedTab(listener: () -> Unit): AutoCloseable {
        check(observationRetired == null && requiresTabBinding && !closed)
        observationRetired = listener
        return AutoCloseable { if (observationRetired === listener) observationRetired = null }
    }

    internal fun observationWindow(
        expiresAt: Long, canRead: (StepContext) -> Boolean,
    ): ObservationWindow? {
        val selected = currentTabBinding() ?: return null
        val tab = tabs[activeId] ?: return null
        if (selected.tabRef != tab.id || !isAvailable() || !canExpose(tab)) return null
        if (tab.loading || tab.loaded && !tab.mapper.isReady) {
            return ObservationWindow(selected, expiresAt, null)
        }
        val read = readBinding() ?: return null
        if (!tab.loaded || selected.profile == DriveTabProfile.PERSONAL && read.personalScope == null ||
            !canRead(read.context) || selected != currentTabBinding() || read != readBinding()) return null
        val until = minOf(expiresAt, read.personalScope?.expiresAt ?: expiresAt)
        return ObservationWindow(selected, until, read)
    }
    override val requiresTabBinding: Boolean get() = taskTabs != null
    override fun currentTabBinding() = taskTabs?.binding()
    override fun observeTabBoundary(observer: (Boolean) -> Unit) { tabBoundary = observer }
    override fun clearStepVisuals() { if (requiresTabBinding) screenshotStore.clear() }
    /** Host opts in before creating its first task tab. */
    fun enableTaskTabs() {
        check(tabs.isEmpty() && !closed)
        if (taskTabs == null) {
            val registry = org.lemma.browser.agent.tabs.DriveTabs()
            taskTabs = registry
            personalAccess = PersonalDriveTabs(registry, SystemClock::elapsedRealtime)
        }
    }

    fun taskTabBinding(ref: String): DriveTabBinding? = taskTabs?.identity(ref)?.binding
    fun currentPersonalSite(): Origin? = tabs[activeId]?.uri?.httpsDriveOrigin()
    fun personalReadAllowed(binding: DriveTabBinding, origin: Origin): Boolean =
        personalAccess?.permitsRead(binding, origin) == true
    fun allowPersonalReadAfterScreenLock(binding: DriveTabBinding, origin: Origin, verified: Boolean): Boolean =
        personalAccess?.allowAfterScreenLock(binding, origin, verified) == true

    /** The classified seat wraps the whole policy, including its early review and provider branches. */
    fun protectTaskPolicy(policy: DrivePolicy, readNeeded: (DriveTabBinding, Origin) -> Unit): DrivePolicy {
        check(requiresTabBinding)
        return PersonalReadGate(::taskTabBinding, ::personalReadAllowed, readNeeded).protect(policy)
    }

    /** Native owner control; the step wire cannot call this. Cancel before rebinding or creating a page. */
    fun switchOwnerProfile(ref: String, target: DriveTabProfile): Boolean {
        val registry = taskTabs ?: return false
        if (closed || handoffPersonal == null || mode !in setOf(DriveMode.YOUR_TURN, DriveMode.YOU_ARE_DRIVING)) return false
        val old = tabs[ref] ?: return false
        if (registry.identity(ref)?.binding?.profile == target) return false
        if (target == DriveTabProfile.PERSONAL && !BrowserRuntime.ownsPersonalEngine(view.context, runtime)) return false
        cancelInput()
        tabBoundary(true) // revoke B50 approvals and any paused work before changing the native session
        onFileDocumentRetired?.invoke(ref)
        if (activeId == ref) observationRetired?.invoke()
        personalAccess?.revokeTab(ref)
        val changed = registry.switchOwner(ref, target) ?: return false
        // A new blank GeckoSession is mandatory: never retarget the old document's cookies.
        val fresh = attachTab(ref, old.chat, null, changed.after, nativePopup = false)
        tabs[ref] = fresh
        if (activeId == ref) {
            view.releaseSession()
            view.setSession(fresh.session)
            seatEpoch++
        }
        screenshotStore.clear()
        BrowserRuntime.discardPersonalDriveSession(old.session)
        old.mapper.closeAfterSecureDelivery {
            popups.close(old.session) {
                changed.retiredContext?.let { runtime.storageController.clearDataForSessionContext(it) }
            }
        }
        tabBoundary(true)
        return true
    }

    fun selectOwnerTab(ref: String): Boolean {
        if (!requiresTabBinding || closed || mode != DriveMode.YOU_ARE_DRIVING && mode != DriveMode.YOUR_TURN) return false
        val tab = tabs[ref] ?: return false
        select(tab)
        return true
    }

    fun openOwnerPrivateTab(): Boolean = openOwnerPrivateTab(null)

    fun openOwnerPrivateTab(uri: URI?): Boolean {
        if (!requiresTabBinding || closed || tabs.size >= StepRunner.MAX_TABS ||
            mode != DriveMode.YOU_ARE_DRIVING && mode != DriveMode.YOUR_TURN) return false
        if (uri != null && (!uri.isWebUri() || !allowsUri(uri))) return false
        val tab = createTab("t${tabSequence + 1}", false)
        uri?.let { tab.session.loadUri(it.toASCIIString()) }
        return true
    }

    /** Owner override opens a new regular session. Only the eligible URL crosses profiles. */
    fun openOwnerPersonalTab(source: DriveTabBinding): Boolean {
        val registry = taskTabs ?: return false
        if (closed || handoffPersonal == null || tabs.size >= StepRunner.MAX_TABS ||
            mode != DriveMode.YOU_ARE_DRIVING && mode != DriveMode.YOUR_TURN) return false
        if (!BrowserRuntime.ownsPersonalEngine(view.context, runtime)) return false
        val parent = tabs[source.tabRef] ?: return false
        val uri = parent.uri ?: return false
        if (parent.loading || !parent.loaded || !uri.isWebUri() || !allowsUri(uri)) return false
        val ref = "t${tabSequence + 1}"
        val identity = registry.openOwnerPersonal(ref, source) ?: return false
        tabSequence++
        val tab = attachTab(ref, false, parent, identity, nativePopup = false)
        tabs[ref] = tab
        select(tab)
        tab.session.loadUri(uri.toASCIIString())
        return true
    }

    fun closeOwnerTab(ref: String): Boolean {
        if (!requiresTabBinding || closed || mode != DriveMode.YOU_ARE_DRIVING && mode != DriveMode.YOUR_TURN) return false
        val tab = tabs[ref] ?: return false
        if (tabs.size == 1) return false
        val opener = tab.opener?.takeIf { tabs[it.id] === it }
        if (opener != null) select(opener) else if (activeId == ref) select(tabs.values.first { it !== tab })
        closeTab(tab)
        return true
    }
    private var editor: GeckoSession? = null
    private var touch: Touch? = null
    private var choiceCleanup: (() -> Unit)? = null
    private var download: Download? = null
    private val downloadChecks = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var elementOperation: ElementOperation? = null
    private val drivingDisplay = DrivingTargetDisplay()
    private var agentLoad: GeckoSession? = null
    private var opening: Opening? = null
    private var formCrop: FormCrop? = null
    private var stagedRequest: StagedRequest? = null
    private val requestTransports = mutableMapOf<RequestApprovalLease, Tab>()
    private val screenshotStore = SeatScreenshots()
    internal val screenshots: DriveScreenshots get() = screenshotStore
    private var refusal: String? = null
    private var unsent = false
    /** B66 · the permission card or the point step that may still ask for another picture. */
    private var pictureOwner: Any? = null
    private var waiting: CompletableFuture<Boolean>? = null

    /**
     * B48 Part F: report delivered native input or the start of an authorized wait. Only point steps
     * carry the screenshot they were aimed with. UI only: never delivers input or grants permission.
     */
    internal var onTrustedDispatch: ((DriveStep, DriveScreenshot?) -> Unit)? = null

    private fun pointBinding(tab: Tab) = PointTarget.Binding(
        tab.id, tab.navigation, tab.mapper.documentEpoch, tab.scrollX, tab.scrollY, view.width, view.height,
    )

    override fun knowsScreenshot(step: DriveStep): Boolean {
        val tab = tabs[activeId] ?: return false
        val aim = PointTarget.aim(step) ?: return false
        return PointTarget.current(screenshotStore, aim, pointBinding(tab)) != null
    }

    override fun takeRefusal(): String? = refusal.also { refusal = null }

    override fun takeUnsent(): Boolean = unsent.also { unsent = false }

    private fun refused(code: String?): CompletableFuture<PreparedBrowserStep?> {
        refusal = code
        return done(null)
    }
    private var mode = DriveMode.YOU_ARE_DRIVING
    private var closed = false
    private var secureFillEnabled = false
    private val fillExposure = FillExposureBoundary()

    /** Open the owner's initial page before Drive starts. Subsequent command loads use StepRunner. */
    fun openOwnerPage(uri: URI) {
        check(tabs.isEmpty() && !closed && uri.isWebUri() && allowsUri(uri))
        val tab = createTab("t1", false)
        tab.session.loadUri(uri.toASCIIString())
    }

    internal class OrderPage(
        val origin: String?,
        val current: () -> Boolean,
        val read: () -> CompletableFuture<Map<String, String>?>,
    )

    /** Bind at Give back, but read nothing until the Owner separately confirms payment. */
    internal fun orderPage(allowed: (URI) -> Boolean): OrderPage? {
        val binding = readBinding() ?: return null
        val tab = tabs[activeId] ?: return null
        val site = binding.context.page
        val original = taskTabBinding(tab.id) ?: return null
        fun current() = mode in setOf(DriveMode.YOU_ARE_DRIVING, DriveMode.YOUR_TURN) &&
            tabs[activeId] === tab && currentTabBinding() == original && taskTabBinding(tab.id) == original &&
            readBinding() == binding && allowed(site)
        if (!current()) return null
        // Only a confirmed Personal task may offer a persistent reminder. Never pass the checkout path.
        val origin = site.screenedDriveOrigin()?.takeIf {
            original.profile == DriveTabProfile.PERSONAL && site.httpsDriveOrigin() != null
        }
        var used = false
        return OrderPage(origin, ::current) {
            if (used || !current()) CompletableFuture.completedFuture(null) else {
                used = true
                tab.mapper.ownerOrder(site, binding.documentEpoch, ::current)
            }
        }
    }

    internal enum class TabEnd { CLOSED, PROCESS_LOST }
    internal var onTaskPageEnded: ((TabEnd, (() -> Boolean)?) -> Unit)? = null

    /** An externally closed popup can return only through its exact surviving opener and profile. */
    private fun tabEnded(reason: TabEnd, address: URI?, parent: Tab?, binding: DriveTabBinding?) {
        val notify = onTaskPageEnded ?: return
        if (closed || mode != DriveMode.YOU_ARE_DRIVING || taskTabs == null) return
        val epoch = seatEpoch
        val opener = parent?.let { taskTabBinding(it.id) }
        var used = false
        val reopen: (() -> Boolean)? = if (address != null && address.isWebUri() && allowsUri(address) &&
            parent != null && binding != null && opener != null && opener.profile == binding.profile) {
            open@{
                if (used || mode != DriveMode.YOU_ARE_DRIVING || closed || !isAvailable() ||
                    epoch != seatEpoch || activeId != parent.id || tabs[parent.id] !== parent ||
                    taskTabBinding(parent.id) != opener || !address.isWebUri() || !allowsUri(address)) return@open false
                used = true
                val target = if (reason == TabEnd.CLOSED) {
                    if (tabs.size >= StepRunner.MAX_TABS || tabs.containsKey(binding.tabRef) ||
                        taskTabs?.openRefusal(org.lemma.browser.agent.tabs.DriveOpenSource.LINK,
                            opener.tabRef, opener.tabVersion) != null) return@open false
                    createTab("t${tabSequence + 1}", false, parent, nativePopup = false)
                } else {
                    if (parent.id != binding.tabRef || parent.uri != address || !parent.session.isOpen) return@open false
                    parent
                }
                target.session.loadUri(address.toASCIIString())
                true
            }
        } else null
        notify(reason, reopen)
    }

    /** Claimed on the Owner's Send handover. A changed document, profile or tab never inherits it. */
    internal fun reserveMessageFocus(ref: ElementRef, tabId: String): (() -> Unit)? {
        if (mode != DriveMode.WAITING_FOR_YOU) return null
        val binding = readBinding() ?: return null
        val tab = tabs[tabId] ?: return null
        if (activeId != tabId || binding.context.tabId != tabId) return null
        var used = false
        return {
            if (!used && mode == DriveMode.YOUR_TURN && tabs[activeId] === tab && readBinding() == binding) {
                used = true
                tab.mapper.focusOwnerMessage(ref, binding.context.page, binding.documentEpoch)
            }
        }
    }

    internal data class ReadBinding(
        val context: StepContext, val seatEpoch: Long, val documentEpoch: Long,
        val personalScope: PersonalDriveTabs.Scope?,
    )

    private fun personalScope(tab: Tab): PersonalDriveTabs.Scope? {
        val binding = taskTabBinding(tab.id) ?: return null
        val site = tab.uri?.httpsDriveOrigin() ?: return null
        return personalAccess?.scope(binding, site)
    }

    internal fun readBinding(): ReadBinding? = tabs[activeId]?.let { tab ->
        tab.uri?.takeIf { canExpose(tab) && isAvailable() && !tab.loading && tab.mapper.isReady && allowsUri(it) }?.let {
            ReadBinding(StepContext(DriveStep.ReadMap, tab.id, it), seatEpoch, tab.mapper.documentEpoch, personalScope(tab))
        }
    }

    internal var onFileDocumentRetired: ((String) -> Unit)? = null

    internal fun approvedFile(
        binding: ReadBinding, operation: String, options: JSONObject, dispatch: (() -> Boolean)? = null,
    ): CompletableFuture<JSONObject> {
        val tab = checkNotNull(tabs[binding.context.tabId])
        check(tab.mapper.documentEpoch == binding.documentEpoch)
        if (operation != "retire") check(readBinding() == binding && mode == DriveMode.DRIVING)
        return tab.mapper.approvedFile(operation, options, dispatch)
    }

    /**
     * The unguarded read of fixtures and tools. A screenshot it takes is retained (the guarded seat path retains it only
     * after its guard check and audit record), so a fixture can aim a point step with it.
     */
    fun read(request: PageRead = PageRead()): CompletableFuture<MappedPage> {
        val binding = readBinding() ?: return unavailablePage()
        val result = readBound(binding, request, reviewOnly = false, local = true)
        if (!request.publish) return result.thenApply(::publishedPage)
        val reply = readReply(binding, request)
        result.thenAccept { watchPublication(reply, it) }
        return result.deliverTo(reply, ::publishedPage)
    }

    /** Only the final client reply can retain an explicitly published map. */
    internal fun readReply(binding: ReadBinding, request: PageRead, authorized: () -> Boolean = { true }): CompletableFuture<MappedPage> {
        fun current() = authorized() && mode != DriveMode.STOPPED && readBinding() == binding
        return request.reply(if (binding.personalScope != null) ::current else null) { page, claim ->
            tabs.getValue(binding.context.tabId).mapper.publishSnapshot(page, claim, ::current)
        }
    }

    internal fun read(binding: ReadBinding, request: PageRead, reviewOnly: Boolean = false) =
        readBound(binding, request, reviewOnly, local = false)

    private fun readBound(
        binding: ReadBinding, request: PageRead, reviewOnly: Boolean, local: Boolean,
    ): CompletableFuture<MappedPage> {
        val tab = tabs[activeId]
        if (tab == null || readBinding() != binding) return unavailablePage()
        val captureBinding = ScreenshotTaker.Binding(
            tab.id, tab.navigation, tab.mapper.documentEpoch, tab.scrollX, tab.scrollY, view.width, view.height,
        )
        fun currentGeometry(): Boolean = readBinding() == binding &&
            runCatching { view.securePromptOwnsFocus?.invoke() != true }.getOrDefault(false) &&
            tab.navigation == captureBinding.navigation && tab.scrollX == captureBinding.scrollX &&
            tab.scrollY == captureBinding.scrollY && view.width == captureBinding.viewWidth &&
            view.height == captureBinding.viewHeight
        fun currentCapture() = mode == DriveMode.DRIVING && currentGeometry()
        // Preserve the old local read API's blurred thumbnail, not a point-addressable Drive screenshot.
        fun currentLegacyCapture() = local && mode == DriveMode.YOU_ARE_DRIVING && currentGeometry()
        // Only the raw owner API can observe the local top document after takeover. Neither
        // guarded seat can select this path. It never asks an opaque frame or publishes pins.
        val ownerOnly = local && binding.personalScope == null && !request.publish && mode == DriveMode.YOU_ARE_DRIVING &&
            taskTabBinding(tab.id)?.profile == DriveTabProfile.PERSONAL
        val legacy = request.screenshot && !reviewOnly && currentLegacyCapture()
        val read = when {
            ownerOnly -> tab.mapper.readOwnerTop(request)
            reviewOnly -> tab.mapper.readReview()
            legacy || !request.screenshot -> tab.mapper.readStaged(request, view)
            !currentCapture() -> tab.mapper.readStaged(request.copy(screenshot = false), view)
            else -> tab.mapper.readVisual(request, view, ::currentCapture) { bitmap, mask, data ->
                val ref = screenshotStore.nextRef() ?: return@readVisual null
                val sx = captureBinding.viewWidth.toDouble() / mask.viewportWidth
                val sy = captureBinding.viewHeight.toDouble() / mask.viewportHeight
                if (!sx.isFinite() || !sy.isFinite() || sx <= 0 || sy <= 0) return@readVisual null
                fun project(l: Float, t: Float, r: Float, b: Float) = ScreenshotMarks.Box(
                    floor(l * sx).toInt(), floor(t * sy).toInt(),
                    ceil(r * sx).toInt(), ceil(b * sy).toInt(),
                )
                // ScreenshotMask.cover paints each rectangle solid with one source pixel of margin;
                // the scaled copy needs the same again, so marks keep two view pixels clear.
                val masked = mask.rectangles.map { rect ->
                    val box = project(rect.left, rect.top, rect.right, rect.bottom)
                    ScreenshotMarks.Box(box.left - 2, box.top - 2, box.right + 2, box.bottom + 2)
                }
                // Frames the kit cannot prove (no authenticated origin) and payment, sign-in and
                // human-check providers are filled black before scaling (specs/B48.md Safety 7).
                val frames = frameBoxes(data.optJSONArray("frames"), ::project)
                data.remove("frames")
                val elements = data.optJSONArray("elements")
                val controls = setOf("button", "link", "textbox", "checkbox", "radio", "combobox",
                    "listbox", "option", "switch", "slider", "spinbutton", "searchbox", "tab", "menuitem", "clickable")
                val externalRefs = mutableSetOf<String>()
                val targets = if (!request.marks || elements == null) emptyList() else buildList {
                    for (i in 0 until elements.length()) {
                        val entry = elements.optJSONObject(i) ?: continue
                        if (entry.optString("role") !in controls) continue
                        val rect = entry.optJSONArray("rect") ?: continue
                        if (rect.length() != 4) continue
                        val v = List(4) { rect.optDouble(it).toFloat() }
                        if (v.any { !it.isFinite() } || v[0] >= v[2] || v[1] >= v[3]) continue
                        val controlRef = entry.optString("ref")
                        if (entry.optString("role") == "slider" && entry.optString("type") == "range" &&
                            entry.optString("name") != "Sensitive field" && !entry.has("frame")) {
                            externalRefs.add(controlRef)
                        }
                        add(ScreenshotMarks.Target(controlRef, project(v[0], v[1], v[2], v[3])))
                    }
                }
                val visual = ScreenshotTaker.take(ref, bitmap, captureBinding,
                    view.resources.displayMetrics.density, targets, masked, frames, ::currentCapture, externalRefs)
                    ?: return@readVisual null
                if (!request.marks && elements != null) {
                    // The rects only served the marks Claude did not ask for; they are not part of its map.
                    for (i in 0 until elements.length()) elements.optJSONObject(i)?.remove("rect")
                }
                if (screenshotStore.stage(visual)) visual else {
                    visual.pixels.recycle()
                    null
                }
            }
        }
        return read.thenApply {
            // The frame list only serves the screenshot; it is not part of the map Claude receives, and rects
            // are shown only with the marks they were asked for.
            it.data.remove("frames")
            if (!request.marks) it.data.optJSONArray("elements")?.let { all ->
                for (i in 0 until all.length()) all.optJSONObject(i)?.remove("rect")
            }
            if (readBinding() != binding || ownerOnly && mode != DriveMode.YOU_ARE_DRIVING) {
                it.screenshot?.recycle()
                if (it.visual != null) screenshotStore.discardStaged()
                throw IllegalStateException("The page changed while reading")
            }
            if (legacy && !currentLegacyCapture()) {
                it.screenshot?.recycle()
                MappedPage(it.data).also { page -> page.snapshotProof = it.snapshotProof }
            } else if (it.visual != null && !currentCapture()) {
                screenshotStore.discardStaged()
                MappedPage(it.data, it.screenshot).also { page -> page.snapshotProof = it.snapshotProof }
            } else it
        }
    }

    /** In-view frames, in view pixels. A frame without an authenticated origin has a null origin. */
    private fun frameBoxes(
        reported: JSONArray?, project: (Float, Float, Float, Float) -> ScreenshotMarks.Box,
    ): List<ScreenshotTaker.Frame> {
        reported ?: return emptyList()
        return buildList {
            for (i in 0 until reported.length()) {
                val frame = reported.optJSONObject(i) ?: continue
                val rect = frame.optJSONArray("rect")?.takeIf { it.length() == 4 } ?: continue
                val v = List(4) { rect.optDouble(it).toFloat() }
                if (v.any { !it.isFinite() } || v[0] >= v[2] || v[1] >= v[3]) continue
                val origin = frame.opt("origin") as? String
                add(ScreenshotTaker.Frame(origin?.takeIf { it.isNotEmpty() }, project(v[0], v[1], v[2], v[3])))
            }
        }
    }

    /**
     * The page to hand to the caller after its guarded, audited read: the same page when it carries no screenshot
     * or the store retained it, otherwise a copy without it. Call only at that publication boundary.
     */
    internal fun publishedPage(page: MappedPage): MappedPage {
        publishedRevision = page.snapshotProof?.snapshot
        if (page.data.optString("id").isNotBlank()) currentTabBinding()?.let {
            page.data.put("profile", it.profile.wireName).put("tab_ref", it.tabRef).put("tab_version", it.tabVersion)
        }
        val image = page.visual ?: return page
        if (runCatching { publishScreenshot(page) }.getOrDefault(false)) return page
        screenshotStore.discardStaged(image)
        return MappedPage(page.data, page.screenshot).also {
            it.snapshotProof = page.snapshotProof
            it.sourceProof = page.sourceProof
        }
    }

    /** A staged screenshot whose read was refused, cancelled or replaced is never retained. */
    internal fun discardUnpublishedScreenshot() = screenshotStore.discardStaged()

    /** A cancelled read may finish after another capture has replaced its provisional pixels. */
    internal fun watchPublication(reply: CompletableFuture<MappedPage>, staged: MappedPage?) {
        val image = staged?.visual ?: return
        reply.whenComplete { delivered, _ ->
            if (delivered?.visual !== image) scheduler.dispatch { screenshotStore.discardStaged(image) }
        }
    }

    /** Call only at the existing successful audited-read publication boundary. */
    internal fun publishScreenshot(page: MappedPage): Boolean {
        val visual = page.visual ?: return true
        val tab = tabs[activeId] ?: return false
        return mode == DriveMode.DRIVING && readBinding() != null && visual.tabId == tab.id &&
            visual.navigation == tab.navigation && visual.documentEpoch == tab.mapper.documentEpoch &&
            visual.scrollX == tab.scrollX && visual.scrollY == tab.scrollY &&
            visual.viewWidth == view.width && visual.viewHeight == view.height &&
            screenshotStore.retain(visual)
    }

    internal fun validateReadAfterGuard(
        binding: ReadBinding, page: MappedPage, lease: GuardLease, authorized: () -> Boolean,
    ): CompletableFuture<PageMapper.ReadPublication?> = try {
        lease.finish().thenComposeAsync<PageMapper.ReadPublication?>({ allowed ->
            val tab = tabs[binding.context.tabId]
            if (allowed == true && tab != null && readBinding() == binding && authorized()) tab.mapper.validateRead(page)
            else done(null)
        }, Executor { task -> scheduler.dispatch(task::run) }).toCompletableFuture().exceptionally { null }
    } catch (_: RuntimeException) {
        done(null)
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
        if (target.requestMethod != null) return cropHeld(tab, target)
        val owner = Any().also { pictureOwner = it }
        val asked = mode
        val revision = tab.navigation
        val epoch = tab.mapper.documentEpoch
        // An answer, Stop, the Owner's touch, a navigation, another tab or a newer card ends the tries.
        fun wanted() = pictureOwner === owner && mode == asked && isAvailable() && tabs[activeId] === tab &&
            tab.navigation == revision && tab.mapper.documentEpoch == epoch
        return findTarget(tab, target.ref).thenCompose { geometry ->
            val rect = geometry?.let(::readRect)
            if (rect != target.rect || view.session !== tab.session) done(null)
            else tab.mapper.cardCrop(view, target.ref, rect, ::wanted)
        }
    }

    fun refreshApproval(runner: StepRunner, approval: DriveApproval): CompletableFuture<ApprovalPreview?> {
        var bitmap: Bitmap? = null
        return runner.refreshApproval(approval) screen@{ request ->
            val tab = tabs[activeId] ?: return@screen done(false)
            val target = approval.target ?: return@screen done(false)
            cropHeld(tab, target, request).thenApply { image ->
                bitmap = image
                image != null
            }
        }.handle { safe, error ->
            if (safe == true && error == null) ApprovalPreview(bitmap)
            else {
                bitmap?.recycle()
                null
            }
        }
    }

    private fun cropHeld(tab: Tab, target: StepTarget, expected: RequestApprovalLease? = null): CompletableFuture<Bitmap?> {
        val crop = formCrop?.takeIf { it.tabId == tab.id && it.target == target.ref &&
            (expected == null || it.request === expected) } ?: return done(null)
        if (!isAvailable()) return done(null)
        return crop.request.screenPreview().handle { safe, failure ->
            if (safe == true && failure == null && formCrop === crop && tabs[activeId] === tab && isAvailable()) {
                crop.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } else null
        }.toCompletableFuture()
    }

    fun locate(target: StepTarget): CompletableFuture<RectF?> {
        val tab = tabs[activeId] ?: return done(null)
        return findTarget(tab, target.ref).thenApply { data ->
            if (view.session === tab.session) data?.let { toSurface(tab, it) } else null
        }
    }

    /** Return bounds for a caption only while the owned document still screens it as public. */
    fun locateForDisplay(target: StepTarget): CompletableFuture<RectF?> {
        val tab = tabs[activeId] ?: return done(null)
        val navigation = tab.navigation
        val documentEpoch = tab.mapper.documentEpoch
        fun current() = isAvailable() && tabs[activeId] === tab && tab.navigation == navigation &&
            tab.mapper.documentEpoch == documentEpoch
        return drivingDisplay.locate(::current) { findTarget(tab, target.ref, describe = true) }.thenApply { data ->
            data?.takeIf { it.opt("snapshot") == target.ref.snapshotId &&
                it.opt("name") == target.name && it.opt("role") == target.role }?.let { toSurface(tab, it) }
        }
    }

    private fun findTarget(tab: Tab, target: ElementRef, describe: Boolean = false): CompletableFuture<JSONObject?> =
        if (!canExpose(tab)) done(null) else tab.mapper.input("locate",
            JSONObject().put("snapshot", target.snapshotId).put("ref", target.ref).put("describe", describe))
            .handle { answer, _ -> answer?.optJSONObject("data") }

    /** Native inventory for tab limits and badges. A page label requires a guarded read. */
    override fun tabs(): List<DriveTab> = tabs.values.map {
        DriveTab(it.id, "", it.chat, it.id == activeId, taskTabs?.identity(it.id), it.loading)
    }

    private var titlesChanged: (() -> Unit)? = null

    /** B60: page names for the owner's own tab group. Nothing that leaves this screen reads them. */
    val ownerTitles: DriveTabTitles = object : DriveTabTitles {
        override fun read(): Map<DriveTabBinding, String> =
            if (closed || mode == DriveMode.STOPPED) emptyMap() else buildMap {
                tabs.values.forEach { tab ->
                    val binding = taskTabs?.identity(tab.id)?.binding ?: return@forEach
                    if (canExpose(tab)) shownTitle(tab.title, tab.uri?.toString())?.let { put(binding, it) }
                }
            }

        override fun watch(changed: (() -> Unit)?) { titlesChanged = changed }
    }

    private fun setTitle(tab: Tab, title: String?) {
        tab.title = title.takeUnless { closed || mode == DriveMode.STOPPED || tabs[tab.id] !== tab }
        titlesChanged?.invoke()
    }

    private fun dropTitles() {
        tabs.values.forEach { it.title = null }
        titlesChanged?.invoke()
    }

    private fun canExpose(tab: Tab) = fillExposure.permits(tab.id, tab.mapper.documentEpoch)

    override fun needsOwnerAfterSecureFill() = tabs[activeId]?.let { !canExpose(it) } == true

    override fun isAvailable(): Boolean =
        !closed && foreground() && tabs[activeId]?.session === view.session && view.isAttachedToWindow &&
            view.isShown && view.hasWindowFocus() && !view.keyboardVisible()

    override fun onDriveModeChanged(mode: DriveMode) {
        this.mode = mode
        if (mode == DriveMode.STOPPED) {
            publishedRevision = null
            tabs.values.forEach { it.mapper.releaseSnapshot() }
            dropTitles()
        }
        // A point step can wait for the Owner's approval, so WAITING_FOR_YOU keeps the screenshots (its
        // staleness checks still apply). Anything that hands the page back to the Owner, and the end
        // of Drive, drops every one of them.
        if (mode == DriveMode.STOPPED || mode == DriveMode.YOUR_TURN || mode == DriveMode.YOU_ARE_DRIVING) {
            screenshotStore.clear()
        }
        view.updateKeyboardMode(mode)
    }

    override fun enableSecureFill() {
        secureFillEnabled = true
        view.secureAutofillOnly = true
        tabs.values.forEach { it.mapper.secureFillEnabled = true }
    }

    override fun prepare(step: DriveStep): CompletableFuture<PreparedBrowserStep?> {
        refusal = null
        clearFormCrop()
        stagedRequest = null
        // Navigation can leave the tab loading before the point-specific preparation path runs.
        if (step.kind in StepRunner.POINT_KINDS && !knowsScreenshot(step)) return refused("stale_screenshot")
        val initial = tabs[activeId] ?: return done(null)
        val initialEpoch = seatEpoch
        if (step is DriveStep.OpenTab) openRefusal(step)?.let { return refused(it) }
        if (!canExpose(initial)) return done(null)
        val source = when (step) {
            is DriveStep.CloseTab -> tabs[step.tabId]
            is DriveStep.SwitchTab -> tabs[step.tabId]
            is DriveStep.OpenTab -> if (requiresTabBinding && step.openerRef != null) tabs[step.openerRef] else initial
            else -> initial
        } ?: return done(null)
        if (!canExpose(source)) return done(null)
        val page = source.uri ?: return done(null)
        if (!isAvailable() || !allowsUri(page) || source.loading) return done(null)
        if (step is DriveStep.SecureFill) return prepareSecureFill(step, source, page)
        // B48: point steps resolve the element under the aimed point, and key steps the focused element, each into
        // the same prepared target a ref step would have. Wait has no target: it takes the generic path below.
        when (step) {
            is DriveStep.PointTap, is DriveStep.PointDrag, is DriveStep.PointScroll ->
                return preparePoint(step, source, page, initial)
            is DriveStep.Key, is DriveStep.TypeFocused -> return prepareFocused(step, source, page, initial)
            else -> Unit
        }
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
        val openSource = if (step is DriveStep.OpenTab) taskTabBinding(source.id) else null
        val revision = source.navigation
        if (target == null) {
            val origins = JSONObject().put("destination", destination?.driveOrigin())
            return source.mapper.input("origins", origins).handle { reply, _ ->
                if (initial.id != activeId || requiresTabBinding && seatEpoch != initialEpoch) return@handle null
                if (step is DriveStep.OpenTab) openRefusal(step)?.let {
                    refusal = it
                    return@handle null
                }
                if (source.navigation != revision || source.uri != page) return@handle null
                val proof = reply?.optJSONObject("data")
                val showSource = proof?.optBoolean("source") == true
                val showDestination = proof?.optBoolean("destination") == true
                val context = if (step is DriveStep.OpenTab) {
                    if (requiresTabBinding && (openSource == null || taskTabBinding(source.id) != openSource ||
                            tabs[source.id] !== source)) return@handle null
                    step.prepareOpenContext(tabId, page, openSource, showSource, showDestination)
                } else StepContext(step, tabId, page, destination,
                    displaySourceOrigin = page.screenedDriveOrigin(showSource),
                    displayDestinationOrigin = destination?.screenedDriveOrigin(showDestination))
                Prepared(context, source, initial.id, revision)
            }
        }
        val action = step.kind.name.lowercase(java.util.Locale.ROOT)
        val options = JSONObject().put("action", action).put("snapshot", target.snapshotId).put("ref", target.ref)
        if (step is DriveStep.Type) options.put("text", step.text)
        if (step is DriveStep.Select) options.put("option", step.option.ref)
        if (step is DriveStep.Check) options.put("checked", step.checked)
        return source.mapper.input("prepare", options).thenCompose { answer ->
            val data = answer.optJSONObject("data") ?: return@thenCompose done(null)
            if (data.optString("code") == "stale_ref") return@thenCompose refused("stale_ref")
            val metadata = parseTarget(target, data) ?: return@thenCompose done(null)
            if (source.navigation != revision || initial.id != activeId ||
                (requiresTabBinding && seatEpoch != initialEpoch) ||
                metadata.destination?.let { !allowsUri(it) } == true
            ) return@thenCompose done(null)
            val uri = metadata.destination
            val evidence = if (step is DriveStep.Download && uri != null && MediaSource.isDirectPath(uri)) {
                source.mapper.mediaDownloadProof(uri)
            } else done(null)
            evidence.thenApply { media ->
                if (source.navigation != revision || source.uri != page || initial.id != activeId ||
                    (requiresTabBinding && seatEpoch != initialEpoch)) null
                else Prepared(StepContext(step, tabId, page, uri, metadata, mediaDownload = media),
                    source, initial.id, revision, data)
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ B48 · point steps

    /**
     * A fresh, masked capture of the view, in the screenshot's own scale, compared around every aimed point with the
     * screenshot Claude saw (specs/B48.md Rigour 1). Unreadable evidence is stale, never a pass.
     * B66: this is one try, complete in itself. [PressPictures] decides whether a lost picture is taken again.
     */
    private fun compareFreshRegion(
        tab: Tab, image: DriveScreenshot, aim: PointTarget.Aim, current: () -> Boolean,
    ): CompletableFuture<PictureTake<Boolean>> {
        if (!current()) return done(PictureTake.of(false))
        var lost: String? = null
        return tab.mapper.frameBoxes().thenCompose { reported ->
            tab.mapper.freshCover(view, current).thenApply { taken ->
                lost = taken.lost
                val (cover, mask) = taken.picture ?: return@thenApply false
                try {
                    if (!current()) return@thenApply false
                    val sx = view.width.toDouble() / mask.viewportWidth
                    val sy = view.height.toDouble() / mask.viewportHeight
                    if (!sx.isFinite() || !sy.isFinite() || sx <= 0 || sy <= 0) return@thenApply false
                    val frames = frameBoxes(reported) { l, t, r, b ->
                        ScreenshotMarks.Box(floor(l * sx).toInt(), floor(t * sy).toInt(), ceil(r * sx).toInt(), ceil(b * sy).toInt())
                    }
                    val fresh = ScreenshotTaker.take(image.ref, cover,
                        ScreenshotTaker.Binding(tab.id, tab.navigation, tab.mapper.documentEpoch, tab.scrollX, tab.scrollY,
                            view.width, view.height),
                        view.resources.displayMetrics.density, emptyList(), emptyList(), frames, current)
                        ?: return@thenApply false
                    try {
                        current() && PointTarget.regionsMatch(image, fresh.pixels, aim)
                    } finally {
                        fresh.pixels.recycle()
                    }
                } finally {
                    cover.recycle()
                }
            }
        }.handle { matched, _ -> lost?.let { PictureTake.lost(it) } ?: PictureTake.of(matched == true) }
    }

    private fun preparePoint(
        step: DriveStep, source: Tab, page: URI, initial: Tab, extraPictures: Int = PictureTries.EXTRA,
    ): CompletableFuture<PreparedBrowserStep?> {
        val aim = PointTarget.aim(step) ?: return refused("stale_screenshot")
        val image = PointTarget.current(screenshotStore, aim, pointBinding(source)) ?: return refused("stale_screenshot")
        val width = view.width.toFloat()
        val height = view.height.toFloat()
        val points = aim.points.map { PointInput.map(it, image.scale) }
        if (width <= 0f || height <= 0f || points.any { it.x < 0f || it.y < 0f || it.x >= width || it.y >= height }) {
            return refused("stale_screenshot")
        }
        val revision = source.navigation
        val epoch = source.mapper.documentEpoch
        val originalEpoch = seatEpoch
        fun current() = (!requiresTabBinding || originalEpoch == seatEpoch) && isAvailable() && activeId == initial.id && tabs[source.id] === source &&
            source.navigation == revision && source.uri == page && source.mapper.documentEpoch == epoch &&
            PointTarget.current(screenshotStore, aim, pointBinding(source)) === image
        // The runner can give the step up while its picture is being taken. Then no other one follows.
        val owner = Any().also { pictureOwner = it }
        fun wanted() = pictureOwner === owner && current()
        return PressPictures(SystemClock::uptimeMillis, extraPictures).match(::wanted) {
            compareFreshRegion(source, image, aim, ::current)
        }.thenCompose { fresh ->
            if (!fresh || !current()) return@thenCompose refused("stale_screenshot")
            val kind = when (step) {
                is DriveStep.PointTap -> "tap"
                is DriveStep.PointDrag -> "drag"
                else -> "scroll"
            }
            val options = JSONObject().put("kind", kind)
                .put("fx", points[0].x.toDouble() / width).put("fy", points[0].y.toDouble() / height)
            if (step is DriveStep.PointDrag) {
                options.put("toFx", points[1].x.toDouble() / width).put("toFy", points[1].y.toDouble() / height)
            }
            source.mapper.input("point-prepare", options).handle<PreparedBrowserStep?> { reply, failure ->
                // Document teardown also completes outstanding mapper requests exceptionally.
                if (!current()) {
                    refusal = "stale_screenshot"
                    return@handle null
                }
                if (failure != null) throw failure
                val data = reply?.optJSONObject("data") ?: return@handle null
                val frameOrigin = providerFrame(data)
                if (frameOrigin != null) {
                    return@handle Prepared(StepContext(step, source.id, page,
                        displaySourceOrigin = page.screenedDriveOrigin(), frameOrigin = frameOrigin), source, initial.id, revision)
                }
                if (data.optBoolean("unresolved")) {
                    refusal = "site_not_allowed"
                    return@handle null
                }
                val ref = runCatching { ElementRef(data.getString("snapshot"), data.getString("ref")) }.getOrNull()
                    ?: return@handle null
                val target = parseTarget(ref, data) ?: return@handle null
                if (target.destination?.let { !allowsUri(it) } == true) return@handle null
                val plan = PointPlan(image, aim, PointF(points[0].x, points[0].y),
                    points.getOrNull(1)?.let { PointF(it.x, it.y) }, image.scale)
                Prepared(StepContext(step, source.id, page, target.destination, target), source, initial.id, revision,
                    data, point = plan)
            }
        }
    }

    // ------------------------------------------------------------------------------------ B48 · key and focused typing

    private fun prepareFocused(
        step: DriveStep, source: Tab, page: URI, initial: Tab,
    ): CompletableFuture<PreparedBrowserStep?> {
        val revision = source.navigation
        val originalEpoch = seatEpoch
        val options = JSONObject()
        when (step) {
            is DriveStep.Key -> options.put("key", step.key.wireName)
            is DriveStep.TypeFocused -> options.put("text", step.text)
            else -> return refused(null)
        }
        return source.mapper.input("key-prepare", options).thenApply<PreparedBrowserStep?> { reply ->
            val data = reply.optJSONObject("data")
            if (source.navigation != revision || source.uri != page || initial.id != activeId || data == null ||
                (requiresTabBinding && originalEpoch != seatEpoch)) {
                return@thenApply null
            }
            val frameOrigin = providerFrame(data)
            if (data.has("code") && frameOrigin != null) {
                return@thenApply Prepared(StepContext(step, source.id, page,
                    displaySourceOrigin = page.screenedDriveOrigin(), frameOrigin = frameOrigin), source, initial.id, revision)
            }
            when (data.opt("code")) {
                "secure_field" -> { refusal = "secure_field"; return@thenApply null }
                "not_focused", "unreadable_frame" -> { refusal = "not_focused"; return@thenApply null }
            }
            val ref = runCatching { ElementRef(data.getString("snapshot"), data.getString("ref")) }.getOrNull()
                ?: return@thenApply null
            val target = parseTarget(ref, data) ?: return@thenApply null
            if (target.sensitive) { refusal = "secure_field"; return@thenApply null }
            if (target.destination?.let { !allowsUri(it) } == true) return@thenApply null
            // Typed text goes only into a plain editor; any other recipient takes keys, not text.
            if (step is DriveStep.TypeFocused && !data.optBoolean("plainEditor")) { refusal = "not_focused"; return@thenApply null }
            val plan = (step as? DriveStep.Key)?.let { KeyPlan(it.key, it.repeat) }
            Prepared(StepContext(step, source.id, page, target.destination, target), source, initial.id, revision,
                data, key = plan)
        }
    }

    /** Deliver [plan] one press at a time, the recipient re-verified and the page's key boundary re-armed before each. */
    private fun keyInput(
        prepared: Prepared, before: () -> Boolean, authorized: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val plan = prepared.key ?: return done(false)
        val data = prepared.input ?: return done(false)
        val ticket = data.optInt("ticket").takeIf { it > 0 } ?: return done(false)
        val tab = prepared.source
        if (elementOperation != null) return done(false)
        val request = stagedRequest?.takeIf { it.step === prepared }?.lease
        val args = JSONObject().put("ticket", ticket)
        val documentEpoch = tab.mapper.documentEpoch
        val operation = ElementOperation {
            prepared.revokeAuditOrigin()
            if (tab.mapper.isReady && tab.mapper.documentEpoch == documentEpoch) tab.mapper.input("clear", args)
        }
        elementOperation = operation
        fun current() = elementOperation === operation && before() && authorized() &&
            tab.mapper.documentEpoch == documentEpoch && view.isFocused && view.session === tab.session
        val strokes = KeyInput.plan(plan.key, plan.repeat)
        val shift = plan.key == DriveKey.SHIFT_TAB
        val downTime = SystemClock.uptimeMillis()
        fun press(index: Int): CompletableFuture<Boolean> {
            if (index == strokes.size) return done(true)
            if (!current()) return done(false)
            val check = JSONObject().put("ticket", ticket).put("first", index == 0)
            return tab.mapper.input("key-verify", check).thenCompose { verified ->
                if (verified.opt("data") != true || !current()) return@thenCompose done(false)
                // A held submit needs its request window open before the key that causes the request.
                val open = request?.openDispatch()?.toCompletableFuture() ?: done(true)
                open.thenCompose { opened ->
                    if (!opened || !current()) return@thenCompose done(false)
                    tab.mapper.input("key-arm", JSONObject().put("ticket", ticket)
                        .put("requestClick", request != null && index == 0)).thenCompose { armed ->
                        if (armed.opt("data") != true || !current()) return@thenCompose done(false)
                        val stroke = strokes[index]
                        val delivered = try {
                            if (shift) view.key(downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
                            view.key(downTime, KeyEvent.ACTION_DOWN, stroke.keyCode, stroke.metaState) &&
                                view.key(downTime, KeyEvent.ACTION_UP, stroke.keyCode, stroke.metaState)
                        } finally {
                            if (shift) view.key(downTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
                        }
                        if (!delivered) return@thenCompose done(false)
                        val next = CompletableFuture<Boolean>()
                        scheduler.after(if (index + 1 < strokes.size) 80 else 0) { next.complete(true) }
                        next.thenCompose { press(index + 1) }
                    }
                }
            }
        }
        // The native key event is queued. A form can replace the document
        // before an outstanding baseline reply, or after the old page first
        // reports quiet. Keep the original proof and let Gecko start the load.
        val activation = request == null && data.optJSONObject("form") != null &&
            (plan.key == DriveKey.ENTER || plan.key == DriveKey.SPACE)
        val dispatch = prepared.baseline?.thenCompose { press(0) } ?: press(0)
        return dispatch.thenCompose { delivered ->
            if (!delivered || !activation) return@thenCompose done(delivered)
            fun owns() = elementOperation === operation && !closed && activeId == tab.id && tabs[tab.id] === tab
            poll(::owns) { done(tab.navigation != prepared.revision || tab.uri != prepared.context.page) }
                .thenApply { owns() }
        }.whenComplete { applied, failure ->
            if (applied == true && failure == null) onTrustedDispatch?.invoke(prepared.context.step, null)
            if (elementOperation === operation) {
                if (request == null || applied != true || failure != null) {
                    if (tab.mapper.isReady && tab.mapper.documentEpoch == documentEpoch) tab.mapper.input("clear", args)
                }
                clearNativeInput()
            }
        }
    }

    // ------------------------------------------------------------------------------------------ B48 · wait and settle

    private fun sleep(millis: Long, authorized: () -> Boolean): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        waiting = result
        val timer = scheduler.after(millis) { result.complete(authorized()) }
        return result.whenComplete { _, _ ->
            timer.close()
            if (waiting === result) waiting = null
        }
    }

    private fun settlementAuthority(tab: Tab?): SettlementAuthority {
        val binding = tab?.let { taskTabBinding(it.id) }
        return SettlementAuthority(binding?.profile == DriveTabProfile.PERSONAL) {
            if (tab != null && tabs[tab.id] === tab && taskTabBinding(tab.id) == binding) personalScope(tab) else null
        }
    }

    override fun settle(step: PreparedBrowserStep, stillAuthorized: () -> Boolean): CompletableFuture<StepSettlement> {
        val prepared = step as? Prepared ?: return done(StepSettlement())
        val result = CompletableFuture<StepSettlement>()
        // An opened child can share cookies but never inherits its opener's read grant.
        // Even settlement samples read the DOM, title and URL. Check before sampling and on delivery.
        val selected = currentTabBinding()
        val sampledTab = tabs[activeId]
        val authority = settlementAuthority(sampledTab)
        fun maySample(): Boolean {
            if (!authority.permits(prepared.baselineAuthority)) return false
            if (!requiresTabBinding) return true
            if (selected == null || selected != currentTabBinding() || selected.tabRef != activeId) return false
            if (selected.profile == DriveTabProfile.PRIVATE) return true
            val site = currentPersonalSite() ?: return false
            return personalReadAllowed(selected, site)
        }
        fun finishWithoutSampling() {
            if (result.isDone) return
            if (sampledTab != null && sampledTab !== prepared.source) runCatching { sampledTab.mapper.settle("stop") }
            runCatching { prepared.source.mapper.settle("stop") }
            result.complete(StepSettlement())
        }
        val tracker = PageSettle(SystemClock.uptimeMillis())
        var startedEpoch = -1L
        var startedTab: Tab? = null
        var lastSample: JSONObject? = null
        fun report(settled: Boolean, last: JSONObject?) {
            if (result.isDone) return
            if (!maySample()) return finishWithoutSampling()
            val tab = tabs[activeId]
            val before = prepared.baseline?.takeIf { it.isDone && !it.isCompletedExceptionally }?.getNow(null)
            val urlChanged = tab == null || tab.id != prepared.source.id || tab.uri != prepared.context.page ||
                (before?.has("url") == true && last?.has("url") == true && before.optString("url") != last.optString("url"))
            val titleChanged = before?.has("title") == true && last?.has("title") == true &&
                before.optString("title") != last.optString("title")
            val contentChanged = before?.has("digest") == true && last?.has("digest") == true &&
                before.optString("digest") != last.optString("digest")
            runCatching { tab?.mapper?.settle("stop") }
            result.complete(StepSettlement(StepChanges(urlChanged, titleChanged, contentChanged), settled))
        }
        fun sampleLoop() {
            if (result.isDone) return
            if (closed || !stillAuthorized() || !maySample()) {
                finishWithoutSampling()
                return
            }
            val tab = tabs[activeId]
            val now = SystemClock.uptimeMillis()
            if (tab == null || tab.loading || !tab.mapper.isReady) {
                when (tracker.observe(now, null)) {
                    PageSettle.Status.TIMED_OUT -> report(false, lastSample)
                    else -> scheduler.after(100, ::sampleLoop)
                }
                return
            }
            val epoch = tab.mapper.documentEpoch
            val operation = if (startedTab === tab && startedEpoch == epoch) "sample" else "start"
            tab.mapper.settle(operation).whenComplete { data, _ ->
                scheduler.dispatch {
                    if (result.isDone) return@dispatch
                    if (closed || !stillAuthorized() || !maySample()) {
                        finishWithoutSampling()
                        return@dispatch
                    }
                    if (operation == "start" && data != null && tab.mapper.documentEpoch == epoch) {
                        startedTab = tab
                        startedEpoch = epoch
                    }
                    val sample = data?.takeIf { tabs[activeId] === tab && tab.mapper.documentEpoch == epoch &&
                        startedTab === tab && startedEpoch == epoch }
                    if (sample?.has("digest") == true) lastSample = sample
                    val observation = sample?.let {
                        if (!it.has("mutationRevision") || !it.has("requestRevision") || !it.has("requestsInFlight")) null
                        else PageSettle.Observation(epoch, it.optLong("mutationRevision"), it.optLong("requestRevision"),
                            it.optInt("requestsInFlight"))
                    }
                    when (tracker.observe(SystemClock.uptimeMillis(), observation)) {
                        PageSettle.Status.SETTLED -> report(true, sample)
                        PageSettle.Status.TIMED_OUT -> report(false, lastSample)
                        PageSettle.Status.WAITING -> scheduler.after(100, ::sampleLoop)
                    }
                }
            }
        }
        val deadline = authority.deadline(scheduler, PageSettle.CAP_MS, prepared.baselineAuthority,
            { !closed && stillAuthorized() }, ::finishWithoutSampling) { report(false, lastSample) }
        result.whenComplete { _, _ -> deadline.close() }
        sampleLoop()
        return result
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
            val renderer = data.optString("renderer")
            if (seat != seatEpoch || document != tab.mapper.documentEpoch || page != tab.uri ||
                ticket < 1 || boxes != 1 && (step.secret != FillKind.CODE || boxes !in 4..8) ||
                !org.lemma.browser.securefill.SecureRendererTracker.valid(renderer)
            ) return@thenApply null
            // The host classifier needs the same screened field/form evidence as ordinary
            // preparation. Generic map/sheet labels are not classification evidence.
            val target = parseTarget(step.target, data) ?: return@thenApply null
            if (!target.sensitive || target.type.isBlank() || target.role.isBlank() ||
                target.destination?.let { it.driveOrigin() != page.driveOrigin() || !allowsUri(it) } == true
            ) return@thenApply null
            SecureTarget(StepContext(step, tab.id, page, target = target), tab, ticket, boxes, renderer)
        }
    }

    override fun holdRequest(
        step: PreparedBrowserStep,
        network: GuardLease,
        expected: RequestEndpoint?,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> = holdRequest(step, network, expected, false, armRedirect)

    override fun holdLiveWrite(
        step: PreparedBrowserStep,
        network: GuardLease,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> = holdRequest(step, network, null, true, armRedirect)

    private fun holdRequest(
        step: PreparedBrowserStep,
        network: GuardLease,
        expected: RequestEndpoint?,
        captureLiveWrite: Boolean,
        armRedirect: (URI, URI) -> CompletionStage<GuardLease?>,
    ): CompletionStage<RequestApprovalLease?> {
        val prepared = step as? Prepared ?: return done(null)
        val target = prepared.context.target ?: return done(null)
        if (target.frameOrigin != null && (target.frameReceiver == null || target.formMethod == null ||
                expected != null || captureLiveWrite)
        ) return done(null)
        if (!isAvailable() || tabs[activeId] !== prepared.source ||
            (requiresTabBinding && prepared.boundaryEpoch != seatEpoch)) return done(null)
        fun ownsTab() = isAvailable() && tabs[activeId] === prepared.source
        // Gecko does not give a service-worker fetch a tab ID. Admit that channel only when this
        // private context has had one tab, and independently verify the real registration in Gecko.
        val mayOwnWorker = captureLiveWrite && tabSequence == 1
        // Native POST and DELETE use the joined hold only on an exact configured route.
        val signedRoute = expected?.method == "DELETE" ||
            expected?.method == "POST" && target.formMethod != null
        val fence = if (captureLiveWrite || expected != null) {
            NetworkGuard.ownedWrites(runtime, prepared.context.page, mayOwnWorker, expected, requiresPasskey = signedRoute)
        } else null
        if (captureLiveWrite && fence == null) return done(null)
        return GeckoRequestGate.arm(extension, prepared.source.mapper, prepared.context, network, allowsUri, expected,
            captureLiveWrite, mayOwnWorker, fence) { from, to ->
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
        unsent = false
        val prepared = step as? Prepared ?: return done(false)
        val context = prepared.context
        val tab = prepared.source
        fun beforeDispatch(): Boolean {
            if (!stillAuthorized() || beforeObservedDispatch?.invoke() == false) return false
            val samePage = activeId == prepared.originalActive && tabs[tab.id] === tab &&
                tab.navigation == prepared.revision && tab.uri == context.page
            if (!samePage && prepared.point != null) refusal = "stale_screenshot"
            return samePage && isAvailable() &&
                (!requiresTabBinding || prepared.boundaryEpoch == seatEpoch &&
                    prepared.tabVersion == taskTabs?.identity(tab.id)?.binding?.tabVersion)
        }
        // Check before starting settlement and again on its reply. A swipe can itself change
        // scroll position after DOWN, so the in-progress gesture keeps its own authority check.
        fun ready() = pointStillBound(prepared) && beforeDispatch()
        fun refuse(): CompletableFuture<Boolean> {
            // A nonselected opener may have changed independently of the command tab.
            if (context.step is DriveStep.OpenTab && activeId == prepared.originalActive && prepared.boundaryEpoch == seatEpoch) {
                refusal = openRefusal(context.step)
            }
            return done(false)
        }
        if (!ready()) return refuse()
        prepared.baselineAuthority = settlementAuthority(tab)
        val baseline = tab.mapper.settle("start")
        prepared.baseline = baseline
        return baseline.thenCompose {
            if (ready()) performPrepared(prepared, ::beforeDispatch, stillAuthorized) else refuse()
        }
    }

    private fun pointStillBound(prepared: Prepared): Boolean {
        val plan = prepared.point ?: return true
        if (PointTarget.current(screenshotStore, plan.aim, pointBinding(prepared.source)) === plan.image) return true
        refusal = "stale_screenshot"
        return false
    }

    private fun performPrepared(
        prepared: Prepared, beforeDispatch: () -> Boolean, stillAuthorized: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val context = prepared.context
        val tab = prepared.source
        val destination = context.destination
        return when (val action = context.step) {
            is DriveStep.Wait -> sleep(action.millis, stillAuthorized).also {
                runCatching { onTrustedDispatch?.invoke(action, null) }
            }
            is DriveStep.Navigate -> load(tab, stillAuthorized, target = action.uri) { tab.session.loadUri(action.uri.toASCIIString()) }
            DriveStep.Back -> if (tab.historyTarget(-1) == destination) {
                load(tab, stillAuthorized, target = destination, historyOffset = -1) { tab.session.goBack() }
            } else done(false)
            DriveStep.Forward -> if (tab.historyTarget(1) == destination) {
                load(tab, stillAuthorized, target = destination, historyOffset = 1) { tab.session.goForward() }
            } else done(false)
            DriveStep.Reload -> load(tab, stillAuthorized, start = tab.session::reload)
            is DriveStep.OpenTab -> {
                if (tabs.size >= StepRunner.MAX_TABS || context.tabId != "t${tabSequence + 1}") return done(false)
                openRefusal(action)?.let {
                    refusal = it
                    return done(false)
                }
                val parent = if (requiresTabBinding) action.openerRef?.let(tabs::get) else null
                // Selecting bumps the opener's version. Keep it live for every policy poll during load.
                val newTab = createTab(context.tabId, true, parent, nativePopup = false, deferSelection = requiresTabBinding)
                val pending = Opening(newTab, tab)
                opening = pending
                fun ownsOpening(): Boolean {
                    if (opening !== pending || tabs[newTab.id] !== newTab) return false
                    if (!requiresTabBinding) return stillAuthorized()
                    // The opener can also be the policy source. Preserve its precise refusal
                    // when its loss invalidates authorization but the command tab is still live.
                    val authorized = beforeDispatch()
                    if (activeId != prepared.originalActive || prepared.boundaryEpoch != seatEpoch) return false
                    openRefusal(action)?.let {
                        refusal = it
                        return false
                    }
                    return authorized
                }
                load(newTab, ::ownsOpening) {
                    newTab.session.loadUri(action.uri.toASCIIString())
                }.whenComplete { applied, _ ->
                    if (opening === pending) {
                        opening = null
                        if (applied != true) discardOpening(pending)
                        else if (requiresTabBinding) select(newTab, intentional = true)
                    }
                }
            }
            is DriveStep.SwitchTab -> {
                select(tab, intentional = true)
                done(true)
            }
            is DriveStep.CloseTab -> {
                if (tabs.size == 1) return done(false)
                if (tab.id == activeId) select(tabs.values.first { it !== tab }, intentional = true)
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
                val request = stagedRequest?.takeIf { it.step === prepared }?.lease
                if (request == null || target == null) elementInput(prepared, beforeDispatch, stillAuthorized)
                else tab.mapper.crop(view, target.ref, target.rect, request).thenCompose { bitmap ->
                    if (bitmap == null || !beforeDispatch()) {
                        bitmap?.recycle()
                        done(false)
                    } else {
                        // The old document can become unavailable as soon as Gecko stages the request.
                        formCrop = FormCrop(tab.id, target.ref, request, bitmap)
                        elementInput(prepared, beforeDispatch, stillAuthorized)
                    }
                }
            }
        }
    }

    private fun elementInput(
        prepared: Prepared,
        before: () -> Boolean,
        authorized: () -> Boolean,
        extraPictures: Int = PictureTries.EXTRA,
    ): CompletableFuture<Boolean> {
        val data = prepared.input ?: return done(false)
        if (!data.optBoolean("eligible")) return done(false)
        // B48 Part C: a key is delivered one verified press at a time, not as a tap on its recipient.
        if (prepared.key != null) return keyInput(prepared, before, authorized)
        val tab = prepared.source
        val request = stagedRequest?.takeIf { it.step === prepared }?.lease
        val args = JSONObject().put("ticket", data.getInt("ticket")).put("requestClick", request != null)
        val step = prepared.context.step
        val plan = prepared.point
        // Focused typing is the Type step's own native editor path, on an editor that is already focused.
        val typedText = (step as? DriveStep.Type)?.text ?: (step as? DriveStep.TypeFocused)?.text
        val typing = typedText != null
        if (elementOperation != null) return done(false)
        val documentEpoch = tab.mapper.documentEpoch
        fun clearFence() {
            if (tab.mapper.isReady && tab.mapper.documentEpoch == documentEpoch) tab.mapper.input("clear", args)
        }
        // A request can finish without a click (for example when release capture
        // rejects a document replacement). Retire its exact ticket once its
        // transport closes; the epoch and JS ticket check protect later input.
        request?.transportClosed?.whenComplete { _, _ -> scheduler.dispatch { clearFence() } }
        val operation = ElementOperation {
            prepared.revokeAuditOrigin()
            clearFence()
        }
        elementOperation = operation
        drivingDisplay.reserve(operation, step, held = request != null)
        val pictures = PressPictures(SystemClock::uptimeMillis, extraPictures)
        fun current() = elementOperation === operation && before() && tab.mapper.documentEpoch == documentEpoch
        fun elapsed() = pictures.elapsed()
        fun refuse(reason: String): Boolean {
            android.util.Log.w("B48", "Native input refused: $reason")
            tab.mapper.onProofResult?.invoke("input-dispatch", "$reason/${elapsed()}ms")
            return false
        }
        // Only for a place before the first input. A step on a ref of its own can then be prepared again.
        fun lost(reason: String): Boolean {
            unsent = request == null && plan == null && step !is DriveStep.TypeFocused
            return refuse(if (unsent) "$reason, not sent" else reason)
        }
        fun gestureCurrent(traceRefusal: Boolean = false): Boolean {
            val reason = when {
                !pointStillBound(prepared) -> "stale_screenshot"
                !current() -> "revoked"
                pictures.expired() -> "preflight-expired"
                else -> return true
            }
            if (traceRefusal) refuse(reason)
            return false
        }
        // Detaching the document fails pending mapper requests before their normal proof checks.
        // Preserve unrelated failures. A stale point gets no proof and cannot reach DOWN.
        fun preflight(name: String): CompletableFuture<JSONObject> {
            val reply = tab.mapper.input(name, args)
            if (plan == null) return reply
            return reply.exceptionally { failure ->
                if (elementOperation !== operation || pointStillBound(prepared)) throw failure
                JSONObject()
            }
        }
        fun running() = elementOperation === operation && authorized()
        // The JS viewport can update before Gecko publishes the compositor transform.
        // A page that moves after prepare, as when Gecko zooms to a field it focused, never matches that viewport again.
        var surface = "none"
        fun aligned() = if (toSurface(tab, data) != null) done(true) else poll({ gestureCurrent() }, 2_000L) {
            done(toSurface(tab, data) { surface = it } != null)
        }.thenApply { ready -> ready || gestureCurrent() && lost("surface-moved ($surface)") }
        // B48 Part B: the second staleness check, just before dispatch (the first ran in prepare). It comes before
        // validation, which arms the page's release fence for a few seconds. Nothing has been sent yet, so a picture that
        // only its own proof's time cost may be taken again, with everything checked again first (B66).
        val fresh = if (plan == null) done(true) else pictures.match({ pointStillBound(prepared) && current() }) {
            compareFreshRegion(tab, plan.image, plan.aim, ::current)
        }
        return fresh.thenCompose { matched ->
            if (!matched) {
                refusal = "stale_screenshot"
                done(false)
            } else aligned()
        }.thenCompose { ready ->
            val evidence = prepared.context.mediaDownload
            val uri = prepared.context.destination
            if (ready && gestureCurrent() && evidence != null && uri != null) {
                tab.mapper.mediaDownloadProof(uri).thenApply { it == evidence || refuse("media-proof") }
            } else done(ready)
        }.thenCompose { ready ->
            if (!ready || !gestureCurrent(traceRefusal = true)) done<JSONObject?>(null)
            else preflight("validate").exceptionally { failure ->
                if (current()) lost("no-answer")
                throw failure
            }
        }.thenCompose { response ->
            if (!gestureCurrent(traceRefusal = true) || response == null) return@thenCompose done(false)
            val proof = response.optJSONObject("data") ?: return@thenCompose done(
                if (FrameMaps.proofLost(response.optString("frameRefusal"), response.optString("frameDetail"))) lost("no-validation-proof")
                else refuse("no-validation-proof"))
            val bounds = toSurface(tab, proof) { surface = it } ?: return@thenCompose done(lost("surface-unavailable ($surface)"))
            // A point step taps where it was aimed, which must be inside the element the page resolved there.
            val point = plan?.from ?: PointF(bounds.centerX(), bounds.centerY())
            if (plan != null && !bounds.contains(point.x, point.y)) return@thenCompose done(refuse("point-outside-target"))
            if (proof.optBoolean("already")) return@thenCompose done(true)
            if (step is DriveStep.Select) installChoice(tab, args, proof, ::current)
            val downloads = if (step is DriveStep.Download) {
                val uri = prepared.context.destination ?: return@thenCompose done(false)
                Download(tab.id, uri, ::running, prepared.context.mediaDownload,
                    java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())).also { download = it }
            } else null
            if (typing) editor = tab.session
            agentLoad = tab.session
            fun checkRelease(): CompletableFuture<Boolean> {
                // The validate reply already includes a fresh hit and the durable capture
                // after Gecko has fenced embedded frames. Only a held dispatch adds a wait.
                if (request == null) {
                    return if (proof.optBoolean("durableCapture")) done(true) else done(refuse("no-durable-capture"))
                }
                return request.openDispatch().toCompletableFuture().thenCompose { open ->
                    if (!open || !gestureCurrent(traceRefusal = true)) done(false)
                    else preflight("hit").thenApply { reply ->
                        val live = reply.optJSONObject("data")
                        when {
                            !gestureCurrent(traceRefusal = true) -> false
                            live == null || !live.optBoolean("durableCapture") -> refuse("no-durable-capture")
                            toSurface(tab, live)?.contains(point.x, point.y) != true -> refuse("target-moved")
                            else -> true
                        }
                    }
                }
            }
            val trace = { status: String -> tab.mapper.onProofResult?.invoke("native-tap", status); Unit }
            val gesture = when {
                step is DriveStep.TypeFocused && !proof.optBoolean("focusedEditor") -> {
                    // Typed text never moves focus: the recipient must already be the focused plain editor.
                    refusal = "not_focused"
                    done(false)
                }
                typing && proof.optBoolean("focusedEditor") -> done(view.isFocused && gestureCurrent())
                // A frame can be scaled to fit the outer page. Use the existing
                // native precise-pointer focus path rather than touch adjustment,
                // which can select a neighbour or zoom the frame during release.
                typing && (proof.optBoolean("switchingEditor") || proof.optBoolean("frameInput")) -> checkRelease().thenApply { checked ->
                    checked && gestureCurrent(traceRefusal = true) && view.focusEditorAt(point)
                }
                plan != null && step is DriveStep.PointDrag -> checkRelease().thenCompose { checked ->
                    val end = plan.to
                    if (!checked || end == null || !gestureCurrent(traceRefusal = true)) done(false)
                    else swipe(point, end, 400L, ::current, trace)
                }
                plan != null && step is DriveStep.PointScroll -> checkRelease().thenCompose { checked ->
                    if (!checked || !gestureCurrent(traceRefusal = true)) return@thenCompose done(false)
                    val end = PointInput.scrollEnd(PointInput.ViewPoint(point.x, point.y), step.dx, step.dy, plan.scale)
                    swipe(point, PointF(end.x, end.y), 300L, ::current, trace,
                        PointInput.ViewPoint(step.dx / plan.scale, step.dy / plan.scale))
                }
                else -> checkRelease().thenCompose { checked ->
                    if (!checked || !gestureCurrent(traceRefusal = true)) done(false)
                    // Gecko's browser-owned capture survives document.open() and
                    // checks the live release before any page handler. Do not hold
                    // an Android press across a WebExtension message round trip.
                    else tap(point, ::current,
                        { toSurface(tab, proof)?.contains(point.x, point.y) == true },
                        { status -> tab.mapper.onProofResult?.invoke("native-tap", status) },
                        // B48: a point tap is released 60 ms after the press (specs/B48.md Part B).
                        releaseAfter = if (plan != null) 60L else 24L)
                }
            }
            gesture.thenCompose { ready ->
                if (!ready) return@thenCompose done(false)
                // The input reached the page. Only now may the Owner's ripple and key label appear (Part F).
                if (plan != null) runCatching { onTrustedDispatch?.invoke(step, plan.image) }
                // A drag and a scroll end at their release: there is no click effect to wait for.
                if (plan != null && step !is DriveStep.PointTap) return@thenCompose done(true)
                if (plan != null && step is DriveStep.PointTap && step.count == 2) {
                    return@thenCompose secondTap(prepared, point, plan, authorized, before)
                }
                if (request != null) return@thenCompose done(true)
                if (downloads != null) return@thenCompose awaitDownload(downloads)
                val committed = if (typing) type(tab, args, checkNotNull(typedText), ::current) else done(true)
                committed.thenCompose { typed ->
                    if (!typed) done(false)
                    else {
                        if (step is DriveStep.TypeFocused) runCatching { onTrustedDispatch?.invoke(step, null) }
                        poll(::running) {
                        if (tab.navigation != prepared.revision) {
                            return@poll done((step is DriveStep.Click || step is DriveStep.PointTap) && tab.loaded)
                        }
                        val effectArgs = if (step is DriveStep.Type || step is DriveStep.TypeFocused) JSONObject()
                            .put("ticket", args.getInt("ticket")).put("text", typedText) else args
                        tab.mapper.input("effect", effectArgs).handle { observed, _ ->
                            observed?.optJSONObject("data")?.optBoolean("effective") == true
                        }
                        }
                    }
                }
            }
        }.whenComplete { applied, failure ->
            // A failed gesture, download, or navigation can finish without an
            // effect reply from the source document. Its old display proof is
            // insufficient after page handlers have run.
            if (applied != true || failure != null || step is DriveStep.Download || tab.navigation != prepared.revision) {
                prepared.revokeAuditOrigin()
            }
            if (elementOperation === operation) {
                if (request == null || applied != true || failure != null) clearFence()
                clearNativeInput()
            }
        }
    }

    private fun type(
        tab: Tab,
        args: JSONObject,
        text: String,
        authorized: () -> Boolean,
    ): CompletableFuture<Boolean> {
        var revoked = false
        var sensitivityRefused = false
        val ticket = args.getInt("ticket")
        val documentEpoch = tab.mapper.documentEpoch
        val revocation = tab.mapper.onEditorInvalidated(ticket) { revoked = true }
        val editorArgs = JSONObject().put("ticket", ticket).put("traceEditor", true)
        // The page fence expires before this poll. Preserve the last concrete
        // stage as well as any later revocation. Never log data from the editor.
        var readiness = "unavailable"
        var revocationStage: String? = null
        fun canInspect() = authorized() && view.isFocused && view.session === tab.session
        fun canCommit() = !revoked && !sensitivityRefused && canInspect()
        return poll(::canCommit, 4_000L) {
            tab.mapper.input("editor", editorArgs).thenApply {
                if (it.opt("data") == "sensitive") sensitivityRefused = true
                val data = it.optJSONObject("data")
                if (data?.optBoolean("focused") == true) {
                    val refusal = nativeEditorRefusal() ?: return@thenApply true
                    readiness = refusal
                }
                when (val waiting = data?.optString("waiting").orEmpty()) {
                    "pointer", "release", "settling", "focus" -> readiness = waiting
                    "revoked", "deadline", "capture", "boundary" -> revocationStage = waiting
                }
                false
            }
        }.thenCompose { ready ->
            if (!ready) android.util.Log.w("B48", "Editor not ready at $readiness, fence ${revocationStage ?: "active"}")
            if (sensitivityRefused) throw SensitiveEditorRefusal()
            if (!canInspect()) return@thenCompose done(false)
            val proof = NativeEditorProof(ticket, documentEpoch)
            val challenge = JSONObject().put("ticket", ticket).put("nonce", proof.nonce)
            // No text is sent until this native challenge is echoed by the exact
            // editor's live capture boundary. A transport failure is no proof.
            tab.mapper.input("prove", challenge).handle { reply, failure ->
                if (failure != null) {
                    if (canInspect()) throw SensitiveEditorRefusal()
                    null
                } else reply
            }.thenCompose dispatch@ { reply ->
                if (reply == null) return@dispatch done(false)
                // A live guard can report a normal focus/value/selection change.
                if (reply.opt("data") == false) return@dispatch done(false)
                val echo = reply.optJSONObject("data")
                if (!proof.consume(echo?.opt("ticket"), echo?.opt("nonce"), tab.mapper.documentEpoch)) {
                    throw SensitiveEditorRefusal()
                }
                if (!ready || !canCommit() || nativeEditorRefusal() != null) {
                    android.util.Log.w("B48", "Native editor not ready for dispatch")
                    return@dispatch done(false)
                }
                // The one-use proof is checked again inside Gecko's synchronous
                // editor transaction, including after page beforeinput handlers.
                tab.mapper.input("commit", JSONObject().put("ticket", ticket).put("nonce", proof.nonce).put("text", text))
                    .thenApply {
                        if (it.opt("data") == "sensitive") throw SensitiveEditorRefusal()
                        it.opt("data") == true
                    }
            }
        }.whenComplete { _, _ -> revocation.close() }
    }

    private fun nativeEditorRefusal(): String? {
        val info = EditorInfo()
        if (view.onCreateInputConnection(info) == null) return "connection"
        val type = info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
        return when {
            type != InputType.TYPE_CLASS_TEXT -> "kind"
            info.initialSelStart < 0 || info.initialSelEnd < 0 -> "selection"
            else -> null
        }
    }

    private fun tap(
        point: PointF,
        authorized: () -> Boolean,
        positionValid: () -> Boolean,
        trace: (String) -> Unit,
        releaseAfter: Long = 24L,
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        if (view.session == null) {
            trace("no-session")
            return done(false)
        }
        val gesture = Touch(point, SystemClock.uptimeMillis())
        touch = gesture
        val pressed = try {
            view.touch(gesture.downAt, MotionEvent.ACTION_DOWN, point)
        } catch (failure: RuntimeException) {
            touch = null
            trace("down-failed")
            throw failure
        }
        if (!pressed) {
            touch = null
            trace("down-not-delivered")
            return done(false)
        }
        fun release(ready: Boolean) {
            if (touch !== gesture) {
                trace("revoked-before-release")
                result.complete(false)
            } else {
                touch = null
                val applied = try {
                    // Stay below Gecko's 500 ms long-press threshold without its
                    // thread-sensitive APZ toggle. A delayed callback only cancels.
                    val age = SystemClock.uptimeMillis() - gesture.downAt
                    val reason = try {
                        when {
                            !ready -> "cancelled"
                            age >= 350 -> "press-expired"
                            !authorized() -> "revoked"
                            !positionValid() -> "moved"
                            else -> "release"
                        }
                    } catch (_: RuntimeException) { "unavailable" }
                    val allowed = reason == "release"
                    val delivered = view.touch(gesture.downAt,
                        if (allowed) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, point)
                    trace("$reason/${age}ms/${if (delivered) "delivered" else "detached"}")
                    allowed && delivered
                } catch (failure: RuntimeException) {
                    result.completeExceptionally(failure)
                    return
                }
                result.complete(applied)
            }
        }
        scheduler.after(releaseAfter) { release(true) }
        val deadline = scheduler.after(350) { if (touch === gesture) release(false) }
        return result.whenComplete { _, _ -> deadline.close() }
    }

    /** A native touch drag: down, [PointInput.dragPath] moves spread over [durationMs], then up (or cancel). */
    private fun swipe(
        from: PointF, to: PointF, durationMs: Long, authorized: () -> Boolean, trace: (String) -> Unit,
        scroll: PointInput.ViewPoint? = null,
    ): CompletableFuture<Boolean> {
        val result = CompletableFuture<Boolean>()
        if (view.session == null) {
            trace("no-session")
            return done(false)
        }
        val start = PointInput.ViewPoint(from.x, from.y)
        val end = PointInput.ViewPoint(to.x, to.y)
        val path = if (scroll == null) PointInput.dragPath(start, end) else {
            if (view.width <= 0 || view.height <= 0) return done(false)
            PointInput.scrollPath(start, end, scroll.x, scroll.y, view.width, view.height)
        }
        val gesture = Touch(from, SystemClock.uptimeMillis())
        var index = 0
        // The scroll samples have their own timestamps. Authorization and
        // cancellation still run on the actual UI turn, even if it was late.
        fun touchAtSample(action: Int, point: PointF): Boolean {
            if (scroll == null || action == MotionEvent.ACTION_CANCEL) return view.touch(gesture.downAt, action, point)
            val eventTime = PointInput.scrollEventTime(gesture.downAt, durationMs, path.size, index, SystemClock.uptimeMillis())
            return view.touch(gesture.downAt, action, point, eventTime)
        }
        touch = gesture
        val pressed = try {
            touchAtSample(MotionEvent.ACTION_DOWN, from)
        } catch (failure: RuntimeException) {
            touch = null
            trace("down-failed")
            throw failure
        }
        if (!pressed) {
            touch = null
            trace("down-not-delivered")
            return done(false)
        }
        fun nextDelay() = if (scroll == null) (durationMs / path.size).coerceAtLeast(1L)
            else PointInput.moveDelay(durationMs, path.size, index, SystemClock.uptimeMillis() - gesture.downAt)
        fun release(allowed: Boolean) {
            if (touch !== gesture) {
                trace("revoked-before-release")
                result.complete(false)
                return
            }
            touch = null
            val last = path.last()
            val delivered = try {
                touchAtSample(if (allowed) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL, PointF(last.x, last.y))
            } catch (failure: RuntimeException) {
                result.completeExceptionally(failure)
                return
            }
            trace("${if (allowed) "release" else "cancelled"}/${if (delivered) "delivered" else "detached"}")
            result.complete(allowed && delivered)
        }
        fun move() {
            if (touch !== gesture) {
                result.complete(false)
                return
            }
            if (!authorized()) {
                release(false)
                return
            }
            if (index == path.size) {
                release(true)
                return
            }
            val position = path[index++]
            val moved = try {
                touchAtSample(MotionEvent.ACTION_MOVE, PointF(position.x, position.y))
            } catch (failure: RuntimeException) {
                touch = null
                result.completeExceptionally(failure)
                return
            }
            if (!moved) release(false)
            else if (index == path.size) release(authorized())
            else scheduler.after(nextDelay()) { move() }
        }
        scheduler.after(nextDelay()) { move() }
        return result
    }

    /**
     * The second tap of a double tap, 120 ms after the first. The first tap's click ended its release fence, so the
     * second is a full new preparation of the same point: it must resolve to the same element of the same document
     * and frame, unchanged, in the same region of the same screenshot, and never to a form submit or anything
     * private. The runner's policy answers for the new target as well, now and until its input is sent.
     */
    private fun secondTap(
        prepared: Prepared, point: PointF, plan: PointPlan, authorized: () -> Boolean, before: () -> Boolean,
    ): CompletableFuture<Boolean> {
        val first = prepared.context.target ?: return done(false)
        val step = prepared.context.step as? DriveStep.PointTap ?: return done(false)
        if (first.formMethod != null || first.sensitive) return done(false)
        val single = step.copy(count = 1)
        val pause = CompletableFuture<Boolean>()
        scheduler.after(120) { pause.complete(true) }
        return pause.thenCompose<PreparedBrowserStep?> {
            if (!before() || !authorized()) return@thenCompose done<PreparedBrowserStep?>(null)
            val tab = prepared.source
            // The first tap has been sent, so a lost picture ends the step (B66).
            preparePoint(single, tab, prepared.context.page, tabs[prepared.originalActive] ?: tab, extraPictures = 0)
        }.thenCompose { next ->
            val again = next as? Prepared
            val target = again?.context?.target
            if (again == null || target == null || !first.isSameTapTarget(target) ||
                again.revision != prepared.revision || again.documentEpoch != prepared.documentEpoch ||
                again.boundaryEpoch != prepared.boundaryEpoch || again.tabVersion != prepared.tabVersion ||
                target.formMethod != null || target.sensitive) return@thenCompose done(false)
            fun allowed() = authorized() && prepared.repeats(again.context)
            if (!allowed()) return@thenCompose done(false)
            // The first tap's operation is finished: release its hold before the second takes the seat.
            clearNativeInput()
            elementInput(again, { before() && allowed() }, ::allowed, extraPictures = 0)
        }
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
        historyOffset: Int? = null,
        start: () -> Unit,
    ): CompletableFuture<Boolean> {
        val revision = tab.navigation
        val location = tab.location
        val historyIndex = tab.history?.currentIndex
        val expectedIndex = historyOffset?.let { (historyIndex ?: return done(false)) + it }
        var flushRequested = false
        agentLoad = tab.session
        start()
        return poll(authorized, 10_000L) {
            val movedInDocument = target != null && tab.uri == target &&
                (tab.location != location || tab.history?.currentIndex != historyIndex)
            if (tab.loading || !tab.loaded || tab.navigation == revision && !movedInDocument) return@poll done(false)
            val current = tab.uri ?: return@poll done(false)
            val settled = tab.historyTarget(0) == current && (expectedIndex == null || tab.history?.currentIndex == expectedIndex)
            // Gecko reports page stop before the session-store timer publishes the new history
            // index. Flush once so the next Back or Forward sees the actual neighboring entry.
            if (!settled && !flushRequested) {
                flushRequested = true
                tab.session.flushSessionState()
            }
            done(settled)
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

    /** Pending owner approvals/transport must be disclosed before a native profile change. */
    fun hasPendingRequests(): Boolean =
        stagedRequest != null || requestTransports.isNotEmpty() || download != null

    override fun hasDownloadProgress(): Boolean = download?.let {
        it.authorized() && (it.received || it.checking && !it.finished && downloadActive(it))
    } == true

    private fun downloadActive(download: Download): Boolean {
        val timeout = if (download.checking || download.media != null) 12_000L else 8_000L
        return SystemClock.elapsedRealtime() - download.activityAt.get() < timeout
    }

    private fun awaitDownload(pending: Download): CompletableFuture<Boolean> {
        if (!pending.checking && pending.media == null) pending.activityAt.set(SystemClock.elapsedRealtime())
        val result = CompletableFuture<Boolean>()
        fun check() {
            when {
                download !== pending || !pending.authorized() -> result.complete(false)
                pending.finished -> result.complete(pending.received)
                !downloadActive(pending) -> result.complete(false)
                else -> scheduler.after(100) { check() }
            }
        }
        check()
        return result
    }

    override fun openRefusal(step: DriveStep.OpenTab): String? {
        val registry = taskTabs ?: return null
        return registry.openRefusal(step.sourceKind, step.openerRef, step.openerVersion)
            ?: if (step.openerRef != null && tabs[step.openerRef] == null) "missing_opener" else null
    }

    private fun createTab(id: String, chat: Boolean, opener: Tab? = null, nativePopup: Boolean = opener != null,
                          deferSelection: Boolean = false): Tab {
        check(Looper.myLooper() == Looper.getMainLooper() && !closed && tabs.size < StepRunner.MAX_TABS)
        check(id == "t${++tabSequence}")
        val registry = taskTabs
        val identity = registry?.let {
            checkNotNull(it.open(id, if (opener == null) org.lemma.browser.agent.tabs.DriveOpenSource.STANDALONE
                else if (nativePopup) org.lemma.browser.agent.tabs.DriveOpenSource.POPUP else org.lemma.browser.agent.tabs.DriveOpenSource.LINK,
                opener?.id, opener?.id?.let(it::identity)?.binding?.tabVersion))
        }
        val tab = attachTab(id, chat, opener, identity, nativePopup)
        tabs[id] = tab
        if (!deferSelection) select(tab)
        return tab
    }

    private fun attachTab(id: String, chat: Boolean, opener: Tab?, identity: DriveTabIdentity?,
                          nativePopup: Boolean): Tab {
        val personal = identity?.binding?.profile == DriveTabProfile.PERSONAL
        // Ordinary Personal pages use a named context too. An unnamed session on
        // the same runtime would have a separate cookie jar.
        val session = if (personal) BrowserRuntime.newPersonalDriveSession(view.context, runtime)
        else GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true)
            .contextId(identity?.contextId ?: profile).build())
        val chrome = BrowserRuntime.personalChrome(session)
        lateinit var tab: Tab
        val mapper = PageMapper(session, extension, allowsUri) { tab.uri }
        mapper.secureFillEnabled = secureFillEnabled
        tab = Tab(id, chat, session, mapper, opener)
        if (personal) mapper.restrictPersonalReads { personalScope(tab) }
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { chrome?.onCanGoBack(session, canGoBack) }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) { chrome?.onCanGoForward(session, canGoForward) }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (tab.id == activeId) seatEpoch++
                chrome?.onLocationChange(session, url, perms, hasUserGesture)
                val previous = tab.uri
                tab.mapper.releaseSnapshot()
                tab.location++
                tab.uri = parseUri(url)
                if (previous != tab.uri && !tab.loading) replaceTaskDocument(tab, agentLoad === session)
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> =
                GeckoResult.fromValue(if (!closed && tabs[id] === tab && parseUri(request.uri)?.let(allowsUri) == true) {
                    AllowOrDeny.ALLOW
                } else AllowOrDeny.DENY)

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (!allowOwnedPopups) return null
                val openerBinding = taskTabs?.identity(tab.id)?.binding
                return popups.handOff(session) {
                    if ((taskTabs != null && openerBinding != taskTabs?.identity(tab.id)?.binding) || !isAvailable() || tabs[activeId] !== tab || tabs.size >= StepRunner.MAX_TABS ||
                        mode !in setOf(DriveMode.YOUR_TURN, DriveMode.YOU_ARE_DRIVING) || requestTransports.isNotEmpty() ||
                        parseUri(uri)?.let(allowsUri) != true
                    ) null else createTab("t${tabSequence + 1}", false, tab).session
                }
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                stagedRequest?.takeIf { it.step.source === tab }?.let { request ->
                    request.lease.sourceNavigationStarted(url, request.step.auditOrigin.takeIf { agentLoad === session })
                }
                if (tab.id == activeId) seatEpoch++
                chrome?.onPageStart(session, url)
                setTitle(tab, null)
                tab.navigation++
                tab.loading = true
                tab.loaded = false
                tab.mapper.invalidateDocument()
                replaceTaskDocument(tab, agentLoad === session)
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                tab.loading = false
                tab.loaded = success
                if (agentLoad === session) agentLoad = null
            }
        }
        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                tab.scrollX = scrollX
                tab.scrollY = scrollY
            }
        }
        session.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onHistoryStateChange(session: GeckoSession, historyList: GeckoSession.HistoryDelegate.HistoryList) {
                tab.history = historyList
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                chrome?.onTitleChange(session, title)
                setTitle(tab, title)
            }

            override fun onCloseRequest(session: GeckoSession) {
                val parent = tab.opener ?: return
                if (tabs[id] !== tab || tabs.size == 1) return
                val ended = activeId == id && mode in setOf(DriveMode.DRIVING, DriveMode.WAITING_FOR_YOU)
                val old = taskTabBinding(id)
                val address = tab.uri?.takeIf { tab.loaded && !tab.loading }
                if (activeId == id) select(parent.takeIf { tabs[it.id] === it } ?: tabs.values.first { it !== tab })
                closeTab(tab)
                if (ended) tabEnded(TabEnd.CLOSED, address, parent, old)
            }

            private fun processLost() {
                val ended = tabs[id] === tab && activeId == id && mode in setOf(DriveMode.DRIVING, DriveMode.WAITING_FOR_YOU)
                val old = taskTabBinding(id)
                val address = tab.uri?.takeIf { tab.loaded && !tab.loading }
                setTitle(tab, null)
                tab.mapper.invalidateDocument()
                replaceTaskDocument(tab, false)
                if (ended) tabEnded(TabEnd.PROCESS_LOST, address, tab, old)
            }

            override fun onCrash(session: GeckoSession) = processLost()
            override fun onKill(session: GeckoSession) = processLost()

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val pending = download
                val body = response.body ?: return
                if (pending?.tabId != id || pending.received || pending.checking ||
                    parseUri(response.uri) != pending.uri || !pending.authorized()
                ) {
                    runCatching { body.close() }
                    return
                }
                pending.checking = true
                pending.body = body
                pending.activityAt.set(SystemClock.elapsedRealtime())
                downloadChecks.execute {
                    val checked = screenMediaDownload(body, pending.uri, response.headers["Content-Type"],
                        pending.media != null, view.context.cacheDir) {
                        pending.activityAt.set(SystemClock.elapsedRealtime())
                        !pending.cancelled.get()
                    }
                    scheduler.dispatch {
                        pending.body = null
                        pending.finished = true
                        if (checked == null) return@dispatch
                        val screened = WebResponse.Builder(response.uri).statusCode(response.statusCode)
                            .apply { response.headers.forEach { (key, value) -> header(key, value) } }.body(checked).build()
                        if (download === pending && pending.authorized() &&
                            runCatching { receiveDownload(screened) }.getOrDefault(false)
                        ) pending.received = true
                        else runCatching { checked.close() }
                    }
                }
            }
        }
        val defaultInput = session.textInput.delegate
        session.textInput.setDelegate(object : GeckoSession.TextInputDelegate by defaultInput {
            override fun showSoftInput(session: GeckoSession) {
                // A page focus transfer can ask for the IME after its native edit has finished.
                if (view.ownerKeyboardAllowed && editor !== session) defaultInput.showSoftInput(session)
            }
        })
        onTabSession(id, session)
        if (!nativePopup) session.open(runtime)
        return tab
    }

    private fun replaceTaskDocument(tab: Tab, intentional: Boolean) {
        val registry = taskTabs ?: return
        if (tabs[tab.id] !== tab) return
        registry.replace(tab.id)
        if (activeId == tab.id) observationRetired?.invoke()
        onFileDocumentRetired?.invoke(tab.id)
        screenshotStore.clear()
        if (!intentional) {
            requestTransports.filterValues { it === tab }.keys.toList().forEach { runCatching { it.cancel() } }
        }
        if (activeId == tab.id) tabBoundary(!intentional)
    }

    private fun select(tab: Tab, intentional: Boolean = false) {
        val previous = tabs[activeId]
        if (previous !== tab && taskTabs != null) {
            taskTabs?.select(tab.id)
            observationRetired?.invoke()
            screenshotStore.clear()
            previous?.let { old ->
                requestTransports.filterValues { it === old }.keys.toList().forEach { runCatching { it.cancel() } }
            }
            clearFormCrop()
            stagedRequest = null
            elementOperation?.cancel?.invoke()
            clearNativeInput()
        }
        if (view.session !== tab.session) {
            view.releaseSession()
            view.setSession(tab.session)
        }
        if (activeId != tab.id) seatEpoch++
        activeId = tab.id
        if (previous != null && previous !== tab && taskTabs != null) tabBoundary(!intentional)
    }

    private fun closeTab(tab: Tab) {
        BrowserRuntime.discardPersonalDriveSession(tab.session)
        onFileDocumentRetired?.invoke(tab.id)
        tabs.remove(tab.id)
        setTitle(tab, null)
        if (activeId == tab.id) observationRetired?.invoke()
        val registry = taskTabs
        registry?.retire(tab.id)
        requestTransports.filterValues { it === tab }.keys.forEach { lease -> runCatching { lease.cancel() } }
        tab.mapper.closeAfterSecureDelivery {
            popups.close(tab.session) {
                registry?.closed(tab.id)?.let { context -> runtime.storageController.clearDataForSessionContext(context) }
            }
        }
    }

    private fun discardOpening(pending: Opening) {
        if (tabs[pending.tab.id] !== pending.tab) return
        if (activeId == pending.tab.id && !closed) select(pending.previous, intentional = true)
        closeTab(pending.tab)
    }

    private fun clearFormCrop() {
        formCrop?.bitmap?.recycle()
        formCrop = null
    }

    override fun cancelInput() {
        waiting?.complete(false)
        waiting = null
        clearFormCrop()
        stagedRequest = null
        pictureOwner = null
        requestTransports.keys.toList().forEach { lease -> runCatching { lease.cancel() } }
        val load = agentLoad
        agentLoad = null
        val pending = opening
        opening = null
        elementOperation?.cancel?.invoke()
        clearNativeInput()
        load?.takeIf { it.isOpen }?.stop()
        if (pending != null) discardOpening(pending)
    }

    private fun clearNativeInput() {
        elementOperation?.let(drivingDisplay::release)
        elementOperation = null
        val gesture = touch
        touch = null
        if (gesture != null) {
            view.touch(gesture.downAt, MotionEvent.ACTION_CANCEL, gesture.point)
        }
        choiceCleanup?.invoke()
        choiceCleanup = null
        editor = null
        download?.let { pending ->
            pending.cancelled.set(true)
            pending.body?.let { stream -> CompletableFuture.runAsync { runCatching { stream.close() } } }
        }
        download = null
    }

    override fun close() {
        if (closed) return
        closed = true
        dropTitles()
        observationRetired?.invoke()
        personalAccess?.stop()
        screenshotStore.close()
        cancelInput()
        downloadChecks.shutdownNow()
        view.releaseSession()
        val closing = tabs.values.toList()
        closing.forEach { tab ->
            if (taskTabs?.identity(tab.id)?.binding?.profile == DriveTabProfile.PERSONAL && handoffPersonal != null) {
                // Retire every Drive delegate and mapping before the ordinary Personal browser receives it.
                tabs.remove(tab.id)
                taskTabs?.retire(tab.id)
                taskTabs?.closed(tab.id)
                tab.mapper.closeAfterSecureDelivery {
                    // The runtime replaces the three live document observers directly.
                    // Toggling progress off and on would synthesize a blank page start.
                    tab.session.historyDelegate = null
                    tab.session.scrollDelegate = null
                    tab.session.promptDelegate = null
                    tab.session.permissionDelegate = null
                    tab.session.mediaSessionDelegate = null
                    if (!BrowserRuntime.releasePersonalDriveSession(tab.session)) {
                        if (BrowserRuntime.discardPersonalDriveSession(tab.session)) popups.close(tab.session)
                        return@closeAfterSecureDelivery
                    }
                    try {
                        handoffPersonal.invoke(tab.id, tab.session, tab.uri)
                    } catch (_: RuntimeException) {
                        // The callback may already have transferred the live page to its new owner.
                        if (BrowserRuntime.discardPersonalDriveSession(tab.session)) popups.close(tab.session)
                    }
                }
            } else closeTab(tab)
        }
        taskTabs?.contexts()?.forEach { context -> runtime.storageController.clearDataForSessionContext(context) }
        activeId = null
    }

    private fun toSurface(tab: Tab, proof: JSONObject, refused: (String) -> Unit = {}): RectF? {
        fun refuse(reason: String): RectF? {
            refused(reason)
            tab.mapper.onProofResult?.invoke("input-surface", reason)
            return null
        }
        val expected = proof.optJSONObject("view") ?: return null
        val rect = readRect(proof) ?: return null
        val client = RectF()
        tab.session.getClientBounds(client)
        val width = expected.getDouble("width")
        val height = expected.getDouble("height")
        val local = RectF(rect.left, rect.top, rect.right, rect.bottom)
        if (!width.isFinite() || !height.isFinite() ||
            !RectF(0f, 0f, width.toFloat(), height.toFloat()).contains(local)) return refuse("outside-viewport")
        val transform = Matrix()
        val clientOrigin = floatArrayOf(0f, 0f)
        val pageOrigin = floatArrayOf(expected.getDouble("pageLeft").toFloat(), expected.getDouble("pageTop").toFloat())
        tab.session.getPageToSurfaceMatrix(transform)
        transform.mapPoints(pageOrigin)
        tab.session.getClientToSurfaceMatrix(transform)
        transform.mapPoints(clientOrigin)
        if (abs(pageOrigin[0] - clientOrigin[0]) > 1 || abs(pageOrigin[1] - clientOrigin[1]) > 1) return refuse("scroll")
        if (!client.contains(local) || abs(client.width() - width) > 1 || abs(client.height() - height) > 1) {
            val zoom = expected.optDouble("pixelsPerCssPixel")
            val scale = floatArrayOf(1f, 1f)
            transform.mapVectors(scale)
            val sameScale = zoom.isFinite() && zoom > 0 && scale.all { it.isFinite() && it > 0 } &&
                abs(scale[0] - zoom) * minOf(client.width().toDouble(), width) <= 1 &&
                abs(scale[1] - zoom) * minOf(client.height().toDouble(), height) <= 1
            if (!client.contains(local) || !sameScale) {
                // The Java matrix is cached at the last compositor scroll. A new page can
                // have a different initial zoom without generating a scroll. Gecko's
                // window actor projects the live target and viewport into widget pixels.
                val widget = proof.optJSONObject("widget") ?: return refuse("no-widget")
                val viewport = readRect(widget, "view") ?: return refuse("widget-viewport")
                val projected = readRect(widget) ?: return refuse("widget-target")
                val surface = Rect().also(tab.session::getSurfaceBounds)
                val visible = Rect()
                val bounds = RectF(projected.left, projected.top, projected.right, projected.bottom)
                if (surface.isEmpty || abs(viewport.left - surface.left) > 1 || abs(viewport.top - surface.top) > 1 ||
                    abs(viewport.right - surface.right) > 1 || !RectF(surface).contains(bounds) ||
                    !RectF(viewport.left, viewport.top, viewport.right, viewport.bottom).contains(bounds) ||
                    !view.getLocalVisibleRect(visible) || !RectF(visible).contains(bounds)) {
                    tab.mapper.onProofResult?.invoke("widget-viewport", "${viewport.left},${viewport.top},${viewport.right},${viewport.bottom}/$surface")
                    return refuse("widget-surface")
                }
                return bounds
            }
        }
        transform.mapRect(local)
        val visible = Rect()
        if (!view.getLocalVisibleRect(visible) || !RectF(visible).contains(local)) return refuse("outside-surface")
        return local
    }

    private fun readRect(data: JSONObject, field: String = "rect"): TargetRect? {
        val array = data.optJSONArray(field) ?: return null
        if (array.length() != 4) return null
        val points = FloatArray(4) { array.optDouble(it).toFloat() }
        if (points.any { !it.isFinite() } || points[0] >= points[2] || points[1] >= points[3]) return null
        return TargetRect(points[0], points[1], points[2], points[3])
    }

    private fun providerFrame(data: JSONObject): String? {
        val ancestors = data.optJSONArray("frameAncestors")
        val origins = List(minOf(ancestors?.length() ?: 0, 3)) { ancestors?.opt(it) as? String }
        return (origins + (data.opt("frameOrigin") as? String))
            .filterNotNull().firstOrNull { ProviderOrigins.kind(it) != null }
    }

    private fun parseTarget(ref: ElementRef, data: JSONObject): StepTarget? {
        val form = data.optJSONObject("form")
        val fields = form?.optJSONArray("fields")
        // B48 Part E: a target the page-map bridge routed into a cross-origin frame carries the origin the browser
        // itself holds for that frame. The site list, provider and hand-off rules judge it; a frame target with no
        // such origin is never a target.
        val frameInput = data.optBoolean("frameInput")
        val frameOrigin = (data.opt("frameOrigin") as? String)?.takeIf { it.isNotEmpty() }
        if (frameInput && frameOrigin == null) return null
        val frameReceiver = if (frameInput) {
            val id = FrameReceiver.childId(data.opt("frameId")) ?: return null
            val document = data.opt("frameDocument") as? String ?: return null
            if (runCatching { java.util.UUID.fromString(document).toString() }.getOrNull() != document) return null
            FrameReceiver(id, document)
        } else null
        val ancestors = data.optJSONArray("frameAncestors")
        if (data.has("frameAncestors") && (!frameInput || ancestors == null || ancestors.length() !in 1..3)) return null
        val frameAncestors = List(ancestors?.length() ?: 0) { index ->
            val origin = ancestors?.opt(index) as? String ?: return null
            val address = parseUri(origin) ?: return null
            if (address.scheme + "://" + address.rawAuthority != origin || address.rawUserInfo != null) return null
            origin
        }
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
            displaySourceOrigin = parseUri(data.opt("displaySource") as? String)?.screenedDriveOrigin(),
            frameOrigin = frameOrigin,
            frameAncestors = frameAncestors,
            frameReceiver = frameReceiver,
            reached = data.optJSONObject("reached")?.let {
                StepControl(it.optString("role"), it.optString("name"), parseUnproved(it))
            },
            unproved = parseUnproved(data),
        )
    }

    private fun parseUnproved(control: JSONObject): UnprovedNames? {
        if (!control.has("unproved")) return null
        val names = control.optJSONArray("unproved") ?: return UnprovedNames(emptyList(), cleared = false)
        val screened = List(names.length()) { names.opt(it) as? String }
        return UnprovedNames(screened.filterNotNull(), cleared = null !in screened)
    }

    private fun parseUri(value: String?): URI? =
        value?.let { runCatching { URI(it) }.getOrNull() }?.takeIf(URI::isWebUri)

    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.annotation.TargetApi
import android.app.Activity
import android.app.Dialog
import android.app.Application
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.lemma.browser.agent.watch.ViewPageState
import org.lemma.browser.shell.answerSlot
import org.lemma.browser.agent.watch.ViewStepWire
import org.lemma.browser.agent.watch.ViewStepDecode
import org.lemma.browser.agent.watch.ViewStep
import org.lemma.browser.shell.marks.GuideWindow
import org.lemma.browser.shell.marks.PenDocument
import org.lemma.browser.agent.watch.ViewRefusal
import org.lemma.browser.agent.watch.ViewSessionMode
import org.lemma.browser.agent.watch.WatchAction
import org.lemma.browser.rules.RuleDefaults
import org.lemma.browser.rules.RuleEngine
import org.lemma.browser.shell.ManualTabView
import org.lemma.browser.shell.MenuAskIntent
import org.lemma.browser.shell.MenuAskRequest
import org.lemma.browser.shell.MenuContext
import org.lemma.browser.shell.MenuIds
import org.lemma.browser.shell.MenuQuote
import org.lemma.browser.shell.MenuTarget
import org.lemma.browser.shell.PersonalTabStore
import org.lemma.browser.shell.PrivateCompanionService
import org.lemma.browser.shell.R
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.displayName
import org.lemma.browser.approvals.look.lineLarge
import org.lemma.browser.shell.ask.AskProvider
import org.lemma.browser.shell.ask.AskSayAnswer
import org.lemma.browser.shell.ask.AskSource
import org.lemma.browser.shell.ask.CompanionEntry
import org.lemma.browser.shell.ask.PinnedAnswers
import org.lemma.browser.shell.ask.companionEntry
import org.lemma.browser.shell.chrome.V12AlertBuilder
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.newtab.LineTaskSource
import org.lemma.browser.shell.newtab.lineTask
import org.lemma.browser.shell.companion.drive.DriveTaskPane
import org.lemma.browser.shell.companion.drive.DriveTaskRef
import org.lemma.browser.shell.companion.drive.DriveTaskSetup
import org.lemma.browser.shell.companion.drive.SetupPicker
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.omnibox.OmniboxOverlay
import org.lemma.browser.shell.personal
import org.lemma.browser.agent.CompanionRect
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * The owner-facing B34 surface. The existing tab view still owns navigation and B30 menus.
 * Only the personal browser factory can install Companion controls.
 */
class CompanionBrowser private constructor(
    private val activity: Activity,
    val browser: ManualTabView,
    private val host: CompanionHost,
    private val ownsBrowser: Boolean,
) : FrameLayout(activity), AutoCloseable {
    private data class Session(val bridge: CompanionGecko, var tab: CompanionTab? = null)
    private data class AlternateRead(val origin: CompanionTab, val target: String)

    private val handler = Handler(Looper.getMainLooper())
    private val main = Executor { handler.post(it) }
    private val io = Executors.newSingleThreadExecutor()
    private val ruleEngine = RuleEngine(RuleDefaults.bundled())
    private val access = CompanionAccess(ruleEngine::requestable, host.askOffForSite)
    private val v12Look get() = BrowserChromePreferences(activity).v12Look
    private val lineLook get() = BrowserChromePreferences(activity).lineLook
    private val composerV12 get() = v12Look
    private var whoSheet: org.lemma.browser.approvals.look.LineSheet? = null
    private val openAssistant: () -> Unit = { tapAssistant() }
    private val pins = PinnedAnswers(activity.applicationContext)
    private val handOffs = CompanionHandOffStore(activity.applicationContext)
    private val pinningHandOffs = mutableSetOf<PendingHandOff>()
    private val sessions = mutableMapOf<GeckoSession, Session>()
    private val threads = mutableMapOf<String, CompanionThread>()
    private val localDrafts = CompanionDrafts(host.transport?.let { CompanionSender(it, main, Instant::now) })
    private val video = host.videoFiles?.let { VideoFiles() }
    private val videoRegistration: AutoCloseable?
    private val markQuestion = MarkQuestion<CompanionSay>(android.os.SystemClock::elapsedRealtime)
    private val markTimeout = Runnable { if (!closed && expanded) refreshMessages() }
    private var groupSend: GroupSend? = null
    private var penWindow: GuideWindow? = null
    private val reminders = java.util.IdentityHashMap<CompanionSay, Unit>()
    private val replySender = host.transport?.let { CompanionSender(it, main, Instant::now) }
    private val chips get() = localDrafts.chips
    // Display-only names, never part of a capture or the wire payload.
    private val chipNames = mutableMapOf<CompanionChip, String>()
    private var groupSelection: String? = null
    private var groupsByTab: Map<String, String> = emptyMap()
    private var tab: CompanionTab? = null
    private var gecko: GeckoView? = null
    private var pageMarks: CompanionPageMarks? = null
    private var drawingFromPanel = false
    private val marksRail = browser.findViewById<LinearLayout>(R.id.b35_marks_rail) ?: LinearLayout(activity)
    private var selection: Pair<CompanionTab, CaptureDraft>? = null
    private var wordsBounds: android.graphics.RectF? = null
    private var overlay: View? = null
    private var chooser: Dialog? = null
    private val driveHost get() = host.driveTasks?.takeIf { it.enabled && composerV12 && !localDrafts.handOff }
    private var stoppedTask: DriveTaskRef? = null
    private var drivePane: DriveTaskPane? = null
    private var showingDriveTask = false
    private var driveSetup: Dialog? = null
    private var setupPicker = SetupPicker()
    private var backRegistration: AutoCloseable? = null
    private var consumeKeyboardTap = false
    private var picking = false
    private val expanded get() = localDrafts.open
    private var ownerVisible = true
    private var lastVisibility: Boolean? = null
    private var bubble = false
    private var closed = false
    private var generation = 0L
    private var sending = false
    private var preparing = false
    private var alternate: AlternateRead? = null
    private var hasStatus = false
    private var insetTop = 0
    private var insetBottom = 0
    private var insetEnd = 0
    private var sheetHeight = SheetHeight.HALF
    private var sideWidth = 360
    private var side = false
    private val privateRelayRegistration = host.privateRelay?.let {
        PrivateCompanionService.installRelay(activity, it, host.askOffForSite)
    }
    private val subscription: AutoCloseable?
    private val address = browser.findViewById<View>(R.id.browser_address)
    private val omnibox = browser.findViewById<View>(R.id.omnibox_overlay)
        ?.getTag(R.id.companion_omnibox) as? OmniboxOverlay
    private val groupStore = if (omnibox != null && host.groupForTab == null) PersonalTabStore.personal(activity, "") else null
    private val toolbarAsk = browser.findViewById<View>(R.id.browser_ask)
    private var cameraLook: org.lemma.browser.shell.features.CameraLook? = null
    private val askEntry = CompanionEntry(host.transport != null, ::open, ::chooseAssistant,
        camera = if (lineLook && activity.packageManager.hasSystemFeature(
            android.content.pm.PackageManager.FEATURE_CAMERA_ANY)) ::camera else null) {
        syncPage()
        if (v12Look) ownerCanListen() && access.refusal(tab) == null
        else access.refusal(tab) != CaptureRefusal.NEVER_ASK
    }
    private val entry = Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
        id = R.id.companion_action
        setText(R.string.companion_ask)
        isAllCaps = false
        minWidth = activity.dp(48)
        setOnClickListener { open() }
        setOnLongClickListener { drawOnPage(); true }
    }
    private val panel: CompanionPanel = CompanionPanel(activity, object : CompanionPanel.Actions {
        override fun resize(distance: Float) = drag(distance)
        override fun hide() { this@CompanionBrowser.hide() }
        override fun menu(anchor: View) = menuFor(anchor)
        override fun stop() {
            tab?.let { selected ->
                video?.stopCall(selected)
                stopGroup(selected.group)
            }
            refreshHeader()
        }
        override fun keep() = keepHere()
        override fun addContext() = chooseChip()
        override fun keyboardVisible() = imeVisible()
        override fun dismissIme() = dismissKeyboard()
        override fun voiceAvailable() = companionSpeechAvailable(activity)
        override fun voice() = speakDraft()
        override fun dismissChip(chip: CompanionChip) {
            if (chip == CompanionChip.FILE && video?.reviewing == true) return video.cancel()
            localDrafts.remove(chip)
            panelChips()
        }
        override fun draft(text: String) {
            tab?.let { thread(it).draft = text }
            panelDraft()
        }
        override fun send() = sendQuestion()
        override fun canAskChatGpt(text: String): Boolean =
            host.transport == null && !localDrafts.handOff && browser.canOfferChatGpt(text)

        override fun askChatGpt(text: String) {
            val page = tab ?: return
            syncPage(refreshGroups = true)
            if (page != tab || !canCompose() || !ownerCanListen() || !canAskChatGpt(text)) return
            val current = thread(page)
            if (current.draft != text || current.pendingAsk(Instant.now()) != null) return
            // Only the owner's question is copied. The native page lives under this sheet.
            if (browser.openChatGptComposer(text)) this@CompanionBrowser.hide()
        }
        override fun draw() = drawOnPage()
        override fun drawingSize(expanded: Boolean) {
            if (!canCompose()) return
            val draft = chips[CompanionChip.DRAWING]?.singleOrNull() ?: return

            putChip(CompanionChip.DRAWING, listOf(draft.withDrawingSize(expanded)))
        }
        override fun expand() { if (sheetHeight == SheetHeight.PEEK) changeHeight(SheetHeight.HALF) }
        override fun reveal(page: CompanionTab, reference: CompanionReference) = showReference(page, reference)
        override fun canOpenLink(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>): Boolean =
            linkTarget(page, link, sent) != null
        override fun openLink(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>) =
            openConversationLink(page, link, sent)
        override fun canAnswer(message: CompanionMessage): Boolean = canReply(message)
        override fun answerAsk(message: CompanionMessage, reply: String) = replyToAsk(message, reply)
        override fun answered(message: CompanionMessage): Boolean =
            message.answer?.ask?.id?.let { id -> message.page?.group?.let { threads[it]?.answeredAsks?.contains(id) } } == true
        override fun copy(answer: CompanionSay) {
            activity.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.ask_answer_title), answer.text))
        }
        override fun pin(page: CompanionTab, answer: CompanionSay, auto: Boolean, button: Button?) =
            this@CompanionBrowser.pinAnswer(page, answer, auto, button)
        override fun pinState(page: CompanionTab, answer: CompanionSay, button: Button) {
            pins.run({ savedAnswer(page, answer) in list() }) { result ->
                if (!closed && button.isAttachedToWindow && result.getOrDefault(false)) button.setText(R.string.ask_unpin)
            }
        }
        override fun study(message: CompanionMessage) = studyAnswer(message)
        override fun pen() = offerPen()
        override fun markState(message: CompanionMessage) =
            message.answer?.takeIf { liveAnswer(message) != null }?.let(markQuestion::state)
        override fun showWhere(message: CompanionMessage) = requestMark(message)
        override fun canRemind(message: CompanionMessage) =
            browser.services.remindMe != null && liveAnswer(message) != null && !reminders.containsKey(message.answer)
        override fun remind(message: CompanionMessage, day: java.time.LocalDate, sentence: String) =
            remindAnswer(message, AnswerDate(day, sentence))
        override fun card(page: CompanionTab, answer: CompanionSay) {
            host.makeCard?.invoke(page, answer.text)
                ?: browser.menuHost.makeCard?.invoke(MenuQuote(answer.text, page.address, page.title))
        }
        override fun notes(page: CompanionTab, answer: CompanionSay) { host.saveToNotes?.invoke(page, answer.text) }
        override fun reopenChat() { reopenTurn() }
    }).apply { visibility = GONE }
    private val callChooser = host.calls?.let {
        LineCallOwnerView(activity, this, browser, host, main, ::callPage, ::thread,
            wordsOnly = { !localDrafts.handOff && chips.isEmpty() && !sending && !preparing && !picking &&
                tab?.let { thread(it).pendingAsk(Instant.now()) } == null },
            draftChanged = { if (expanded) panelDraft() },
            modal = { open ->
                if (expanded) panel.importantForAccessibility = if (open) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    else IMPORTANT_FOR_ACCESSIBILITY_AUTO
                if (!expanded && open && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerBack()
                if (!expanded && !open) unregisterBack()
                if (!open) dismissKeyboard()
            },
            task = if (driveHost == null) null else ({
                if (driveHost != null) {
                    if (!expanded) openWith("", defaultContext = false)
                    if (!showingDriveTask) showDriveSetup()
                }
            }))
    }
    private val poll = object : Runnable {
        override fun run() {
            if (closed || !isAttachedToWindow) return
            syncPage()
            enforceVisibility()
            refreshHeader()
            handler.postDelayed(this, 250)
        }
    }
    private val menuHandler: (MenuAskRequest) -> Unit = ::askFromMenu
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            if (activity === this@CompanionBrowser.activity) setOwnerVisible(true)
        }
        override fun onActivityPaused(activity: Activity) {
            if (activity === this@CompanionBrowser.activity) setOwnerVisible(false)
        }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activity === this@CompanionBrowser.activity) close()
        }
    }

    init {
        isSaveFromParentEnabled = false
        addView(browser, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                insetTop = bars.top
                insetBottom = bars.bottom
                insetEnd = if (layoutDirection == LAYOUT_DIRECTION_RTL) bars.left else bars.right
                callChooser?.insets(insetTop, insetBottom, insetEnd)
                layoutPanel()
                insets
            }
        }
        if (toolbarAsk != null) {
            toolbarAsk.companionEntry = askEntry
            if (!lineLook) toolbarAsk.setOnLongClickListener { drawOnPage(); true }
        } else (address?.parent as? LinearLayout)?.let { toolbar ->
            toolbar.addView(entry, toolbar.indexOfChild(address) + 1)
            toolbar.addView(marksRail)
        }
        if (omnibox != null) omnibox.setCompanion(askEntry)
        else browser.findViewById<View>(R.id.ask_actions)?.companionEntry = askEntry
        if (lineLook && browser.onAssistant == null) browser.onAssistant = openAssistant
        if (browser.menuHost.askAbout == null) browser.menuHost.askAbout = menuHandler
        browser.menuRegistry.register(MenuIds.DrawToAsk, visible = { !it.isPrivate && access.captureRefusal(tab) == null }) { context ->
            if (openFrom(context, defaultContext = false)) drawAfterMenuDismiss()
        }
        subscription = runCatching { host.transport?.observe { event -> handler.post { onEvent(event) } } }.getOrNull()
        videoRegistration = video?.let {
            browser.pages.add(it)
            host.videoFiles?.invoke(it)
        }
        activity.application.registerActivityLifecycleCallbacks(lifecycle)
        syncPage()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (expanded && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerBack()
        handler.post(poll)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(poll)
        video?.cancel()
        withdrawSheet()
        browser.coverBar(barOwner, false)
        unregisterBack()
        driveSetup?.dismiss()
        deactivateAll()
        pageMarks?.close()
        pageMarks = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && isAttachedToWindow) enforceVisibility()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        post {
            if (oldWidth > 0 && oldHeight > 0) {
                finishPicking()
                removeOverlay()
            }
            layoutPanel()
        }
    }

    /** The foreground activity calls this from onResume and onPause. */
    fun setOwnerVisible(visible: Boolean) {
        ownerVisible = visible
        if (!visible) pageMarks?.stop()
        if (visible) activatePending()
        enforceVisibility()
        refreshHeader()
    }

    /** The mini-browser host calls this as it moves into or out of its bubble. */
    fun setBubble(collapsed: Boolean) {
        bubble = collapsed
        enforceVisibility()
        refreshHeader()
    }

    private fun clearRecipient() {
        if (browser.onAssistant === openAssistant && browser.assistant != null) browser.assistant = null
    }

    private fun callPage(page: CompanionTab): Boolean {
        if (closed || !lineLook || !ownerCanListen() || !hasWindowFocus() || tab != page ||
            browser.onAssistant !== openAssistant || access.refusal(page) != null || selectedPage() != page) return false
        val shown = browser.page ?: return false
        return !shown.isPrivate && shown.id == page.id && shown.address == page.address &&
            shown.session === gecko?.session && shown.session?.settings?.usePrivateMode == false
    }

    private fun refreshRecipient(now: Instant) {
        if (browser.onAssistant == null) browser.onAssistant = openAssistant
        val page = tab
        callChooser?.refresh(page)
        if (browser.onAssistant !== openAssistant) return
        val assistant = lineRecipient(
            callChooser?.state.presence(page?.group?.let { threads[it]?.presence?.current(now) }), now,
            personal = gecko?.session?.settings?.usePrivateMode == false,
            visible = ownerCanListen() && page != null && page == selectedPage(),
            eligible = access.refusal(page) == null && !closed,
        )
        if (browser.assistant != assistant) browser.assistant = assistant
    }

    private fun tapAssistant() {
        if (closed || !ownerCanListen()) return
        syncPage(refreshGroups = true)
        refreshRecipient(Instant.now())
        val active = driveHost?.let { binding -> runCatching { binding.snapshot() }.getOrNull() }
            ?.takeUnless { it.task == stoppedTask }
        val groupListener = tab?.group?.let { threads[it]?.presence?.current(Instant.now()) } as? CompanionPresence.Listening
        if (active != null || browser.assistant != null && groupListener?.attachment?.assistant == browser.assistant) open()
        else chooseAssistant()
    }

    private fun chooseAssistant() {
        if (video?.active == true) return
        if (closed || !lineLook || !ownerCanListen() || whoSheet != null || callChooser?.open == true) return
        syncPage(refreshGroups = true)
        if (gecko?.session?.settings?.usePrivateMode == true) return
        val page = tab
        val transport = host.transport
        if (page != null && callChooser != null && host.calls?.invoke() != null && access.refusal(page) == null) {
            if (conversationSheet != null) {
                hide()
                post { if (page == tab && selectedPage() == page) callChooser.show(page) }
            } else callChooser.show(page)
            return
        }
        val stamp = generation
        var waiting = false
        lateinit var sheet: org.lemma.browser.approvals.look.LineSheet
        fun active() = !closed && generation == stamp && ownerCanListen() && whoSheet === sheet &&
            sheet.acceptingInput && lineLook && page != null && tab == page && selectedPage() == page &&
            gecko?.session?.settings?.usePrivateMode == false && access.refusal(page) == null
        fun finish(offer: CompanionAttachOffer?) {
            if (!active() || page == null) return
            val copied = offer != null && offer.expiresAt > Instant.now() &&
                CompanionWire.validCode(offer.code) && activity.copyConnectPrompt(offer.code)
            if (copied) thread(page).attachOffer = offer
            sheet.dismiss()
            browser.note(activity.getText(if (copied) R.string.line_who_copied else R.string.line_who_failed))
        }
        val blocked = access.refusal(page)
        fun allow() = !closed && generation == stamp && ownerCanListen() && whoSheet === sheet &&
            sheet.acceptingInput && page == tab && gecko?.session?.settings?.usePrivateMode != true
        val task: (() -> Unit)? = if (driveHost == null) null else ({
            if (allow()) {
                sheet.dismiss()
                if (!expanded) openWith("", defaultContext = false)
                if (!showingDriveTask) showDriveSetup()
            }
        })
        val openPage: (() -> Unit)? = if (blocked == null) null else ({
            if (allow()) {
                sheet.dismiss()
                if (expanded) hide()
                browser.openOmnibox()
            }
        })
        sheet = activity.lineChoice(transport != null && page != null && blocked == null, toolbarAsk,
            openPage, task, blocked == CaptureRefusal.NEVER_ASK) {
            if (!waiting && active() && page != null && transport != null) {
                waiting = true
                val offer = thread(page).attachOffer?.takeIf { it.expiresAt > Instant.now() }
                if (offer != null) finish(offer)
                else runCatching { transport.offerAttachCode(page.group) }
                    .onFailure { finish(null) }
                    .onSuccess { request ->
                        request.whenCompleteAsync({ value, error -> finish(value.takeIf { error == null }) }, main)
                    }
            }
        }
        whoSheet = sheet
        sheet.setOnDismissListener { if (whoSheet === sheet) whoSheet = null }
        sheet.show()
    }

    fun open(question: String = "") {
        if (video?.active != true) openWith(question, defaultContext = true)
    }

    /** A lease from the local video picker never supplies an assistant, a grant, or a Send action. */
    private inner class VideoFiles : CompanionVideoFiles, org.lemma.browser.approvals.look.PageEvents.Listener {
        private val shield = videoPictureShield(activity)
        private var page: CompanionTab? = null
        private var pending: (() -> Unit)? = null
        private var choosing = false
        private var code: CompanionAttachOffer? = null
        private var review: VideoFileReview? = null
        // Stop stays available in the reply after the last JPEG has already been wiped.
        private var boundCall: Pair<CompanionTab, java.util.UUID>? = null
        val active get() = page != null
        val reviewing get() = review != null
        val offered get() = code != null

        override fun loaded(page: org.lemma.browser.approvals.look.PageRef) = leave(page)
        override fun hidden(page: org.lemma.browser.approvals.look.PageRef) = leave(page)
        override fun closed(page: org.lemma.browser.approvals.look.PageRef) = leave(page)
        private fun leave(ref: org.lemma.browser.approvals.look.PageRef) {
            if (ref.id == boundCall?.first?.id || ref.isPrivate) unbind()
            if (active && (ref.id == page?.id || ref.isPrivate)) cancel()
        }

        fun unbind() { boundCall = null }

        /** Only the owner's explicit Stop cancels a call. The host rechecks this exact id and page. */
        fun stopCall(selected: CompanionTab) {
            val (bound, id) = boundCall ?: return
            unbind()
            if (selected == bound && expanded && (offered || inlineVideo) && callPage(selected)) {
                // A rejected or unavailable channel must never delay stopping Watch locally.
                runCatching { host.calls?.invoke()?.cancel(selected.id, selected.group, id) }
            }
        }

        private fun target(): CompanionTab? {
            if (Looper.myLooper() != Looper.getMainLooper() || closed || !lineLook || !ownerCanListen() || !hasWindowFocus() ||
                !isAttachedToWindow || host.transport == null || sending || preparing || picking ||
                showingDriveTask || localDrafts.handOff || chips.isNotEmpty() || whoSheet != null ||
                (expanded && !offered)) return null
            syncPage(refreshGroups = true)
            val selected = tab ?: return null
            val present = browser.page ?: return null
            if (present.isPrivate || present.id != selected.id || present.session !== gecko?.session ||
                present.session?.settings?.usePrivateMode != false || selected != selectedPage() ||
                access.captureRefusal(selected) != null || (active && page != selected)) return null
            val owner = thread(selected)
            return selected.takeIf { owner.draft.isBlank() && owner.pendingAsk(Instant.now()) == null }
        }

        override fun choose(requestWatch: () -> Unit, dropped: () -> Unit): Boolean {
            val chooser = callChooser ?: return false
            if (active || chooser.open) return false
            val selected = target() ?: return false
            if (!callPage(selected) || host.calls?.invoke() == null) return false
            page = selected
            choosing = true
            pending = dropped
            chooser.show(selected, watchFiles = {
                choosing = false
                val joined = chooser.state?.takeIf { it.canSend }?.id
                if (page == selected && callPage(selected) && joined != null) {
                    boundCall = selected to joined
                    requestWatch()
                } else cancel()
            }, dropped = { if (choosing) cancel() })
            if (chooser.open) return true
            finish()
            return false
        }

        override fun offer(code: CompanionAttachOffer, call: java.util.UUID, stopped: () -> Unit): Boolean {
            if (choosing || offered || reviewing || !CompanionWire.validCode(code.code) ||
                code.expiresAt <= Instant.now()) return false
            val selected = target() ?: return false
            val owner = thread(selected)
            if (boundCall?.let { it != (selected to call) } == true) return false
            if (owner.presence.current(Instant.now()) is CompanionPresence.Listening || owner.attachOffer != null) return false
            boundCall = selected to call
            page = selected
            pending = stopped
            this.code = code
            owner.attachOffer = code
            openWith("", defaultContext = false)
            if (this.code !== code || !expanded) return false
            attachCode(code)
            return true
        }

        override fun review(
            pictures: List<ByteArray>, question: String, call: java.util.UUID,
            current: () -> Boolean, dropped: () -> Unit,
        ): Boolean {
            if (choosing || reviewing) return false
            val selected = target() ?: return false
            if (boundCall?.let { it != (selected to call) } == true) return false
            val owner = thread(selected)
            val listener = (owner.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
                ?: return false
            if (listener.mode != ViewSessionMode.LIVE) return false
            fun allowed() = !closed && lineLook && ownerCanListen() && hasWindowFocus() && tab == selected &&
                selectedPage() == selected && gecko?.session?.settings?.usePrivateMode == false &&
                access.captureRefusal(selected) == null && listener.expiresAt > Instant.now() &&
                (owner.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment == listener &&
                current()
            val batch = VideoFileReview.take(selected, pictures, question, ::allowed, dropped) ?: return false
            boundCall = selected to call
            page = selected
            pending = null
            code = null
            review = batch
            preparing = true
            sheetHeight = SheetHeight.FULL
            openWith("", defaultContext = false)
            if (review !== batch || !expanded || mountedAttachment != listener) {
                cancel()
                return false
            }
            val stamp = generation
            shield.raise {
                if (review !== batch) return@raise
                if (!batch.current()) return@raise cancel()
                CompletableFuture.supplyAsync({ batch.prepare(CompanionFiles::videoPicture) }, io)
                    .whenCompleteAsync({ files, failure ->
                        if (review !== batch) return@whenCompleteAsync
                        preparing = false
                        if (failure != null || files == null || generation != stamp || !expanded ||
                            mountedAttachment != listener || !batch.accepts(selected, files) ||
                            owner.draft.isNotBlank() || owner.pendingAsk(Instant.now()) != null ||
                            chips.isNotEmpty() || !localDrafts.stage(CompanionChip.FILE, files)) {
                            cancel()
                            browser.note(activity.getText(R.string.companion_pick_failed))
                            return@whenCompleteAsync
                        }
                        owner.draft = batch.question
                        panelChips()
                        panelDraft()
                    }, main)
            }
            return true
        }

        fun accepted(selected: CompanionTab, files: List<CaptureDraft>): VideoFileReview? =
            review?.takeIf { it.accepts(selected, files) }

        fun refresh(now: Instant) {
            if (active && (!lineLook || review?.current() == false || code?.let { it.expiresAt <= now } == true)) cancel()
        }

        fun finish() {
            val selected = page ?: return
            page = null
            val drop = pending
            pending = null
            val batch = review
            review = null
            val dismiss = choosing
            choosing = false
            if (code != null && threads[selected.group]?.attachOffer === code) threads[selected.group]?.attachOffer = null
            code = null
            if (dismiss) callChooser?.dismiss()
            if (batch != null) {
                localDrafts.remove(CompanionChip.FILE)
                panelChips()
                shield.lower()
                batch.close()
            }
            drop?.invoke()
        }

        override fun cancel() {
            if (!active) return
            unbind()
            if (expanded && (offered || reviewing)) hide() else finish()
        }
    }

    /** Prepare a question only. Looking at a source never sends a picture or overwrites an existing draft. */
    internal fun askOrigin(owner: ManualTabView.SelectedTab): Boolean {
        if (!lineLook || closed || sending || preparing || !ownerCanListen() || expanded) return false
        syncPage(refreshGroups = true)
        val page = tab ?: return false
        if (browser.selectedPersonalTab() != owner || selectedPage() != page || access.refusal(page) != null ||
            gecko?.session?.settings?.usePrivateMode != false || browser.assistant == null) return false
        val active = threads[page.group] ?: return false
        val listener = active.presence.current(Instant.now()) as? CompanionPresence.Listening ?: return false
        if (listener.attachment.assistant != browser.assistant || active.draft.isNotBlank() ||
            active.pendingAsk(Instant.now()) != null) return false
        openWith(activity.getString(R.string.line_picture_question), defaultContext = false)
        return true
    }

    /** Only a connected Personal tab can offer a draft. Navigation and changing the recipient retire it. */
    internal fun copyQuestion(owner: ManualTabView.SelectedTab): Pair<org.lemma.browser.approvals.look.Assistant, CopyQuestion>? {
        if (!lineLook || expanded || closed || sending || preparing || !ownerCanListen()) return null
        syncPage(refreshGroups = true)
        val page = tab ?: return null
        val current = threads[page.group] ?: return null
        val session = browser.selectedPersonalSession(owner) ?: return null
        val offered = (current.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment ?: return null
        fun valid(): Boolean {
            val now = Instant.now()
            return lineLook && !closed && !expanded && !sending && !preparing && !showingDriveTask &&
                !localDrafts.handOff && chips.isEmpty() && ownerCanListen() && !activity.lineOffline() &&
                browser.selectedPersonalTab() == owner && browser.selectedPersonalSession(owner) === session &&
                gecko?.session === session && !session.settings.usePrivateMode && session.isOpen &&
                tab == page && selectedPage() == page && access.refusal(page) == null &&
                current === threads[page.group] && current.draft.isBlank() && current.pendingAsk(now) == null &&
                offered.expiresAt > now && browser.assistant == offered.assistant &&
                (current.presence.current(now) as? CompanionPresence.Listening)?.attachment == offered
        }
        if (!valid()) return null
        return offered.assistant to CopyQuestion(::valid) { question ->
            openWith("", defaultContext = false)
            if (lineAttachment() == offered && page == tab && chips.isEmpty() && current.draft.isBlank()) {
                current.draft = question
                panelDraft()
            } else hide()
        }
    }

    private fun liveAnswer(message: CompanionMessage): CompanionAttachment? {
        val page = message.page ?: return null
        val answer = message.answer ?: return null
        if (answer.text.isBlank() || answer.ask != null || page != tab || access.captureRefusal(page) != null ||
            threads[page.group]?.messages?.none { it.page == page && it.answer === answer } != false) return null
        return lineAttachment()
    }

    private fun remindAnswer(message: CompanionMessage, date: AnswerDate) {
        val page = message.page ?: return
        val answer = message.answer ?: return
        val listener = liveAnswer(message) ?: return
        val destination = mountedDestination ?: return
        val services = browser.services
        val remind = services.remindMe ?: return
        val current = bridge(page)?.document() ?: return
        fun owned() = mountedDestination === destination && destination.page == page && destination.listener == listener &&
            (inlineVideo || conversationSheet?.acceptingInput == true) && panel.isShown && panel.hasWindowFocus() &&
            browser.services === services && current() && liveAnswer(message) == listener
        if (!owned() || AnswerDate.find(answer.text) != date || reminders.put(answer, Unit) != null) return
        val reminder = org.lemma.browser.approvals.look.Reminder(date.day, date.sentence, page.address)
        var finished = false
        remind(reminder) { receipt -> activity.runOnUiThread {
            if (finished) return@runOnUiThread
            finished = true
            if (receipt == null) reminders.remove(answer)
            if (!owned()) return@runOnUiThread
            if (receipt == null) status(R.string.line_reminder_failed)
            else {
                var undone = false
                panel.reminderSaved(date.confirmed(activity)) {
                    if (!undone && owned()) {
                        undone = true
                        receipt.undo()
                        reminders.remove(answer)
                        if (owned()) refreshMessages()
                    }
                }
            }
            refreshMessages()
        } }
    }

    private fun retireMark() {
        handler.removeCallbacks(markTimeout)
        markQuestion.clear()
    }

    /** A fresh, text-only owner message. The draft, open tabs and pending chips stay untouched. */
    private fun requestMark(message: CompanionMessage) {
        val page = message.page ?: return
        val answer = message.answer ?: return
        val transport = host.transport ?: return
        val listener = liveAnswer(message) ?: return
        val current = bridge(page)?.document() ?: return
        val stamp = generation
        fun valid() = current() && generation == stamp && listener == liveAnswer(message) &&
            !sending && !preparing && !activity.lineOffline() && thread(page).pendingAsk(Instant.now()) == null
        if (!valid() || !markQuestion.begin(answer)) return
        handler.removeCallbacks(markTimeout)
        handler.postDelayed(markTimeout, MarkQuestion.TIMEOUT)
        refreshMessages()
        val words = activity.getString(R.string.line_where_request)
        CompanionSender(transport, main, Instant::now).send(page, words, emptyList(), listener, PageLabel("", ""),
            ::valid).whenCompleteAsync({ result, _ ->
            if (result != SendResult.Live && valid() && markQuestion.state(answer) == MarkQuestion.State.WAITING) {
                retireMark()
                refreshMessages()
                status(R.string.companion_send_failed)
            }
        }, main)
    }

    private fun studyAnswer(message: CompanionMessage): (() -> Unit)? {
        val page = message.page ?: return null
        val answer = message.answer?.takeIf { it.text.isNotBlank() && it.ask == null } ?: return null
        val services = browser.services
        val give = services.giveToTutor ?: return null
        val destination = browser.workspaceDestination ?: return null
        val listener = lineAttachment() ?: return null
        val session = gecko?.session ?: return null
        fun valid() = page == tab && selectedPage() == page && gecko?.session === session && session.isOpen &&
            lineAttachment() == listener && browser.services === services && browser.workspaceDestination === destination &&
            access.captureRefusal(page) == null && threads[page.group]?.messagesFor(page)?.any {
                it.page == page && it.answer === answer
            } == true
        if (!valid()) return null
        val note = org.lemma.browser.approvals.look.TutorNote(listOf(page.title to page.address), answer.text)
        val transfer = StudyAnswer(note, ::valid, { chosen, done ->
            give(chosen) { receipt -> activity.runOnUiThread { done(receipt) } }
        }) { place, receipt ->
            browser.note(activity.getString(R.string.line_tutor_done),
                activity.getString(R.string.line_menu_undo)) { receipt.undo() }
            destination(place)
        }
        return transfer::take
    }

    internal val handoff = if (host.transport == null) null else CompanionHandoff(
        currentPage = {
            if (closed || sending || video?.active == true || alternate != null || !isAttachedToWindow ||
                Looper.myLooper() != Looper.getMainLooper()) null
            else {
                syncPage(refreshGroups = true)
                val selected = browser.selectedPersonalTab()
                tab.takeIf { selected != null && browser.selectedPersonalSession(selected) === gecko?.session }
            }
        },
        access = access,
        preparePhoto = { page, jpeg -> CompanionFiles.preparePhoto(activity.applicationContext, page, jpeg, access) },
        present = ::showHandoff,
    )

    private fun showHandoff(draft: CompanionHandoffDraft): Boolean {
        if (closed || sending || draft.photo.page != tab) return false
        val newlyOpened = !expanded
        panel.applyLook()
        generation++
        preparing = false
        pageMarks?.cancelDrawing()
        finishPicking()
        removeOverlay()
        chooser?.dismiss()
        selection = null
        draft.install(thread(draft.photo.page), localDrafts)
        sheetHeight = SheetHeight.HALF
        if (newlyOpened && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerBack()
        dismissKeyboard()
        requestFocus()
        status(null)
        layoutPanel()
        refreshContent()
        return true
    }

    private fun openWith(question: String, defaultContext: Boolean) {
        if (closed) return
        panel.applyLook()
        pageMarks?.cancelDrawing()
        syncPage(refreshGroups = true)
        val current = tab
        if (composerV12 && gecko?.session?.settings?.usePrivateMode == true) return
        val newlyOpened = !expanded
        if (current != null && question.isNotBlank() && access.refusal(current) == null) {
            thread(current).draft = question.trim().limitCharacters(QUESTION_LIMIT)
        }
        localDrafts.openSheet()
        if (newlyOpened) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isAttachedToWindow) registerBack()
            sheetHeight = if (video?.active == true) SheetHeight.FULL else SheetHeight.HALF
            dismissKeyboard()
            requestFocus()
        }
        layoutPanel()
        refreshContent()
        if (!showingDriveTask && defaultContext && newlyOpened && current != null && access.refusal(current) == null) defaults(current)
    }

    fun hide(): Boolean {
        if (!expanded) return false
        video?.unbind()
        val videoDraft = video?.active == true
        if (videoDraft) {
            if (video?.reviewing == true) tab?.let { thread(it).draft = "" }
            video?.finish()
        }
        endGroupSend()
        endPen()
        driveSetup?.dismiss()
        drivePane?.clear(retire = false)
        panel.taskSurface(false, null)
        pageMarks?.cancelDrawing()
        // Ordinary text belongs to the group thread, not the transient capture sheet.
        // An imported photo and its caption remain a single discardable hand-off draft.
        if (composerV12 && !localDrafts.handOff && !videoDraft && alternate == null && !showingDriveTask) {
            tab?.let { thread(it).draft = panel.input().text.toString() }
        }
        showingDriveTask = false
        if (composerV12) dismissKeyboard()
        finishAlternate()
        wordsBounds = null
        retireMark()
        localDrafts.closeSheet()
        unregisterBack()
        generation++
        sending = false
        preparing = false
        hasStatus = false
        panel.status(null)
        removeOverlay()
        chooser?.dismiss()
        dismissKeyboard()
        if (isFocusableInTouchMode) isFocusableInTouchMode = false
        layoutPanel()
        return true
    }

    /** Handles Back before the browser host closes, including the native picker. */
    fun back(): Boolean {
        cameraLook?.let { it.close(); return true }
        if (callChooser?.dismiss() == true) return true
        if (composerV12 && expanded && imeVisible()) {
            dismissKeyboard()
            return true
        }
        if (video?.active == true) return hide()
        if (pageMarks?.drawing == true) {
            pageMarks?.cancelDrawing()
            return true
        }
        if (picking) {
            finishPicking()
            return true
        }
        if (composerV12 && expanded && !side && access.refusal(tab) == null && sheetHeight != SheetHeight.PEEK) {
            changeHeight(if (sheetHeight == SheetHeight.FULL) SheetHeight.HALF else SheetHeight.PEEK)
            return true
        }
        return hide()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (composerV12 && expanded && event.actionMasked == MotionEvent.ACTION_DOWN) {
            consumeKeyboardTap = false
            val field = panel.input()
            if (field.hasFocus() && imeVisible()) {
                val bounds = Rect()
                if (!field.getGlobalVisibleRect(bounds) || !bounds.contains(event.rawX.toInt(), event.rawY.toInt())) {
                    // The first outside tap is solely a keyboard dismissal, even on a sheet control.
                    consumeKeyboardTap = true
                    dismissKeyboard()
                }
            }
        }
        if (consumeKeyboardTap) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                consumeKeyboardTap = false
            }
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if ((expanded || callChooser?.open == true) && event.keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled) {
            if (event.action == KeyEvent.ACTION_UP) back()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private fun registerBack() {
        val dispatcher = findOnBackInvokedDispatcher() ?: return
        val callback = OnBackInvokedCallback { back() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        backRegistration = AutoCloseable { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun unregisterBack() {
        backRegistration?.close()
        backRegistration = null
    }

    private fun syncPage(refreshGroups: Boolean = false) {
        if (closed) return
        val currentView = childGecko(browser)
        val selected = browser.selectedPersonalTab()
        if (selected?.id != groupSelection || refreshGroups) {
            groupSelection = selected?.id
            // The switcher clears selection while the owner edits groups. Read the committed groups on return.
            if (selected != null) groupsByTab = tabGroups()
        }
        val currentSession = currentView?.session
        val next = if (selected != null && currentSession != null && !currentSession.settings.usePrivateMode) {
            CompanionTab(selected.id, groupForTab(selected.id, groupsByTab), selected.address)
        } else null
        gecko = currentView
        if (currentSession != null && !currentSession.settings.usePrivateMode) {
            sessions.getOrPut(currentSession) { Session(CompanionGecko(currentSession, handler, access, io)) }.tab = next
        }
        sessions.keys.filter { !it.isOpen }.forEach { sessions.remove(it)?.bridge?.close() }
        syncPageMarks(next.takeIf { alternate == null }, currentView, sessions[currentSession]?.bridge)
        alternate?.let { read ->
            if (next == null || next.id == read.target || next.id == read.origin.id) return
            alternate = null
            preparing = false
        }
        val previous = tab
        if (next == previous) return
        video?.cancel()
        wordsBounds = null
        retireMark()
        endGroupSend()
        endPen()
        cameraLook?.close()
        tab = next
        callChooser?.retire()
        whoSheet?.dismiss()
        if (previous != null && (previous.group != next?.group || access.refusal(next) != null)) stopGroup(previous.group)
        generation++
        sending = false
        preparing = false
        selection = null
        localDrafts.clear()
        finishPicking()
        removeOverlay()
        status(null)
        if (expanded) {
            refreshContent()
            if (!showingDriveTask && next != null && access.refusal(next) == null) defaults(next)
        }
    }

    private fun childGecko(root: View): GeckoView? {
        if (root is GeckoView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) childGecko(root.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun bridge(page: CompanionTab): CompanionGecko? =
        sessions.values.firstOrNull { it.tab == page && it.bridge.session.isOpen }?.bridge

    /** The owner's local picture needs no connection. Ask only stages it on this
     * page after rechecking the exact live listener originally shown in the sheet. */
    internal fun pictureAccess(view: GeckoView): PictureAccess? {
        val page = tab ?: return null
        val source = bridge(page)?.takeIf { it.isReady } ?: return null
        fun valid() = lineLook && !closed && ownerCanListen() && gecko === view &&
            source.session === view.session && !source.session.settings.usePrivateMode && view.isShown &&
            tab == page && selectedPage() == page && access.captureRefusal(page) == null &&
            bridge(page) === source && source.isReady
        if (!valid()) return null
        fun listener() = (threads[page.group]?.presence?.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
        val offered = listener()
        fun connected() = valid() && offered != null && offered == listener() && !sending && !preparing
        return PictureAccess(::valid, ::connected, { numbers -> source.picture(page, view, numbers) }) { jpeg ->
            if (connected()) {
                openWith("", defaultContext = false)
                if (connected() && canCompose()) {
                    val file = CaptureDraft(page, CaptureKind.FILE, safeTitle = "Photo", jpeg = jpeg)
                    putChip(CompanionChip.FILE, listOf(file))
                }
            }
        }
    }

    private fun syncPageMarks(page: CompanionTab?, view: GeckoView?, bridge: CompanionGecko?) {
        val mounted = pageMarks
        if (mounted != null && (mounted.tab != page || mounted.gecko !== view || !mounted.gecko.isAttachedToWindow)) {
            pageMarks = null
            mounted.close()
        }
        if (page == null || view == null || bridge == null || !view.isAttachedToWindow || view.session !== bridge.session) return
        val viewport = view.parent as? FrameLayout ?: return
        if (pageMarks == null) {
            pageMarks = CompanionPageMarks(activity, page, view, viewport, marksRail, panel, host, thread(page).presence, bridge,
                authority = { drawingAuthority(page, view) },
                stage = { attachment ->
                    if (page == tab && page == selectedPage() && access.refusal(page) == null) {
                        openWith("", defaultContext = false)
                        putChip(CompanionChip.DRAWING, listOf(attachment.asDraft(page)))
                    }
                },
                onDrawingClosed = ::restoreDrawingPanel,
                onDocumentChanged = {
                    wordsBounds = null
                    endPen()
                    retireMark()
                    if (chips.containsKey(CompanionChip.DRAWING)) {
                        localDrafts.remove(CompanionChip.DRAWING)

                        panelChips()
                    }
                })
        }
        if (penWindow?.lookingAway != true) pageMarks?.refresh()
    }

    private fun selectedPage(): CompanionTab? = browser.selectedPersonalTab()?.let {
        CompanionTab(it.id, groupForTab(it.id, groupsByTab), it.address)
    }

    private fun drawingAuthority(page: CompanionTab, view: GeckoView): ViewPageState {
        val selected = !closed && tab == page && selectedPage() == page && gecko === view && ownerCanListen()
        val refusal = access.captureRefusal(page, view.session?.settings?.usePrivateMode != false)
        val surfaces = runCatching(host.protectedSurfaces).getOrElse { CompanionProtectedSurfaces(approvalWaiting = true) }
        val active = (threads[page.group]?.presence?.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
        val origin = webUri(page.address)?.takeIf { it.scheme.equals("https", ignoreCase = true) }?.let(::policyOrigin)
        val allowed = selected && refusal == null && active != null && origin != null && runCatching {
            host.watchPolicy.allows(origin, WatchAction.READ) && host.watchPolicy.allows(origin, WatchAction.VIEW)
        }.getOrDefault(false)
        val panelOpen = panel.visibility == VISIBLE
        val otherSurfaceOpen = !selected || refusal != null || picking || overlay != null || chooser?.isShowing == true ||
            pageMarks?.showingCompanionMenu == true || omnibox?.isShowing == true || surfaces.sheetOpen || surfaces.paymentHandover
        return ViewPageState(null, mode = active?.mode ?: ViewSessionMode.NONE,
            attachmentId = active?.marksId.takeIf { selected }, neverAsk = refusal == CaptureRefusal.NEVER_ASK,
            privateTab = refusal == CaptureRefusal.PRIVATE, approvalWaiting = surfaces.approvalWaiting,
            sheetOpen = panelOpen || otherSurfaceOpen, onlyCompanionPanelOpen = panelOpen && !otherSurfaceOpen,
            viewAllowed = allowed)
    }

    private fun drawAfterMenuDismiss() {
        val selected = selectedPage() ?: return
        val deadline = android.os.SystemClock.uptimeMillis() + 1_000
        fun launch() {
            if (closed || !expanded || selectedPage() != selected || !ownerCanListen()) return
            if (activity.hasWindowFocus()) drawOnPage()
            else if (android.os.SystemClock.uptimeMillis() < deadline) postOnAnimation(::launch)
        }
        post(::launch)
    }

    private fun drawOnPage() {
        if (video?.active == true) return
        syncPage()
        val page = pageMarks ?: return
        if (closed || !ownerCanListen() || sending || preparing || picking || page.drawing) return
        drawingFromPanel = expanded
        dismissKeyboard()
        layoutPanel()
        val result = page.beginDrawing()
        if (result.refusal != null) {
            restoreDrawingPanel()
            if (result.refusal == ViewRefusal.REGION) {
                Toast.makeText(activity, R.string.b35_capture_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun restoreDrawingPanel() {
        if (!drawingFromPanel) return
        drawingFromPanel = false
        layoutPanel()
    }

    private fun thread(page: CompanionTab): CompanionThread = threads.getOrPut(page.group, ::CompanionThread)

    private fun defaults(page: CompanionTab) {
        if (access.captureRefusal(page) != null) return
        when (defaultChip(host.contextDefault(), hasSelection = true)) {
            CompanionChip.SELECTION -> prepare(page, CompanionChip.SELECTION, CaptureRequest.Selection(), quiet = true)
            CompanionChip.VISIBLE_TEXT -> prepare(page, CompanionChip.VISIBLE_TEXT, CaptureRequest.Page(visibleOnly = true))
            CompanionChip.WHOLE_PAGE -> prepare(page, CompanionChip.WHOLE_PAGE, CaptureRequest.Page())
            else -> Unit
        }
    }

    private fun askFromMenu(request: MenuAskRequest) {
        val context = request.context
        if (!openFrom(context, when (request.intent) {
                MenuAskIntent.ASK -> if (composerV12 && context.target == MenuTarget.SELECTION &&
                    !context.quote.isNullOrBlank()) activity.getString(R.string.b47d_selection_question) else ""
                MenuAskIntent.EXPLAIN -> activity.getString(R.string.companion_explain)
                MenuAskIntent.DEFINE -> activity.getString(R.string.companion_define)
            }, defaultContext = context.target == MenuTarget.PAGE)
        ) return
        val page = tab ?: return
        if (access.captureRefusal(page) != null) return
        when (context.target) {
            MenuTarget.SELECTION -> context.quote?.let { prepare(page, CompanionChip.SELECTION, CaptureRequest.Selection(it)) }
            MenuTarget.IMAGE -> chooseElement(CompanionChip.IMAGE, context.imageUrl)
            MenuTarget.MEDIA -> chooseElement(CompanionChip.VIDEO_MOMENT, context.mediaUrl)
            MenuTarget.LINK -> chooseElement(CompanionChip.ELEMENT, context.linkUrl, link = true)
            MenuTarget.PAGE -> Unit
        }
    }

    private fun openFrom(context: MenuContext, question: String = "", defaultContext: Boolean = true): Boolean {
        if (closed || context.isPrivate) return false
        syncPage()
        val page = tab ?: return false
        if (context.url != null && webUri(context.url) != webUri(page.address)) return false
        wordsBounds = if (lineLook && context.target == MenuTarget.SELECTION) browser.selectedWordsBounds() else null
        openWith(question, defaultContext)
        return access.refusal(page) == null
    }

    private fun chooseChip() {
        if (video?.active == true) return
        if (driveHost != null && expanded && !closed && !sending && !preparing && ownerCanListen() && access.refusal(tab) != null) {
            showPlanningAddMenu()
            return
        }
        if (!canCompose() || preparing) return
        val page = tab ?: return
        if (!composerV12 && access.captureRefusal(page) != null) return
        if (sheetHeight == SheetHeight.PEEK) changeHeight(SheetHeight.HALF)
        if (composerV12) {
            showAddMenu(page)
            return
        }
        val choices = CompanionChip.entries.filter { it != CompanionChip.VISIBLE_TEXT }
        choose(activity.getString(R.string.companion_attachment), choices.map { activity.getString(it.label()) },
            icons = choices.map { it.v12Icon() }) { index -> chooseChip(page, choices[index]) }
    }

    private fun chooseChip(page: CompanionTab, chip: CompanionChip) {
        if (composerV12 && (!canCompose() || page != tab || access.captureRefusal(page) != null)) return
        when (chip) {
            CompanionChip.SELECTION -> {
                selection?.takeIf { it.first == page }?.second?.let { putChip(CompanionChip.SELECTION, listOf(it)) }
                    ?: prepare(page, CompanionChip.SELECTION, CaptureRequest.Selection())
            }
            CompanionChip.ELEMENT, CompanionChip.IMAGE, CompanionChip.VIDEO_MOMENT -> chooseElement(chip)
            CompanionChip.AREA -> chooseArea()
            // The + sheet still owns window focus during this click. The drawing
            // controller needs the same focused page as the toolbar pen.
            CompanionChip.DRAWING -> if (composerV12) drawAfterMenuDismiss() else drawOnPage()
            CompanionChip.WHOLE_PAGE -> prepare(page, CompanionChip.WHOLE_PAGE, CaptureRequest.Page())
            CompanionChip.FILE -> chooseFile(page)
            CompanionChip.ANOTHER_TAB -> chooseOtherTab(page)
            CompanionChip.VISIBLE_TEXT -> Unit
        }
    }

    private fun showAddMenu(page: CompanionTab) {
        dismissKeyboard()
        val source = bridge(page)
        val stamp = generation
        preparing = true
        panelDraft()
        val available: CompletableFuture<List<CompanionChip>> = if (access.captureRefusal(page) == null) {
            probeCompanionAddItems(source, page, pageMarks != null, otherTabChoices(page).isNotEmpty(), host.pickFile != null)
        } else CompletableFuture.completedFuture(emptyList())
        available.whenCompleteAsync({ offered, failure ->
            if (closed || generation != stamp || page != tab || !expanded) return@whenCompleteAsync
            preparing = false
            panelDraft()
            if (!canCompose() || !ownerCanListen() || !composerV12) return@whenCompleteAsync
            if (failure != null) return@whenCompleteAsync status(R.string.companion_pick_failed)
            val offeredTasks = listOfNotNull(groupTask(page)) +
                runCatching { host.askClaudeTo?.invoke().orEmpty() }.getOrDefault(emptyList())
            val taskRoute = drivePreparationTask(driveHost != null, ::showDriveSetup)
            val tasks = if (taskRoute == null) offeredTasks else listOf(taskRoute) + offeredTasks.filterNot { it.id == "drive" }
            val safeItems = if (access.captureRefusal(page) == null) offered else emptyList()
            if (safeItems.isEmpty() && tasks.isEmpty()) return@whenCompleteAsync status(R.string.companion_pick_failed)
            chooser?.dismiss()
            // Re-reading the committed groups can renew the tab's record (and the generation) for the same page, as on
            // the first + after a new tab is filed; the owner's choice still stands for that page, never for another one.
            fun samePage(): CompanionTab? = tab?.takeIf { it.id == page.id && it.address == page.address }
            val dialog = companionAddMenu(activity, safeItems, tasks, assistant = browser.assistant, onChip = { chip ->
                syncPage(refreshGroups = true)
                val current = samePage()
                if (current != null && ownerCanListen()) chooseChip(current, chip)
            }, onTask = { task ->
                syncPage(refreshGroups = true)
                if (samePage() != null && composerV12 && canCompose() && ownerCanListen()) {
                    // The host supplies and enforces the task's own availability and approval gates.
                    task.run()
                }
            })
            dialog.setOnDismissListener { if (chooser === dialog) chooser = null }
            chooser = dialog
            dialog.show()
        }, main)
    }

    /** The system permission result never restores a listener lost while a platform prompt was covering it. */
    private fun camera() {
        if (!lineLook || closed || expanded || !ownerCanListen() || cameraLook != null) return
        syncPage()
        val page = tab
        val original = page?.let { bridge(it)?.document() }
        val stamp = generation
        val listener = (page?.let { threads[it.group]?.presence?.current(Instant.now()) }
            as? CompanionPresence.Listening)?.attachment
        fun current() = !closed && lineLook && !expanded && ownerCanListen() && stamp == generation &&
            tab == page && page == selectedPage() && original?.invoke() != false
        fun connected() = current() && original != null && page != null && listener != null &&
            browser.assistant == listener.assistant && access.captureRefusal(page) == null &&
            (threads[page.group]?.presence?.current(Instant.now()) as? CompanionPresence.Listening)?.attachment == listener &&
            !sending && !preparing && threads[page.group]?.pendingAsk(Instant.now()) == null
        org.lemma.browser.shell.features.BrowserSystemActivity.permit(activity, arrayOf(android.Manifest.permission.CAMERA)) { allowed ->
            if (allowed && current() && cameraLook == null && activity.hasWindowFocus()) {
                val camera = org.lemma.browser.shell.features.CameraLook(activity, ::current, ::connected,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q, { address, privateTab ->
                        if (current()) {
                            if (privateTab) org.lemma.browser.shell.PrivateTabsActivity.open(activity, address)
                            else browser.openPersonalAddress(address)
                        }
                    }, { photo, mode ->
                        if (connected() && page != null) {
                            openWith("", defaultContext = false)
                            if (lineAttachment() == listener && page == tab && canCompose() && chips.isEmpty()) {
                                putChip(CompanionChip.FILE, listOf(CaptureDraft(page, CaptureKind.FILE,
                                    safeTitle = "Photo", jpeg = photo)))
                                if (thread(page).draft.isBlank()) {
                                    thread(page).draft = activity.getString(when (mode) {
                                        R.string.line_camera_words -> R.string.line_camera_words_question
                                        R.string.line_camera_maths -> R.string.line_camera_maths_question
                                        else -> R.string.line_camera_thing_question
                                    })
                                    panelDraft()
                                }
                            }
                        }
                    }) {
                    cameraLook?.let { browser.coverBar(it, false) }
                    cameraLook = null
                }
                cameraLook = camera
                browser.coverBar(camera, true)
                addView(camera, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                    topMargin = insetTop
                    bottomMargin = insetBottom
                })
            }
        }
    }

    private fun offerPen(): (() -> Unit)? {
        if (video?.active == true) return null
        val policy = host.pen ?: return null
        val page = tab ?: return null
        val attachment = lineAttachment()?.takeIf { it.mode in setOf(ViewSessionMode.LIVE, ViewSessionMode.WATCH) } ?: return null
        val transport = host.transport ?: return null
        val origin = webUri(page.address)?.takeIf { it.scheme == "https" }?.let(::policyOrigin)?.value ?: return null
        val source = bridge(page)?.takeIf { it.isReady && !it.session.settings.usePrivateMode } ?: return null
        val document = PenDocument(source, page) { browser.penDocument(source.session) }
        val view = gecko ?: return null
        val stamp = generation
        fun current() = lineLook && generation == stamp && !closed && document.current() &&
            attachment == lineAttachment() && view === gecko && source.session === view.session &&
            ownerCanListen() && selectedPage() == page && access.captureRefusal(page) == null && groupSend == null
        fun allowed(): Boolean {
            val guards = drawingAuthority(page, view)
            return current() && activity.hasWindowFocus() && guards.viewAllowed && !guards.privateTab &&
                !guards.sheetOpen && !guards.approvalWaiting && !guards.neverAsk && guards.attachmentId == attachment.marksId
        }
        if (!current()) return null
        return opening@{
            if (penWindow != null || !canCompose() || !current()) return@opening
            val window = GuideWindow(activity, view, page.id, origin, attachment.assistant, document, policy, main, ::allowed,
                request = request@{ form, ready, shared ->
                    val fields = form.boxes.filterNot { it.ownerOnly }
                    if (fields.isEmpty() || !ready() || !allowed()) return@request
                    val words = activity.getString(R.string.line_pen_request)
                    val marks = pageMarks ?: return@request
                    source.label(page).thenComposeAsync({ label ->
                        check(ready() && allowed() && marks === pageMarks)
                        val draft = CaptureDraft(page, CaptureKind.PAGE, label.url, "", form.metadata(),
                            elementIds = fields.map { it.id }, elementNames = fields.associate { it.id to it.label })
                        marks.prepareSend(attachment, listOf(draft)).thenComposeAsync({
                            val permission = checkNotNull(marks.pageState().inputPermit)
                            fun live() = ready() && allowed() && marks === pageMarks && marks.pageState().inputPermit === permission
                            check(live())
                            CompanionSender(transport, main, Instant::now).send(page, words, listOf(draft), attachment,
                                PageLabel("", ""), { sent ->
                                    if (live() && sent.singleOrNull()?.draft === draft) {
                                        marks.shared(attachment, sent)
                                        shared()
                                    }
                                }, ::live)
                        }, main)
                    }, main)
                }, away = { pageMarks?.stop() }, stop = { stopGroup(page.group); hide() })
            penWindow = window
            dismissKeyboard()
            withdrawSheet()
            addView(window, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
                topMargin = insetTop
                bottomMargin = insetBottom
            })
            val until = android.os.SystemClock.elapsedRealtime() + 500
            fun start() {
                if (penWindow !== window) return
                if (current() && allowed()) window.start()
                else if (current() && !activity.hasWindowFocus() && android.os.SystemClock.elapsedRealtime() < until)
                    handler.postDelayed(::start, 16)
                else hide()
            }
            handler.post(::start)
        }
    }

    private fun endPen() {
        val window = penWindow ?: return
        penWindow = null
        window.close()
    }

    private fun groupTask(page: CompanionTab): CompanionTask? {
        val attachment = lineAttachment() ?: return null
        val read = host.groupRead ?: return null
        val transport = host.transport ?: return null
        val source = browser.groupSource(page.group, false) ?: return null
        if (source.pages.size < 2 || source.selected != page.id) return null
        val stamp = generation
        val current = bridge(page)?.document() ?: return null
        fun live() = current() && generation == stamp && tab == page && lineAttachment() == attachment &&
            thread(page).pendingAsk(Instant.now()) == null && !activity.lineOffline()
        return CompanionTask("pages", activity.getString(R.string.line_group_ask)) task@{
            if (!live() || !canCompose() || groupSend != null) return@task
            val now = browser.groupSource(page.group, false) ?: return@task
            if (now.pages != source.pages) return@task
            val ask = GroupAsk(now.pages)
            val sheet = activity.groupQuestion(ask, attachment.assistant) send@{ words, accepted ->
                if (!live() || !canCompose() || groupSend != null) return@send
                val selected = accepted.map { CompanionTab(it.handle, page.group, it.address, it.title) }
                val sources = selected.map { target ->
                    val connection = bridge(target.copy(title = ""))
                    val doc = connection?.document()
                    if (connection == null || doc == null || access.captureRefusal(target) != null ||
                        !browser.allowsGroupRead(target.address)) {
                        status(R.string.line_group_changed)
                        return@send
                    }
                    GroupDocument(target, doc) { connection.prepare(target, CaptureRequest.Page(), null) }
                }
                val ongoing = GroupSend()
                groupSend = ongoing
                sending = true
                val stop = org.lemma.browser.approvals.look.LineButtons.button(activity,
                    activity.getText(R.string.line_menu_stop)) { stopGroup(page.group); hide() }
                addView(stop, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                    Gravity.END or Gravity.BOTTOM).apply { bottomMargin = insetBottom })
                ongoing.remove = { removeView(stop) }
                withdrawSheet()
                fun bound() = groupSend === ongoing && live() &&
                    browser.groupSource(page.group, false)?.pages == source.pages &&
                    selected.all { access.captureRefusal(it) == null && browser.allowsGroupRead(it.address) }
                fun finish(answer: CompanionAnswerRoute?) {
                    if (groupSend !== ongoing) return
                    val deliver = bound()
                    endGroupSend()
                    if (!deliver) return
                    if (answer != null) {
                        thread(page).liveReply = answer
                        thread(page).messages.add(CompanionMessage(question = words, page = page))
                    }
                    layoutPanel()
                    refreshContent()
                    if (answer == null) status(R.string.line_group_changed)
                }
                val until = android.os.SystemClock.elapsedRealtime() + 500
                fun focused() {
                    if (!bound()) return finish(null)
                    if (!activity.hasWindowFocus()) {
                        if (android.os.SystemClock.elapsedRealtime() >= until) return finish(null)
                        handler.postDelayed(::focused, 16)
                        return
                    }
                    ongoing.start(page, attachment, thread(page).topic, words, sources, read,
                        CompanionSender(transport, main, Instant::now), main,
                        { bound() && activity.hasWindowFocus() }, ::finish)
                }
                handler.post(::focused)
            }
            sheet.setOnDismissListener { if (chooser === sheet) chooser = null }
            chooser = sheet
            sheet.show()
        }
    }

    private fun endGroupSend() {
        val send = groupSend ?: return
        groupSend = null
        sending = false
        send.close()
    }

    private fun showPlanningAddMenu() {
        val route = drivePreparationTask(driveHost != null, ::showDriveSetup) ?: return
        if (!expanded || !ownerCanListen() || closed) return
        chooser?.dismiss()
        val dialog = companionAddMenu(activity, emptyList(), listOf(route), assistant = browser.assistant, onChip = {}, onTask = {
            if (!closed && expanded && ownerCanListen() && driveHost != null) it.run()
        })
        dialog.setOnDismissListener { if (chooser === dialog) chooser = null }
        chooser = dialog
        dialog.show()
    }

    private fun showDriveSetup() {
        val binding = driveHost ?: return
        if (closed || !expanded || !ownerCanListen() || showingDriveTask) return
        chooser?.dismiss()
        driveSetup?.dismiss()
        lateinit var dialog: Dialog
        val picker = SetupPicker().also { setupPicker = it }
        fun current() = !closed && expanded && dialog.isShowing &&
            (dialog as? LineSheet)?.acceptingInput != false && driveHost === binding && ownerCanListen()
        fun personal() = current() && browser.canReceivePersonalTab() && gecko?.session?.settings?.usePrivateMode != true
        val setup = DriveTaskSetup.view(activity, binding.operations, pickFile = { done ->
            picker.ask()
            binding.pickFile { file ->
                handler.post(picker::answered)
                done(file)
            }
        }, binding.viewSettings,
            stillOpen = ::current,
            abandon = binding.stopTask, recipient = browser.assistant, sheetHeading = lineLook,
            pickPart = binding.pickPart?.takeIf { lineLook && binding.stageReviewed != null }?.let { pick ->
                { name, task, keep, done ->
                    if (!personal()) done(null) else {
                        picker.ask()
                        pick(name, task, { personal() && keep() }) { file ->
                            handler.post(picker::answered)
                            done(file?.takeIf { personal() && keep() })
                        }
                    }
                }
            },
            stageReviewed = binding.stageReviewed?.takeIf { lineLook }?.let { stage ->
                { task, file, keep, done ->
                    val active = { personal() && keep() && dialog.window?.decorView?.hasWindowFocus() == true }
                    if (active()) stage(task, file, active, done) else done(null)
                }
            },
        ) { _, _, failed ->
            dialog.dismiss()
            if (failed > 0) Toast.makeText(activity, "$failed file(s) not staged.", Toast.LENGTH_LONG).show()
            if (!closed) refreshHeader()
        }
        dialog = if (lineLook) {
            val content = setup.getChildAt(0)
            setup.removeView(content)
            LineSheet(activity, "New task", content).apply {
                window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        } else v12SheetDialog(activity, V12Tokens.palette(activity), "New task",
            activity.getString(R.string.b45_close), setup, secure = true)
        dialog.setOnDismissListener { if (driveSetup === dialog) driveSetup = null }
        driveSetup = dialog
        dialog.show()
    }

    internal val lineTasks = if (!lineLook) null else LineTaskSource(read = {
        val binding = driveHost
        if (closed || binding == null || !browser.canReceivePersonalTab() || !ownerCanListen() ||
            gecko?.session?.settings?.usePrivateMode == true) null
        else runCatching { binding.snapshot()?.lineTask(stoppedTask) }.getOrNull()
    }, show = { openWith("", defaultContext = false) })

    private fun refreshDriveTask(now: Instant): Boolean {
        val binding = driveHost
        val snapshot = if (binding != null && ownerCanListen())
            runCatching { binding.snapshot() }.getOrNull()?.takeUnless { it.task == stoppedTask } else null
        if (snapshot == null) {
            val wasShowing = showingDriveTask
            drivePane?.clear(retire = binding == null)
            panel.taskSurface(binding != null, null)
            showingDriveTask = false
            if (wasShowing) layoutPanel()
            return false
        }
        if (!showingDriveTask) {
            // Do not leave the ordinary Companion listening while the task thread is open.
            deactivateAll()
            finishPicking()
            removeOverlay()
            localDrafts.clear()
            showingDriveTask = true
            if (sheetHeight == SheetHeight.PEEK) sheetHeight = SheetHeight.HALF
            layoutPanel()
        }
        val activeBinding = checkNotNull(binding)
        val pane = drivePane ?: DriveTaskPane(activity, activeBinding, { !closed && expanded && ownerCanListen() && driveHost === activeBinding },
            close = { hide() }) { task ->
            // Stop the authenticated task/session at the host boundary, never just the UI.
            if (driveHost === activeBinding && stoppedTask != task) {
                stoppedTask = task
                drivePane?.clear()
                deactivateAll()
                activeBinding.stopTask(task)
                refreshHeader()
            }
        }.also { drivePane = it }
        pane.render(snapshot, now)
        panel.taskSurface(true, pane)
        return true
    }

    private fun speakDraft() {
        val page = tab ?: return
        if (!composerV12 || !canCompose() || !ownerCanListen()) return
        val stamp = generation
        dismissKeyboard()
        launchCompanionSpeech(activity) { words ->
            syncPage()
            if (closed || !expanded || stamp != generation || page != tab || !canCompose()) return@launchCompanionSpeech
            val before = thread(page).draft
            thread(page).draft = (if (before.isBlank()) words else "$before $words").limitCharacters(QUESTION_LIMIT)
            panelDraft()
        }
    }

    private fun otherTabChoices(current: CompanionTab): List<CompanionTab> = if (composerV12) {
        companionOtherTabs(current, personalTabs()) { access.captureRefusal(it) == null }
    } else personalTabs().filter { it.id != current.id && access.captureRefusal(it) == null }

    private fun chooseOtherTab(current: CompanionTab) {
        val candidates = otherTabChoices(current)
        if (candidates.isEmpty()) return status(R.string.companion_pick_failed)
        choose(activity.getString(R.string.companion_tab), candidates.map { it.title.ifBlank { it.address } }) { index ->
            val choice = candidates[index]
            if (composerV12 && (current != tab || !canCompose() || access.captureRefusal(current) != null ||
                    otherTabChoices(current).none { it.id == choice.id && it.address == choice.address })) return@choose
            val loaded = sessions.values.mapNotNull(Session::tab).firstOrNull {
                it.id == choice.id && it.address == choice.address && (!composerV12 || it.group == current.group)
            }
            if (loaded != null) prepare(loaded, CompanionChip.ANOTHER_TAB, CaptureRequest.Page())
            else loadOtherTab(current, choice.id)
        }
    }

    private fun tabGroups(): Map<String, String> = runCatching {
        groupStore?.readSnapshot()?.tabs?.associate { it.id to (it.groupId ?: "ungrouped") }
    }.getOrNull().orEmpty()

    private fun groupForTab(id: String, groups: Map<String, String>): String =
        host.groupForTab?.invoke(id) ?: groups[id] ?: "tab:$id"

    private fun personalTabs(): List<CompanionTab> {
        host.personalTabs?.let { return it() }
        val tabs = omnibox?.personalTabs() ?: return sessions.values.mapNotNull(Session::tab)
        val groups = tabGroups()
        return tabs.mapNotNull { tab ->
            tab.address?.let { CompanionTab(tab.id, groupForTab(tab.id, groups), it, tab.title) }
        }
    }

    private fun selectTab(id: String): Boolean = host.selectPersonalTab?.invoke(id) ?: (omnibox?.selectPersonalTab(id) == true)

    private fun loadOtherTab(origin: CompanionTab, target: String) {
        if (!canCompose()) return
        val read = AlternateRead(origin, target)
        alternate = read
        preparing = true
        enforceVisibility()
        status(R.string.companion_picking)
        if (!selectTab(target)) {
            finishAlternate()
            return status(R.string.companion_pick_failed)
        }
        val deadline = android.os.SystemClock.elapsedRealtime() + 10_000
        fun readPage() {
            syncPage()
            if (alternate !== read || closed) return
            val source = gecko?.session?.let(sessions::get)?.takeIf { it.tab?.id == target }
            val page = source?.tab
            val refused = page?.let {
                if (composerV12 && it.group != origin.group) CaptureRefusal.UNAVAILABLE else access.captureRefusal(it)
            }
            if (refused != null) {
                finishAlternate()
                status(CaptureRefused(refused), R.string.companion_pick_failed)
            } else if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                finishAlternate()
                status(R.string.companion_pick_failed)
            } else if (source == null || page == null || !source.bridge.isReady) {
                handler.postDelayed(::readPage, 120)
            } else {
                source.bridge.prepare(page, CaptureRequest.Page(), null).whenCompleteAsync({ draft, failure ->
                    if (alternate !== read || closed) return@whenCompleteAsync
                    if (failure != null && android.os.SystemClock.elapsedRealtime() < deadline) {
                        handler.postDelayed(::readPage, 120)
                        return@whenCompleteAsync
                    }
                    finishAlternate()
                    if (failure != null || tab != origin || (composerV12 &&
                            (access.captureRefusal(origin) != null || draft.page.group != origin.group ||
                                otherTabChoices(origin).none { it.id == draft.page.id && it.address == draft.page.address }))) {
                        status(failure, R.string.companion_pick_failed)
                    } else putChip(CompanionChip.ANOTHER_TAB, listOf(draft))
                }, main)
            }
        }
        readPage()
    }

    private fun finishAlternate() {
        val read = alternate ?: return
        alternate = null
        preparing = false
        val selected = browser.selectedPersonalTab()?.id
        if (selected == null || selected == read.target) selectTab(read.origin.id)
        syncPage()
        enforceVisibility()
    }

    private fun chooseFile(page: CompanionTab) {
        val picker = host.pickFile ?: return status(R.string.companion_pick_failed)
        choose(activity.getString(R.string.companion_file), listOf(
            activity.getString(R.string.companion_photo), activity.getString(R.string.companion_pdf),
        )) { index ->
            if (!canCompose()) return@choose
            val which = if (index == 0) CompanionFilePicker.PHOTO else CompanionFilePicker.PDF
            val request = generation
            picker(which) { uri ->
                handler.post {
                    if (uri != null && request == generation && page == tab && canCompose()) prepareFile(page, uri, request)
                }
            }
        }
    }

    private fun prepareFile(page: CompanionTab, uri: Uri, request: Long) {
        access.captureRefusal(page)?.let { return status(CaptureRefused(it), R.string.companion_pick_failed) }
        val slots = COMPANION_MAX_ATTACHMENTS - chips.filterKeys { it != CompanionChip.FILE }.values.sumOf { it.size }
        preparing = true
        status(R.string.companion_picking)
        CompletableFuture.supplyAsync({ CompanionFiles.prepare(activity.applicationContext, page, uri, slots, access) }, io)
            .whenCompleteAsync({ drafts, failure ->
                if (request != generation || closed) return@whenCompleteAsync
                preparing = false
                if (failure == null && access.captureRefusal(page) == null) putChip(CompanionChip.FILE, drafts)
                else status(failure?.cause ?: failure, R.string.companion_pick_failed)
            }, main)
    }

    private fun chooseElement(chip: CompanionChip, source: String? = null, link: Boolean = false) {
        val page = tab ?: return
        val gecko = gecko ?: return
        val bridge = bridge(page) ?: return status(R.string.companion_pick_failed)
        if (!canCompose() || access.captureRefusal(page) != null) return
        val kind = when (chip) {
            CompanionChip.IMAGE -> "image"
            CompanionChip.VIDEO_MOMENT -> "video"
            else -> if (link) "link" else "element"
        }
        fun pick(entry: PickerEntry) {
            val request = when (chip) {
                CompanionChip.IMAGE -> CaptureRequest.Image(entry.id)
                CompanionChip.VIDEO_MOMENT -> CaptureRequest.Video(entry.id)
                else -> CaptureRequest.Element(entry.id)
            }
            prepare(page, chip, request, displayName = entry.name.takeIf { composerV12 })
        }
        beginPicking()
        val request = generation
        bridge.picker(page, kind, source).whenCompleteAsync({ map, failure ->
            if (request != generation || !picking || closed) return@whenCompleteAsync
            if (failure != null || map.entries.isEmpty()) {
                finishPicking()
                if (failure == null) emptyPick(chip) else prepareFailed(failure, chip, page) { chooseElement(chip, source, link) }
            } else if (source != null && map.entries.size == 1) {
                finishPicking()
                pick(map.entries.single())
            } else if (activity.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true) {
                choose(activity.getString(R.string.companion_pick_element), map.entries.map(PickerEntry::name),
                    onDismiss = ::finishPicking) { index -> pick(map.entries[index]) }
            } else {
                val view = CompanionOverlay(activity, map, pick = { entry ->
                    finishPicking()
                    if (entry != null && request == generation) pick(entry)
                })
                showOverlay(gecko, view)
            }
        }, main)
    }

    private fun chooseArea() {
        val page = tab ?: return
        val view = gecko ?: return
        if (!canCompose() || access.captureRefusal(page) != null) return
        beginPicking()
        val stamp = generation
        showOverlay(view, CompanionOverlay(activity, draw = { area: CompanionRect? ->
            finishPicking()
            if (area != null && stamp == generation) prepare(page, CompanionChip.AREA, CaptureRequest.Area(area))
        }))
    }

    private fun prepare(page: CompanionTab, chip: CompanionChip, request: CaptureRequest, quiet: Boolean = false,
                        displayName: String? = null) {
        val current = tab ?: return
        val refusal = access.captureRefusal(current) ?: access.captureRefusal(page)
        if (refusal != null) {
            status(CaptureRefused(refusal), R.string.companion_pick_failed)
            return
        }
        val bridge = bridge(page) ?: return if (quiet) Unit else status(R.string.companion_pick_failed)
        if (!expanded || sending || preparing || closed) return
        preparing = true
        if (!quiet) status(R.string.companion_picking)
        val stamp = generation
        val view = gecko?.takeIf { it.session === bridge.session }
        bridge.prepare(page, request, view).whenCompleteAsync({ draft, failure ->
            if (stamp != generation || !expanded || closed) return@whenCompleteAsync
            preparing = false
            if (failure != null || access.captureRefusal(page) != null) {
                if (quiet) panelDraft()
                else if (failure == null) status(failure, R.string.companion_pick_failed)
                else prepareFailed(failure, chip, page) { prepare(page, chip, request, displayName = displayName) }
                return@whenCompleteAsync
            }
            if (composerV12 && chip == CompanionChip.ANOTHER_TAB &&
                otherTabChoices(current).none { it.id == page.id && it.address == page.address }) {
                status(R.string.companion_pick_failed)
                return@whenCompleteAsync
            }
            if (chip == CompanionChip.SELECTION) {
                selection = page to draft
            }
            putChip(chip, listOf(draft), displayName)
        }, main)
    }

    /**
     * B45: Add context could not prepare an attachment. Say why in plain words and offer the way on: Selection with
     * nothing selected guides to selecting text or adding the whole page; the rest offer Try again.
     */
    private fun prepareFailed(failure: Throwable, chip: CompanionChip, page: CompanionTab, retry: () -> Unit) {
        // Area can wrap an inner proof refusal in "end". Report only a known
        // stage in debug builds. No messages, paint counters or page data.
        if (chip == CompanionChip.AREA &&
            activity.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        ) {
            val stage = generateSequence(failure) { it.cause }.take(10)
                .filterIsInstance<CaptureRefused>().mapNotNull { it.stage }.lastOrNull()
            val category = when (stage) {
                "document", "classifier", "cover-unavailable", "plan", "viewport", "node-limit", "cover-insert",
                "event", "layout", "mutated", "timeout", "paint-pending", "seal", "transaction", "retired",
                "capture-error", "begin", "end", "mask-coverage", "not-ready", "too-large" -> stage
                else -> "unavailable"
            }
            android.util.Log.w("B48", "Area capture refused at $category")
        }
        val reason = refusedOf(failure)?.refusal
        if (reason == CaptureRefusal.NEVER_ASK || reason == CaptureRefusal.LIMIT || reason == CaptureRefusal.PRIVATE) {
            return status(failure, R.string.companion_pick_failed)
        }
        val why = prepareFailure(failure, chip)
        val words = activity.getString(why.message)
        val choices = if (why == PrepareFailure.NO_SELECTION) arrayOf(
            activity.getString(R.string.b45_use_page) to { prepare(page, CompanionChip.WHOLE_PAGE, CaptureRequest.Page()) },
            activity.getString(R.string.b45_add_context) to { chooseChip() },
        ) else arrayOf(activity.getString(R.string.b45_try_again) to retry)
        hasStatus = true
        panel.failure(words, activity.getString(why.title), words, *choices)
        panelDraft()
    }

    /** The picker found nothing of the kind asked for (no image, no video) on this page. */
    private fun emptyPick(chip: CompanionChip) {
        val words = activity.getString(when (chip) {
            CompanionChip.IMAGE -> R.string.b45_pick_none_image
            CompanionChip.VIDEO_MOMENT -> R.string.b45_pick_video
            else -> R.string.b45_pick_none_element
        })
        hasStatus = true
        panel.failure(words, activity.getString(R.string.b45_pick_failed_title), words)
        panelDraft()
    }

    private fun putChip(chip: CompanionChip, drafts: List<CaptureDraft>, displayName: String? = null) {
        if (video?.active == true) return
        if (drafts.any { draft -> access.captureRefusal(draft.page) != null || CompanionWire.captureUrl(draft.kind, draft.safeUrl) == null
            }
        ) return status(R.string.companion_pick_failed)
        if (!localDrafts.stage(chip, drafts)) {
            status(R.string.companion_limits)
        } else {
            chipNames.remove(chip)
            if (composerV12 && displayName != null) chipNames[chip] = displayName
            panelChips()
            status(null)
        }
    }

    private fun canCompose(): Boolean =
        expanded && !closed && !showingDriveTask && !sending && !preparing && penWindow == null && access.refusal(tab) == null

    private fun otherTabChipsAllowed(page: CompanionTab): Boolean = !composerV12 ||
        chips[CompanionChip.ANOTHER_TAB].orEmpty().all { draft ->
            draft.page.group == page.group && otherTabChoices(page).any { it.id == draft.page.id && it.address == draft.page.address }
        }

    private fun sendQuestion(destination: LineDestination? = null) {
        val reviewing = video?.active == true
        syncPage(refreshGroups = true)
        val page = tab ?: return
        if (access.refusal(page) != null) return refreshHeader()
        if (!canCompose() || !ownerCanListen()) return
        if (!otherTabChipsAllowed(page)) return status(R.string.companion_pick_failed)
        if (sheetHeight == SheetHeight.PEEK && chips.isNotEmpty()) {
            changeHeight(SheetHeight.HALF)
            return
        }
        val thread = thread(page)
        if (v12Look && thread.pendingAsk(Instant.now()) != null) return
        val question = localDrafts.question(thread.draft)
        if (!validQuestion(question)) return
        // No hand-off, implicit recipient or words-only route for a video selection.
        val batch = if (reviewing) {
            if (destination == null || !inlineVideo || !hasWindowFocus() || !panel.isShown) return
            video?.accepted(page, chips.values.flatten()) ?: return
        } else null
        // An ordinary Personal draft cannot implicitly issue a code or start a hand-off.
        val useCalls = lineLook && host.calls != null && !localDrafts.handOff
        if (useCalls && destination == null && thread.presence.current(Instant.now()) !is CompanionPresence.Listening) {
            chooseAssistant()
            return
        }
        if (destination != null) {
            if (destination != mountedDestination || !destination.accepts(page, lineAttachment(), Instant.now()) ||
                host.transport == null || activity.lineOffline()) return refreshHeader()
        }
        if (host.transport == null) return handOffToClaude(page, thread, question, chips.values.flatten(), chips.keys.toList())
        val draftRevision = thread.draftRevision
        val drafts = chips.values.flatten()
        val labels = chips.keys.toList()
        val attachmentLabels = if (v12Look) sentAttachmentLabels(activity, chips) else emptyMap()
        val attached = localDrafts.attachment(thread.presence.current(Instant.now()))
        if (destination != null && attached != destination.listener) return refreshHeader()
        val stamp = generation
        val topic = thread.topic
        val availableTabs = if (v12Look) personalTabs() else emptyList()
        val tabs = if (v12Look) turnTabs(page, availableTabs, access) else null
        val sentTabs = if (tabs == null) emptyList() else tabs.mapNotNull { item ->
            if (item.active) page.copy(title = item.title)
            else availableTabs.singleOrNull { it.id == item.tabRef }
        }
        val route = CompanionAnswerRoute(topic, page, emptyMap(), sentTabs).from(drafts)
        if (tabs != null && tabs.count(CompanionTurnTab::active) != 1) return status(R.string.companion_send_failed)
        fun stillAllowed(): Boolean {
            syncPage()
            return !closed && sending && expanded && stamp == generation && topic == thread.topic &&
                (batch == null || video?.accepted(page, drafts) === batch) &&
                (destination == null || destination == mountedDestination && destination.accepts(tab, lineAttachment(), Instant.now())) &&
                tab == page && ownerCanListen() && access.refusal(page) == null &&
                (tabs == null || tabs == turnTabs(page, personalTabs(), access)) &&
                otherTabChipsAllowed(page) && drafts == chips.values.flatten() && drafts.all { draft ->
                    access.captureRefusal(draft.page) == null && bridge(draft.page) != null
                } && (attached == null ||
                    (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment == attached)
        }
        sending = true
        if (attached != null) {
            val previous = thread.liveReply?.takeIf { it.topic == topic }?.sources.orEmpty()
            thread.liveReply = route.copy(sources = previous + route.sources)
        }
        panelDraft()
        status(R.string.companion_sending)
        dismissKeyboard()
        val marks = pageMarks
        val prepared = attached?.let { marks?.prepareSend(it, drafts) } ?: CompletableFuture.completedFuture(Unit)
        val label = bridge(page)?.label(page)?.exceptionally { PageLabel("", "") }
            ?: CompletableFuture.completedFuture(PageLabel("", ""))
        label.thenComposeAsync({ source ->
            check(stillAllowed())
            prepared.thenComposeAsync({
                check(stillAllowed())
                localDrafts.send(page, question, attached, source, onCapturesSent = { captures ->
                    if (attached != null && stillAllowed()) marks?.shared(attached, captures)
                }, tabs = tabs, stillAllowed = ::stillAllowed).thenApply { sent -> sent to source }
            }, main)
        }, main).whenCompleteAsync({ completed, requestFailure ->
            val sent = completed?.first
            val persistenceFailure = if (sent is SendResult.HandOff) runCatching {
                handOffs.remember(sent.turn, page, checkNotNull(completed).second, Instant.now())
            }.exceptionOrNull() else null
            val failure = requestFailure ?: persistenceFailure
            if (closed) return@whenCompleteAsync
            if (batch != null && (stamp != generation || !expanded || video?.accepted(page, drafts) !== batch))
                return@whenCompleteAsync
            if (failure == null && sent is SendResult.HandOff) thread.rememberHandOff(sent.turn.code, route)
            if (topic != thread.topic) return@whenCompleteAsync
            if (failure == null) {
                thread.messages.add(CompanionMessage(question = question, page = page, chips = labels,
                    drawingPreview = if (v12Look) sentDrawingPreview(drafts) else null,
                    attachmentLabels = attachmentLabels))
                if (thread.draftRevision == draftRevision) thread.draft = ""
                if (sent is SendResult.HandOff) {
                    thread.pendingLaunches[page] = sent.turn
                }
            }
            if (stamp != generation || tab != page || !expanded) {
                if (failure == null && expanded && tab == page) refreshContent()
                return@whenCompleteAsync
            }
            sending = false
            if (batch == null && !useCalls && destination == null && failure != null && persistenceFailure == null &&
                handoffFallbackApplies(failure) && access.refusal(page) == null) {
                // B45: Lemma could not carry the question. It still reaches Claude, through the hand-off link.
                handOffToClaude(page, thread, question, drafts, labels)
                return@whenCompleteAsync
            } else if (failure != null) {
                if (destination != null && destination == mountedDestination && persistenceFailure == null) {
                    status(null)
                    panel.noReply()
                } else status(failure,
                    if (persistenceFailure != null) R.string.companion_turn_save_failed else R.string.companion_send_failed)
            } else {
                if (batch != null) video?.finish()
                localDrafts.clear(discardQuestion = false)
                panelChips()
                refreshMessages()
                status(null)
                if (sent is SendResult.HandOff) reopenTurn()
            }
            panelDraft()
        }, main)
    }

    /**
     * B45: Send to Claude without Lemma's own transport: the question, the page title and address and the text of the
     * attachments go to Claude through the host's hand-off link (the link of the Ask provider when the host has none).
     */
    private fun handOffToClaude(page: CompanionTab, thread: CompanionThread, question: String, drafts: List<CaptureDraft>,
        labels: List<CompanionChip>) {
        if (!canCompose() && !sending) return
        val stamp = generation
        val topic = thread.topic
        val draftRevision = thread.draftRevision
        sending = true
        panelDraft()
        status(R.string.companion_sending)
        dismissKeyboard()
        val label = bridge(page)?.label(page)?.exceptionally { PageLabel("", "") } ?: CompletableFuture.completedFuture(PageLabel("", ""))
        label.whenCompleteAsync({ source, _ ->
            if (closed || stamp != generation || topic != thread.topic) return@whenCompleteAsync
            sending = false
            if (composerV12 && !otherTabChipsAllowed(page)) return@whenCompleteAsync status(R.string.companion_pick_failed)
            val prompt = handoffPrompt(question, PageLabel(source?.url ?: page.address, source?.title ?: page.title), drafts)
            val outcome = openHandoff(prompt, host.openChat, { link ->
                activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(link))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE))
                true
            }, AskProvider.CLAUDE::draft)
            if (outcome == HandoffOutcome.FAILED) {
                hasStatus = true
                panel.failure(activity.getString(R.string.companion_send_failed), activity.getString(R.string.b45_send_failed_title),
                    activity.getString(R.string.b45_send_failed_detail),
                    activity.getString(R.string.b45_open_claude) to { handOffToClaude(page, thread, question, drafts, labels) })
                panelDraft()
                return@whenCompleteAsync
            }
            thread.messages.add(CompanionMessage(question = question, page = page, chips = labels))
            if (thread.draftRevision == draftRevision) thread.draft = ""
            if (tab == page && expanded) {
                localDrafts.clear(discardQuestion = false)
                panelChips()
                refreshMessages()
                status(R.string.b45_opened_claude)
            }
            panelDraft()
        }, main)
    }

    private fun reopenTurn() {
        val page = tab ?: return
        if (access.refusal(page) != null) return
        val thread = thread(page)
        val turn = thread.pendingLaunches[page]?.takeIf { it.expiresAt > Instant.now() } ?: return
        val prompt = activity.getString(R.string.companion_prompt, turn.code)
        val opened = runCatching { host.openChat(prompt) }.getOrDefault(false)
        if (opened) {
            thread.pendingLaunches.remove(page)
            status(null)
        } else {
            hasStatus = true
            panel.status(activity.getString(R.string.companion_needs_chat))
        }
        refreshHeader()
    }

    private fun keepHere() {
        if (localDrafts.handOff) return
        syncPage(refreshGroups = true)
        val transport = host.transport ?: return keepFailed()
        val page = tab ?: return
        if (!canCompose() || !ownerCanListen()) return
        val stamp = generation
        val thread = thread(page)
        val existing = thread.attachOffer?.takeIf { it.expiresAt > Instant.now() }
        if (existing != null) return attachCode(existing)
        val request = runCatching { transport.offerAttachCode(page.group) }.getOrElse {
            keepFailed()
            return
        }
        request.whenCompleteAsync({ offer, failure ->
            if (stamp != generation || !canCompose() || !ownerCanListen()) return@whenCompleteAsync
            if (failure != null || offer == null || offer.expiresAt <= Instant.now() || !CompanionWire.validCode(offer.code)) {
                keepFailed()
            } else {
                thread.attachOffer = offer
                attachCode(offer)
            }
        }, main)
    }

    private fun attachCode(offer: CompanionAttachOffer) {
        hasStatus = true
        panel.attachCode(activity.getString(R.string.companion_attach_code, offer.code), offer.code)
    }

    /** B45: Keep Claude here could not start. The earlier look keeps its one line; v12 explains and offers the way on. */
    private fun keepFailed() {
        hasStatus = true
        panel.failure(activity.getString(R.string.ask_chat_unavailable), activity.getString(R.string.b45_keep_failed_title),
            activity.getString(R.string.b45_keep_failed_detail), activity.getString(R.string.b45_try_again) to { keepHere() })
        panelDraft()
    }

    private fun enforceVisibility() {
        val visible = ownerCanListen()
        if (lastVisibility != visible) {
            lastVisibility = visible
            runCatching { host.transport?.ownerVisibility(visible) }
        }
        if (!visible) {
            cameraLook?.close()
            callChooser?.retire()
            whoSheet?.dismiss()
            withdrawSheet()
            clearRecipient()
            if (alternate != null && ownerInForeground()) return
            val cancelOffer = bubble || activity.isInPictureInPictureMode || activity.isFinishing || deviceLocked()
            threads.keys.toList().forEach { stopGroup(it, cancelOffer) }
            drivePane?.clear(retire = false)
            if (!setupPicker.covers(resumed = ownerVisible, ended = cancelOffer)) driveSetup?.dismiss()
            panel.taskSurface(false, null)
            showingDriveTask = false
        } else {
            setupPicker.returned()
            if (access.refusal(tab) != null) tab?.group?.let(::stopGroup) else activatePending()
        }
    }

    private fun ownerCanListen(): Boolean =
        alternate == null && ownerInForeground()

    private fun ownerInForeground(): Boolean =
        ownerVisible && !bubble && !activity.isInPictureInPictureMode && isShown &&
            windowVisibility == VISIBLE && !activity.isFinishing && !deviceLocked()

    private fun deviceLocked(): Boolean =
        activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun deactivateAll() {
        callChooser?.retire()
        whoSheet?.dismiss()
        clearRecipient()
        lastVisibility = false
        runCatching { host.transport?.ownerVisibility(false) }
        threads.keys.toList().forEach(::stopGroup)
    }

    private fun stopGroup(group: String, cancelOffer: Boolean = true) {
        if (group == tab?.group && (cancelOffer || video?.reviewing == true)) video?.cancel()
        if (group == tab?.group) { endGroupSend(); endPen(); retireMark(); clearRecipient() }
        if (group == pageMarks?.tab?.group) pageMarks?.stop()
        val thread = threads[group] ?: return
        val active = thread.presence.deactivate(Instant.now())
        val pending = thread.pendingAttachment.takeIf { cancelOffer }
        if (cancelOffer || active != null) {
            thread.pendingAttachment = null
            thread.attachOffer = null
        }
        if (active != null) runCatching { host.transport?.stop(group, active) }
        if (pending != null && pending != active) runCatching { host.transport?.stop(group, pending) }
    }

    private fun activatePending() {
        val page = tab ?: return
        if (!ownerCanListen() || access.refusal(page) != null) return
        val thread = thread(page)
        val pending = thread.pendingAttachment ?: return
        thread.pendingAttachment = null
        thread.attachOffer = null
        thread.presence.confirmed(pending, Instant.now())
        status(null)
    }

    private fun onEvent(event: CompanionEvent) {
        if (closed) {
            if (event is CompanionEvent.ViewStep) event.result(ViewRefusal.DENIED.wireResult)
            return
        }
        val thread = threads.getOrPut(event.group, ::CompanionThread)
        when (event) {
            is CompanionEvent.ViewStep -> receiveViewStep(event)
            is CompanionEvent.Attachment -> {
                val eligible = event.group == tab?.group && access.refusal(tab) == null
                val offered = thread.attachOffer?.expiresAt?.let { it > Instant.now() } == true
                if (event.state != null && !ownerVisible && eligible && offered && !bubble &&
                    activity.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
                ) {
                    // The owner is in Claude entering the code. No event is shown or sent
                    // until the owner returns to this same eligible browser group.
                    thread.pendingAttachment = event.state
                    return
                }
                if (event.state == null && event.ended != null) {
                    val active = (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
                    if (thread.pendingAttachment == event.ended) thread.pendingAttachment = null
                    if (active != event.ended) return
                }
                if (event.state == null) thread.pendingAttachment = null
                val previous = (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
                thread.presence.confirmed(event.state, Instant.now())
                val confirmed = (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
                if (previous != confirmed && event.group == tab?.group) {
                    if (previous != null && !previous.sameViewSession(confirmed)) pageMarks?.attachmentChanged()
                    if (penWindow?.lookingAway != true) pageMarks?.refresh()
                }
                if (!ownerInForeground() || !eligible) stopGroup(event.group)
                else if (event.state != null && thread.presence.current(Instant.now()) is CompanionPresence.Listening) {
                    thread.attachOffer = null
                    status(null)
                }
                refreshHeader()
            }
            is CompanionEvent.Say -> {
                val answer = runCatching {
                    val step = JSONObject(event.stepJson)
                    if (v12Look) CompanionWire.readConversationSay(step) else CompanionWire.readSay(step)
                }.getOrNull() ?: return
                val turn = event.turnCode
                if (turn != null) {
                    if (event.sessionId != null) return
                    val pending = runCatching { handOffs.find(event.group, turn, Instant.now()) }.getOrNull() ?: return
                    if (access.refusal(pending.page) != null || !pinningHandOffs.add(pending)) return
                    val page = thread.receiveHandOff(turn, answer, pending.page) { access.refusal(it) == null }
                    val launchPage = thread.pendingLaunches.entries.firstOrNull { it.value.code == turn }?.key
                    if (launchPage != null) {
                        thread.pendingLaunches.remove(launchPage)
                        if (launchPage == tab) status(null)
                    }
                    pinAnswer(pending.page, answer, true, null, pending)
                    if (page != null && page.group == tab?.group) refreshMessages()
                    return
                }
                val active = (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
                if (active == null || active.sessionId != event.sessionId || !ownerCanListen()) return
                val route = thread.liveReply?.takeIf { it.topic == thread.topic }
                    ?: tab?.takeIf { v12Look && answer.ask != null && it.group == event.group }
                        ?.let { CompanionAnswerRoute(thread.topic, it, emptyMap()) } ?: return
                if (access.refusal(route.page) != null) return
                thread.receive(answer, route, askAttachment = if (v12Look) active else null)
                if (route.page.group == tab?.group) refreshMessages()
            }
        }
    }

    private fun receiveViewStep(event: CompanionEvent.ViewStep) {
        syncPage()
        val page = tab
        val marks = pageMarks
        val active = (threads[event.group]?.presence?.current(Instant.now()) as? CompanionPresence.Listening)?.attachment
        val refused = when {
            closed || page == null || marks?.tab != page || !ownerCanListen() || page.id != event.tabId ||
                page.group != event.group || active == null || active.sessionId != event.sessionId ||
                active.version != event.attachmentVersion -> ViewRefusal.DENIED
            access.refusal(page) == CaptureRefusal.NEVER_ASK -> ViewRefusal.NEVER_ASK
            else -> null
        }
        if (refused != null || marks == null || active == null) {
            event.result((refused ?: ViewRefusal.DENIED).wireResult)
            return
        }
        val step = runCatching { JSONObject(event.stepJson) }.getOrNull()
        if (step == null) event.result(ViewRefusal.REGION.wireResult)
        else if (step.optString("kind") == "guide") {
            val window = penWindow
            val state = marks.pageState()
            if (window == null || !lineLook || window.lookingAway || !state.viewAllowed || state.inputPermit == null ||
                state.privateTab || state.approvalWaiting || state.sheetOpen || active != lineAttachment()) {
                event.result(ViewRefusal.DENIED.wireResult)
                return
            }
            val decoded = ViewStepWire.decode(step)
            val guide = (decoded as? ViewStepDecode.Valid)?.step as? ViewStep.Guide
            if (guide == null) event.result(ViewRefusal.REGION.wireResult)
            else event.result(window.receive(guide)?.wireResult ?: "applied")
        } else if (penWindow != null || groupSend != null) event.result(ViewRefusal.DENIED.wireResult)
        else marks.applyViewStep(step, active).whenCompleteAsync({ result, _ ->
            if (result != null && result.refusal == null && step.optString("kind") == "annotate" &&
                tab == page && lineAttachment() == active) {
                retireMark()
                refreshMessages()
            }
            event.result(result?.wireResult ?: ViewRefusal.REGION.wireResult)
        }, main)
    }

    private fun savedAnswer(page: CompanionTab, answer: CompanionSay): AskSayAnswer {
        val sourceUrl = webUri(page.address)?.let(::localPageAddress)
        return AskSayAnswer(answer.text, answer.references.take(50).map { reference ->
            AskSource("[${reference.number}]" + reference.quote?.takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty())
        },
            page.title.takeIf(String::isNotBlank), sourceUrl)
    }

    private fun pinAnswer(page: CompanionTab, answer: CompanionSay, auto: Boolean, button: Button?, handOff: PendingHandOff? = null) {
        val stored = savedAnswer(page, answer)
        button?.isEnabled = false
        pins.run({
            setPinned(stored, auto || stored !in list()).also { pinned ->
                if (pinned && handOff != null) handOffs.remove(handOff, Instant.now())
            }
        }) { result ->
            if (handOff != null) pinningHandOffs.remove(handOff)
            if (!closed) {
                button?.isEnabled = true
                result.onSuccess { pinned -> button?.setText(if (pinned) R.string.ask_unpin else R.string.ask_pin) }
                    .onFailure { status(R.string.companion_pin_failed) }
            }
        }
    }

    private fun linkTarget(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>): CompanionLinkTarget? {
        val current = tab ?: return null
        if (!v12Look || current.group != page.group || access.refusal(current) != null || access.refusal(page) != null) return null
        val live = personalTabs()
        val seconds = link.seekSeconds
        val original = sent.filter { if (link.tabRef != null) it.id == link.tabRef else it.address == link.url }.singleOrNull()
        val candidate = live.singleOrNull { it.id == original?.id }
        val canSeek = seconds != null && candidate != null && access.refusal(candidate) == null &&
            canSeekLink(candidate, seconds)
        return resolveConversationLink(link, current.group, sent, live, access,
            canReopen = { originalTab -> seconds == null && canReopenLink(originalTab) }, canSeek = canSeek)
    }

    private fun canSeekLink(target: CompanionTab, seconds: Double): Boolean =
        if (host.canSeekPersonalTab != null || host.seekPersonalTab != null) {
            host.seekPersonalTab != null && host.canSeekPersonalTab?.invoke(target, seconds) == true
        } else browser.canSeekPersonalTab(target.id, target.address, seconds)

    private fun canReopenLink(target: CompanionTab): Boolean =
        if (host.canReopenPersonalTab != null || host.reopenPersonalTab != null) {
            host.reopenPersonalTab != null && host.canReopenPersonalTab?.invoke(target) == true
        } else host.groupForTab == null && host.personalTabs == null &&
            browser.canReopenPersonalTab(target.id, target.address, target.group)

    private fun reopenLink(target: CompanionTab): Boolean =
        host.reopenPersonalTab?.invoke(target) ?: browser.reopenPersonalTab(target.id, target.address, target.group)

    private fun seekLink(target: CompanionTab, seconds: Double): Boolean {
        syncPage(refreshGroups = true)
        val selected = tab ?: return false
        if (selected.id != target.id || selected.address != target.address || selected.group != target.group ||
            access.refusal(selected) != null || !canSeekLink(target, seconds)) return false
        return host.seekPersonalTab?.invoke(target, seconds) ?: browser.seekPersonalTab(target.id, target.address, seconds)
    }

    private fun openConversationLink(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>) {
        syncPage(refreshGroups = true)
        if (closed || !expanded || !ownerInForeground()) return
        val target = linkTarget(page, link, sent) ?: return status(R.string.companion_reference_missing)
        fun open(confirmed: Boolean) {
            syncPage(refreshGroups = true)
            if (closed || !expanded || !ownerInForeground()) return
            val fresh = linkTarget(page, link, sent) ?: return status(R.string.companion_reference_missing)
            if (fresh != target || fresh.outside && !confirmed) return status(R.string.companion_reference_missing)
            val opened = if (fresh.closed) reopenLink(fresh.tab)
                else selectTab(fresh.tab.id) && (link.seekSeconds?.let { seekLink(fresh.tab, it) } ?: true)
            if (!opened) status(R.string.companion_reference_missing)
        }
        if (target.outside) V12AlertBuilder(activity)
            .setTitle(R.string.b47e_outside_group)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.b47e_open_tab) { _, _ -> open(true) }.show()
        else open(false)
    }

    /** Read only decisions belonging to the tab being replaced, not its group peers. */
    internal fun hasPendingDecision(tabId: String): Boolean? {
        if (closed || Looper.myLooper() != Looper.getMainLooper()) return null
        val now = Instant.now()
        return threads.values.any { it.hasPendingDecision(tabId, now) }
    }

    /** Called after the other browser has admitted the replacement, never on Stay. */
    internal fun cancelPendingDecision(tabId: String) {
        val now = Instant.now()
        threads.values.forEach { it.cancelPendingDecision(tabId, now) }
        refreshMessages()
        panelDraft()
    }

    private fun canReply(message: CompanionMessage): Boolean {
        val current = tab ?: return false
        val ask = message.answer?.ask ?: return false
        val source = message.page ?: return false
        val thread = threads[source.group] ?: return false
        val attachment = message.askAttachment ?: return false
        val now = Instant.now()
        return v12Look && !closed && expanded && !sending && !preparing && ownerCanListen() &&
            current.group == source.group && access.refusal(current) == null && access.refusal(source) == null &&
            thread.pendingAsk(now) == message && ask.id !in thread.answeringAsks &&
            (thread.presence.current(now) as? CompanionPresence.Listening)?.attachment == attachment
    }

    private fun replyToAsk(message: CompanionMessage, reply: String, destination: LineDestination? = null) {
        syncPage(refreshGroups = true)
        if (!canReply(message)) return
        if (mountedDestination != null && activity.lineOffline()) return refreshHeader()
        val page = tab ?: return
        val ask = message.answer?.ask ?: return
        if (!ask.accepts(reply, Instant.now())) return
        val attachment = message.askAttachment ?: return
        val sender = replySender ?: return
        val thread = thread(page)
        val topic = thread.topic
        val stamp = generation
        val availableTabs = personalTabs()
        val tabs = turnTabs(page, availableTabs, access)
        if (tabs.count(CompanionTurnTab::active) != 1) return status(R.string.companion_send_failed)
        val previous = thread.liveReply
        val draftRevision = thread.draftRevision
        val route = CompanionAnswerRoute(topic, page, previous?.sources.orEmpty(), tabs.mapNotNull { item ->
            if (item.active) page.copy(title = item.title)
            else availableTabs.singleOrNull { it.id == item.tabRef }
        })
        thread.liveReply = route
        thread.answeringAsks.add(ask.id)
        sending = true
        panelDraft()
        dismissKeyboard()
        fun stillAllowed(): Boolean {
            syncPage()
            return !closed && expanded && sending && stamp == generation && thread.topic == topic &&
                tab == page && ownerCanListen() && access.refusal(page) == null &&
                (destination == null || destination == mountedDestination &&
                    destination.accepts(tab, lineAttachment(), Instant.now())) &&
                ask.id in thread.answeringAsks && thread.pendingAsk(Instant.now()) == message &&
                tabs == turnTabs(page, personalTabs(), access) &&
                (thread.presence.current(Instant.now()) as? CompanionPresence.Listening)?.attachment == attachment
        }
        sender.answer(page, ask, reply, attachment, tabs, ::stillAllowed).whenCompleteAsync({ _, failure ->
            if (thread.topic != topic || closed) return@whenCompleteAsync
            if (!thread.finishReply(ask.id, page, reply.takeIf { failure == null })) {
                if (stamp == generation) {
                    sending = false
                    panelDraft()
                }
                return@whenCompleteAsync
            }
            if (failure != null && thread.liveReply == route) {
                thread.liveReply = previous
            }
            if (destination != null && failure == null && thread.draftRevision == draftRevision) thread.draft = ""
            if (stamp == generation) {
                sending = false
                if (failure != null && !ask.expired(Instant.now())) status(R.string.companion_send_failed)
                else status(null)
                refreshMessages()
                panelDraft()
            } else if (failure == null && tab?.group == page.group) {
                refreshMessages()
            }
        }, main)
    }

    private fun showReference(page: CompanionTab, reference: CompanionReference) {
        if (closed || access.refusal(page) != null) return status(R.string.companion_reference_missing)
        if (page == tab) return revealCurrent(page, reference)
        val departing = tab?.id
        if (!selectTab(page.id)) return status(R.string.companion_reference_missing)
        val deadline = android.os.SystemClock.elapsedRealtime() + 3_000
        fun revealWhenSelected() {
            syncPage()
            if (!expanded || closed) return
            val selected = browser.selectedPersonalTab()
            if (page == tab && bridge(page)?.isReady == true) revealCurrent(page, reference)
            else if (selected != null && selected.id != departing && selected.id != page.id ||
                android.os.SystemClock.elapsedRealtime() >= deadline
            ) {
                status(R.string.companion_reference_missing)
            }
            else handler.postDelayed(::revealWhenSelected, 120)
        }
        revealWhenSelected()
    }

    private fun revealCurrent(page: CompanionTab, reference: CompanionReference) {
        if (host.showOnPage?.invoke(page, reference) == true) return
        val view = gecko ?: return status(R.string.companion_reference_missing)
        val bridge = bridge(page) ?: return status(R.string.companion_reference_missing)
        if (!side) changeHeight(SheetHeight.PEEK)
        val stamp = generation
        bridge.reveal(page, reference.elementId).whenCompleteAsync({ map, failure ->
            if (closed || tab != page || stamp != generation) return@whenCompleteAsync
            if (failure != null) status(R.string.companion_reference_missing)
            else {
                val outline = CompanionOverlay(activity, map)
                showOverlay(view, outline)
                handler.postDelayed({ if (overlay === outline) removeOverlay() }, 3_000)
            }
        }, main)
    }

    private fun choose(
        title: String, labels: List<String>, onDismiss: () -> Unit = {}, icons: List<V12Icon?> = emptyList(),
        onClick: (Int) -> Unit,
    ) {
        chooser?.dismiss()
        val dialog: Dialog = if (usesV12ChoiceSheet(BrowserChromePreferences(activity).v12Look)) {
            v12ChoiceSheet(activity, title, labels, icons, onClick)
        } else {
            android.app.AlertDialog.Builder(activity).setTitle(title).setItems(labels.toTypedArray()) { _, index -> onClick(index) }
                .setNegativeButton(android.R.string.cancel, null).create()
        }
        dialog.setOnDismissListener {
            if (chooser === dialog) chooser = null
            onDismiss()
        }
        chooser = dialog
        dialog.show()
    }

    private fun beginPicking() {
        dismissKeyboard()
        picking = true
        layoutPanel()
    }

    private fun finishPicking() {
        if (!picking) return
        picking = false
        removeOverlay()
        layoutPanel()
    }

    private fun showOverlay(gecko: GeckoView, view: CompanionOverlay) {
        removeOverlay()
        val rootLocation = IntArray(2).also(::getLocationInWindow)
        val geckoLocation = IntArray(2).also(gecko::getLocationInWindow)
        overlay = view
        addView(view, LayoutParams(gecko.width, gecko.height, Gravity.TOP or Gravity.LEFT).apply {
            leftMargin = geckoLocation[0] - rootLocation[0]
            topMargin = geckoLocation[1] - rootLocation[1]
        })
    }

    private fun removeOverlay() {
        overlay?.let(::removeView)
        overlay = null
    }

    private fun newTopic() {
        tab?.let { page ->
            if (!sending) {
                finishAlternate()
                thread(page).newTopic()
                generation++
                preparing = false
                localDrafts.clear()
                status(null)
                refreshContent()
            }
        }
    }

    private fun menuFor(anchor: View) {
        if (video?.active == true) return
        val marks = pageMarks
        if (BrowserChromePreferences(activity).v12Look) {
            val page = tab ?: return
            val context = MenuContext(MenuTarget.PAGE, false, url = page.address, title = page.title)
            fun current(): Boolean {
                syncPage(refreshGroups = true)
                return !closed && expanded && tab == page && access.refusal(page) == null
            }
            val entries = buildList<Pair<String, () -> Unit>> {
                add(activity.getString(R.string.companion_topic) to { if (current()) newTopic() })
                add(activity.getString(R.string.b47e_hand_off) to {
                    if (current()) {
                        stopGroup(page.group)
                        refreshHeader()
                        reopenTurn()
                    }
                })
                if (browser.menuRegistry.isAvailable(MenuIds.History, context)) {
                    add(activity.getString(R.string.b47e_history) to {
                        if (current()) {
                            hide()
                            browser.menuRegistry.perform(MenuIds.History, context)
                        }
                        Unit
                    })
                }
                if (browser.menuRegistry.isAvailable(MenuIds.WhatClaudeSaw, context)) {
                    add(activity.getString(R.string.b47e_what_claude_saw) to {
                        if (current()) browser.menuRegistry.perform(MenuIds.WhatClaudeSaw, context)
                        Unit
                    })
                }
            }
            chooser?.dismiss()
            val thread = thread(page)
            val listening = thread.presence.current(Instant.now()) is CompanionPresence.Listening
            val dialog = companionOverflow(activity, entries, listening,
                keepEnabled = listening || host.transport != null && !localDrafts.handOff && !sending && !preparing) { checked ->
                syncPage(refreshGroups = true)
                if (closed || !expanded || tab != page || access.refusal(page) != null) return@companionOverflow
                if (checked) keepHere()
                else {
                    stopGroup(page.group)
                    refreshHeader()
                }
            }
            marks?.showingCompanionMenu = true
            dialog.setOnDismissListener {
                if (chooser === dialog) chooser = null
                marks?.showingCompanionMenu = false
            }
            chooser = dialog
            dialog.show()
            return
        }
        val menu = PopupMenu(activity, anchor)
        menu.menu.add(R.string.companion_topic).setOnMenuItemClickListener { newTopic(); true }
        if (!side) {
            for ((label, height) in listOf("Peek" to SheetHeight.PEEK, "Half" to SheetHeight.HALF, "Full" to SheetHeight.FULL)) {
                menu.menu.add(label).setOnMenuItemClickListener { changeHeight(height); true }
            }
        }
        menu.menu.add(R.string.companion_hide).setOnMenuItemClickListener { hide(); true }
        marks?.showingCompanionMenu = true
        menu.setOnDismissListener { marks?.showingCompanionMenu = false }
        menu.show()
    }

    private fun drag(distance: Float) {
        if (video?.active == true) return
        val step = activity.dp(20)
        if (side) {
            sideWidth = (sideWidth - (distance / resources.displayMetrics.density).toInt()).coerceIn(360, 480)
            layoutPanel()
        } else if (distance <= -step) {
            changeHeight(if (sheetHeight == SheetHeight.PEEK) SheetHeight.HALF else SheetHeight.FULL)
        } else if (distance >= step) {
            when (sheetHeight) {
                SheetHeight.PEEK -> hide()
                SheetHeight.HALF -> changeHeight(SheetHeight.PEEK)
                SheetHeight.FULL -> changeHeight(SheetHeight.HALF)
            }
        }
    }

    private fun changeHeight(height: SheetHeight) {
        sheetHeight = height
        layoutPanel()
    }

    private var conversationSheet: LineSheet? = null
    private var inlineVideo = false
    private var mountedDestination: LineDestination? = null
    private val mountedAttachment get() = mountedDestination?.listener
    private val barOwner = Any()

    private fun lineAttachment(now: Instant = Instant.now()): CompanionAttachment? {
        if (!lineLook || closed || !expanded || localDrafts.handOff || showingDriveTask ||
            !ownerCanListen() || gecko?.session?.settings?.usePrivateMode != false) return null
        val page = tab ?: return null
        if (selectedPage() != page || access.refusal(page) != null) return null
        val listener = threads[page.group]?.presence?.current(now) as? CompanionPresence.Listening
        return listener?.attachment?.takeIf { it.expiresAt > now && browser.assistant == it.assistant }
    }

    private fun withdrawSheet() {
        val sheet = conversationSheet
        if (sheet == null && !inlineVideo) return
        inlineVideo = false
        conversationSheet = null
        mountedDestination = null
        if (sheet != null) {
            (panel.parent as? ViewGroup)?.removeView(panel)
            sheet.dismiss()
            addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        panel.bindListener(null, ::chooseAssistant) {}
        panel.visibility = GONE
    }

    private fun sendToListener(destination: LineDestination) {
        syncPage(refreshGroups = true)
        val now = Instant.now()
        val attended = if (inlineVideo) hasWindowFocus() && panel.isShown else conversationSheet?.acceptingInput == true
        if (!attended || mountedDestination != destination ||
            !destination.accepts(tab, lineAttachment(now), now) || activity.lineOffline()) return refreshHeader()
        val thread = thread(destination.page)
        val pending = thread.pendingAsk(now)
        if (pending == null) sendQuestion(destination)
        else if (video?.active == true) video.cancel()
        else if (pending.answer?.ask?.allowText == true && pending.askAttachment == destination.listener) {
            replyToAsk(pending, thread.draft.trim(), destination)
        }
    }

    private fun showConversation(attachment: CompanionAttachment, high: Int, sideWidth: Int? = null, top: Int = 0) {
        val desired = when {
            sideWidth != null -> high
            sheetHeight == SheetHeight.FULL || imeVisible() || activity.lineLarge -> high
            sheetHeight == SheetHeight.PEEK -> activity.dp(190)
            else -> (high * .52f).toInt().coerceAtLeast(activity.dp(238))
        }
        fun place(sheet: LineSheet) {
            sheet.tabletSide(sideWidth, high, top)
            val selected = wordsBounds ?: return
            if (sideWidth != null) return
            val start = IntArray(2).also(::getLocationOnScreen)[1] + top
            val slot = answerSlot(high, selected.top.toInt() - start, kotlin.math.ceil(selected.bottom).toInt() - start,
                activity.dp(180)) ?: return
            sheet.besideWords(start + slot.first, slot.last - slot.first + 1)
        }
        val destination = LineDestination(tab ?: return, attachment)
        if (mountedDestination == destination && conversationSheet != null) {
            conversationSheet?.viewport(desired)
            conversationSheet?.let(::place)
            return
        }
        withdrawSheet()
        removeView(panel)
        panel.bindListener(attachment, ::chooseAssistant) { sendToListener(destination) }
        panel.connection(activity.lineOffline())
        panel.visibility = VISIBLE
        panel.setSide(false)
        panel.resize(false)
        val title = activity.getString(R.string.line_ask_page, attachment.assistant.displayName(activity))
        val subtitle = if (attachment.mode == org.lemma.browser.agent.watch.ViewSessionMode.WATCH)
            activity.getString(R.string.line_ask_watch) else null
        val sheet = LineSheet(activity, title, panel, subtitle, assistant = true, opener = toolbarAsk, viewportHeight = desired)
        conversationSheet = sheet
        mountedDestination = destination
        sheet.window?.apply {
            addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        sheet.setOnDismissListener {
            if (conversationSheet === sheet) {
                withdrawSheet()
                if (expanded) hide()
            }
        }
        sheet.show()
        place(sheet)
        refreshMessages()
    }

    private fun layoutPanel() {
        if (groupSend != null || penWindow != null) return
        browser.coverBar(barOwner, lineLook && expanded && !drawingFromPanel && !closed)
        val live = if (drawingFromPanel || picking) null else lineAttachment()
        // The native Watch lease requires the Activity's own window to keep focus. Use the same
        // panel, sender and exact listener binding here, including the reply after the files leave.
        if (live != null && (video?.active == true || inlineVideo && mountedAttachment == live)) {
            val destination = LineDestination(tab ?: return, live)
            if (!inlineVideo || mountedDestination != destination) {
                withdrawSheet()
                inlineVideo = true
                mountedDestination = destination
                panel.bindListener(live, ::chooseAssistant) { sendToListener(destination) }
                panel.connection(activity.lineOffline())
            }
        } else if (live != null && isAttachedToWindow && !activity.isDestroyed) {
            val available = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val fullHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val dock = activity.dp(390).takeIf { available >= activity.dp(840) }
            val top = insetTop + if (dock != null) activity.dp(72) else 0
            val bottom = if (imeVisible() && isLaidOut) {
                val visible = Rect()
                getWindowVisibleDisplayFrame(visible)
                val position = IntArray(2).also(::getLocationOnScreen)
                if (visible.isEmpty) insetBottom else (position[1] + fullHeight - visible.bottom).coerceIn(0, fullHeight)
            } else insetBottom
            browser.setEndMargin(0)
            browser.setCompanionInset(if (dock != null) dock + insetEnd else 0)
            showConversation(live, (fullHeight - top - bottom).coerceAtLeast(1), dock, top)
            return
        }
        browser.setCompanionInset(0)
        if (live == null) withdrawSheet()
        if (!expanded || drawingFromPanel) {
            panel.visibility = GONE
            browser.setEndMargin(0)
            return
        }
        val configuration = resources.configuration
        side = configuration.smallestScreenWidthDp >= 600 || configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        panel.setSide(side)
        panel.resize(!side && sheetHeight == SheetHeight.PEEK)
        // B45: a page Ask cannot read gets a sheet that fits its message, not half the screen of empty grey.
        val compact = !side && !showingDriveTask && (access.refusal(tab) != null ||
            v12Look && sheetHeight == SheetHeight.PEEK && panel.hasPeekQuestion())
        val available = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val fullHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        // adjustResize may already have moved the wrapper above the keyboard. Only subtract the part
        // still overlapping it, rather than applying the full IME inset a second time.
        val keyboard = composerV12 && imeVisible()
        val bottom = if (keyboard && isLaidOut) {
            val visible = Rect()
            getWindowVisibleDisplayFrame(visible)
            val position = IntArray(2).also(::getLocationOnScreen)
            if (visible.isEmpty) insetBottom else (position[1] + fullHeight - visible.bottom).coerceIn(0, fullHeight)
        } else insetBottom
        val availableHeight = (fullHeight - insetTop - bottom).coerceAtLeast(1)
        val dock = activity.dp(sideWidth).coerceAtMost((available - activity.dp(96)).coerceAtLeast(activity.dp(240)))
        val params = if (side) LayoutParams(dock, LayoutParams.MATCH_PARENT, Gravity.END) else {
            val size = if (compact) LayoutParams.WRAP_CONTENT else when (sheetHeight) {
                SheetHeight.PEEK -> activity.dp(if (composerV12) 128 else 88)
                SheetHeight.HALF -> if (keyboard) availableHeight else (availableHeight * 0.54f).toInt().coerceAtLeast(activity.dp(180))
                SheetHeight.FULL -> availableHeight
            }
            LayoutParams(LayoutParams.MATCH_PARENT, if (compact) size else size.coerceAtMost(availableHeight), Gravity.BOTTOM)
        }
        params.topMargin = if (side) insetTop else 0
        params.bottomMargin = bottom
        params.marginEnd = if (side) insetEnd else 0
        val previous = panel.layoutParams as LayoutParams
        if (previous.width != params.width || previous.height != params.height || previous.gravity != params.gravity ||
            previous.topMargin != params.topMargin || previous.bottomMargin != params.bottomMargin || previous.marginEnd != params.marginEnd
        ) panel.layoutParams = params
        browser.setEndMargin(if (side) dock + insetEnd else 0)
        panel.visibility = if (picking) INVISIBLE else VISIBLE
    }

    private fun View.setEndMargin(end: Int) {
        val params = layoutParams as LayoutParams
        if (params.marginEnd != end) {
            params.marginEnd = end
            layoutParams = params
        }
    }

    private fun refreshContent() {
        refreshHeader()
        refreshMessages()
        panelChips()
        panelDraft()
        val page = tab
        if (!showingDriveTask && !localDrafts.handOff && page != null && thread(page).pendingLaunches[page]?.expiresAt?.let { it > Instant.now() } == true) {
            hasStatus = true
            panel.status(activity.getString(R.string.companion_turn_pending))
        }
    }

    private fun refreshMessages() {
        val page = tab
        val messages = page?.let { thread(it).messagesFor(it) }.orEmpty()
        panel.messages(messages, host.makeCard != null || browser.menuHost.makeCard != null, host.saveToNotes != null)
        if (v12Look && page != null) {
            refreshGroupSummary(page)
            if (expanded && sheetHeight == SheetHeight.PEEK) layoutPanel()
        }
    }

    private fun refreshGroupSummary(page: CompanionTab) {
        val name = runCatching { groupStore?.readSnapshot()?.groups?.firstOrNull { it.id == page.group }?.name }.getOrNull()
            ?: activity.getString(R.string.b47e_ungrouped)
        val count = (personalTabs().filter { it.group == page.group }.map { it.id } + page.id).distinct().size
        panel.groupSummary(name, count)
    }

    private fun panelChips() {
        chipNames.keys.retainAll(chips.keys)
        panel.chips(chips, previewPhotos = localDrafts.handOff || lineLook && lineAttachment() != null,
            displayNames = if (composerV12) chipNames else emptyMap(), videoPictures = video?.reviewing == true)
    }
    private fun panelDraft() {
        panel.draft(tab?.let { thread(it).draft }.orEmpty(), sending || preparing || video?.offered == true,
            preserveWhitespace = localDrafts.handOff)
    }

    private fun refreshHeader() {
        lineTasks?.refresh()
        val now = Instant.now()
        video?.refresh(now)
        if (lineLook) refreshRecipient(now) else callChooser?.retire()
        if (!expanded) return
        if (groupSend != null || penWindow != null) {
            if (lineAttachment(now) == null || !ownerCanListen()) hide()
            return
        }
        if (refreshDriveTask(now)) return
        if (lineLook && (lineAttachment(now) != mountedAttachment ||
                mountedDestination?.let { it.page != tab } == true)) {
            val before = mountedAttachment
            if (before != null && lineAttachment(now) == null && !drawingFromPanel && !picking) {
                hide()
                if (ownerCanListen()) browser.note(activity.getString(R.string.line_ask_left,
                    before.assistant.displayName(activity)), activity.getText(R.string.line_who_copy), ::chooseAssistant)
                return
            }
            layoutPanel()
        }
        if (mountedDestination != null) panel.connection(activity.lineOffline())
        val page = tab
        val refusal = access.refusal(page)
        val thread = page?.let(::thread)
        val groupPresence = thread?.presence?.current(now)
        val presence = if (groupPresence is CompanionPresence.Listening) groupPresence
            else callChooser?.state.presence(groupPresence) ?: CompanionPresence.HandOff
        if (thread?.attachOffer?.expiresAt?.let { it <= now } == true) {
            thread.attachOffer = null
            status(null)
        }
        if (page != null && thread?.pendingLaunches?.get(page)?.expiresAt?.let { it <= now } == true) {
            thread.pendingLaunches.remove(page)
            if (hasStatus) status(null)
        }
        val label = if (inlineVideo && presence is CompanionPresence.Listening) {
            activity.getString(R.string.line_video_active)
        } else if (conversationSheet != null && presence is CompanionPresence.Listening) {
            val minutes = ((Duration.between(now, presence.attachment.expiresAt).seconds + 59) / 60).coerceAtLeast(1)
            activity.getString(R.string.line_ask_listening, minutes)
        } else when (refusal) {
            CaptureRefusal.NEVER_ASK -> activity.getString(R.string.companion_never)
            null -> if (localDrafts.handOff) activity.getString(R.string.companion_shared_handoff) else when (presence) {
                CompanionPresence.Waiting -> activity.getString(R.string.line_call_waiting)
                is CompanionPresence.Joined -> activity.getString(R.string.line_call_here, presence.assistant.displayName(activity))
                CompanionPresence.Nobody -> activity.getString(R.string.line_call_nobody)
                CompanionPresence.Left -> activity.getString(R.string.line_call_left)
                is CompanionPresence.HandOff -> activity.getString(R.string.companion_handoff)
                is CompanionPresence.Listening -> activity.getString(R.string.companion_listening,
                    ((Duration.between(now, presence.attachment.expiresAt).seconds + 59) / 60).coerceAtLeast(1))
                is CompanionPresence.Lapsed -> {
                    val minutes = Duration.between(presence.at, now).toMinutes().coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                    if (minutes == 0) activity.getString(R.string.companion_lapsed_now)
                    else resources.getQuantityString(R.plurals.companion_lapsed, minutes, minutes)
                }
            }
            else -> activity.getString(R.string.companion_unavailable)
        }
        val canReopen = !localDrafts.handOff && page?.let { thread?.pendingLaunches?.get(it)?.expiresAt }?.let { it > now } == true
        panel.state(label, !localDrafts.handOff && presence is CompanionPresence.Listening, refusal == null, host.transport != null,
            access.captureRefusal(page) == null, canReopen, canKeep = !localDrafts.handOff,
            canStop = presence is CompanionPresence.Listening || video?.offered == true,
            unavailable = askUnavailable(refusal))
    }

    private fun imeVisible(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return (conversationSheet?.window?.decorView?.rootWindowInsets ?: rootWindowInsets)?.isVisible(WindowInsets.Type.ime()) == true
        }
        val frame = Rect()
        getWindowVisibleDisplayFrame(frame)
        return rootView.height - frame.height() > activity.dp(100)
    }

    private fun dismissKeyboard() {
        if (composerV12 && expanded) {
            val input = panel.input()
            val token = if (conversationSheet != null) input.windowToken
                else activity.currentFocus?.windowToken ?: input.windowToken ?: windowToken
            if (token != null) activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
            isFocusableInTouchMode = true
            requestFocus()
            input.clearFocus()
            return
        }
        val current = activity.currentFocus ?: return
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(current.windowToken, 0)
        if (current === address || current === panel.input()) current.clearFocus()
    }

    private fun status(label: Int?) {
        hasStatus = label != null
        panel.status(label?.let(activity::getString))
        panelDraft()
    }

    private fun status(failure: Throwable?, otherwise: Int) {
        val reason = (failure as? CaptureRefused ?: failure?.cause as? CaptureRefused)?.refusal
        status(when (reason) {
            CaptureRefusal.NEVER_ASK -> R.string.companion_never
            CaptureRefusal.LIMIT -> R.string.companion_limits
            else -> otherwise
        })
    }

    override fun close() {
        if (closed) return
        cameraLook?.close()
        hide()
        drivePane?.clear()
        closed = true
        lineTasks?.refresh()
        handler.removeCallbacks(poll)
        pageMarks?.close()
        pageMarks = null
        deactivateAll()
        callChooser?.close()
        video?.let {
            it.finish()
            browser.pages.remove(it)
        }
        videoRegistration?.close()
        runCatching { subscription?.close() }
        privateRelayRegistration?.close()
        activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
        toolbarAsk?.setOnLongClickListener(null)
        toolbarAsk?.companionEntry = null
        omnibox?.setCompanion(null)
        browser.findViewById<View>(R.id.ask_actions)?.companionEntry = null
        if (browser.onAssistant === openAssistant) browser.onAssistant = null
        if (browser.menuHost.askAbout === menuHandler) browser.menuHost.askAbout = null
        browser.menuRegistry.unregister(MenuIds.DrawToAsk)
        for (session in sessions.values) session.bridge.close()
        sessions.clear()
        groupStore?.close()
        io.shutdown()
        if (ownsBrowser) browser.close()
    }

    companion object {
        /** A bare personal shell gets the default Companion unless its host already handles Ask. */
        internal fun mountDefaultOnAttach(anchor: View, activity: Activity) {
            anchor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewDetachedFromWindow(view: View) = Unit
                override fun onViewAttachedToWindow(view: View) {
                    val browser = generateSequence(view.parent) { it.parent }.filterIsInstance<ManualTabView>().firstOrNull() ?: return
                    val content = activity.findViewById<ViewGroup>(android.R.id.content)
                    if (browser.parent !== content) return
                    view.post {
                        if (activity.isFinishing || activity.isDestroyed || !browser.isAttachedToWindow ||
                            browser.parent !== content || browser.menuHost.askAbout != null
                        ) return@post
                        val position = content.indexOfChild(browser)
                        val layout = browser.layoutParams
                        content.removeViewAt(position)
                        content.addView(CompanionBrowser(activity, browser, CompanionHost(), ownsBrowser = false), position, layout)
                    }
                }
            })
        }

        fun personal(
            activity: Activity,
            startPage: String,
            host: CompanionHost = CompanionHost(),
            openPrivate: (() -> Unit)? = null,
            extraControls: List<View> = emptyList(),
        ): CompanionBrowser = CompanionBrowser(
            activity, ManualTabView.personal(activity, startPage, openPrivate, extraControls), host, ownsBrowser = true,
        )
    }
}

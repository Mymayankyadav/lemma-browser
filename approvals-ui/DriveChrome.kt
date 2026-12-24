// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.app.Activity
import android.content.Context
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.approvals.look.displayName
import org.lemma.browser.approvals.look.LineHost
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineAppearance
import org.lemma.browser.approvals.look.lineNight
import org.lemma.browser.approvals.look.lineShape
import org.lemma.browser.approvals.look.lineHost
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.ApprovalChoice
import org.lemma.browser.agent.ApprovalPreview
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveHandOff
import org.lemma.browser.agent.DriveGeckoView
import org.lemma.browser.agent.DriveInputFrame
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveStep
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.PauseReason
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepRunner
import org.lemma.browser.agent.StepTarget
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.agent.tabs.DriveTabTitles
import org.lemma.browser.agent.approval.B48StepSummary
import org.lemma.browser.agent.approval.b48PressedButton
import org.lemma.browser.agent.approval.isB48Point
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.payment.PaymentPrompt
import org.lemma.browser.agent.visual.DriveScreenshot
import org.lemma.browser.core.ActivityShieldedWindow
import org.lemma.browser.core.NameShield
import org.lemma.browser.core.PrivateNames
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.approvals.look.Reminder
import org.lemma.browser.approvals.look.Undo
import org.lemma.browser.core.R
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

/** View root for the B15 browser chrome. Mount the Gecko view and the host's toolbar here. */
class DriveChrome(
    context: Context,
    colors: LemmaColors,
    private val scheduler: DriveScheduler,
    private val takeOver: () -> Unit,
    private val giveBack: () -> Unit,
    private val stop: () -> Unit,
    private val decide: (Long, ApprovalChoice) -> Boolean,
    private val crop: (StepTarget) -> CompletableFuture<Bitmap?>,
    private val locate: (StepTarget) -> CompletableFuture<RectF?>,
    private val ownerInput: (PauseReason) -> Unit = {},
    private val locateForDisplay: (StepTarget) -> CompletableFuture<RectF?> = { CompletableFuture.completedFuture(null) },
    private val refreshApproval: (DriveApproval) -> CompletableFuture<ApprovalPreview?> = { CompletableFuture.completedFuture(null) },
) : FrameLayout(context) {
    private var pairedChat: AutoCloseable? = null

    /** The native task host owns the sibling and retains its existing Back and Stop actions. */
    fun pairTaskChat(chat: View, current: () -> Boolean): AutoCloseable {
        pairedChat?.close()
        val container = parent as? FrameLayout ?: return AutoCloseable {}
        if (!surfaceOptions.line || chat.parent !== container || chat === this) return AutoCloseable {}
        val fullPage = layoutParams as? FrameLayout.LayoutParams ?: return AutoCloseable {}
        val fullChat = chat.layoutParams as? FrameLayout.LayoutParams ?: return AutoCloseable {}
        val split = object : AutoCloseable, View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
            private var closed = false
            private var columns: DriveTaskColumns? = null
            private var splitPage: FrameLayout.LayoutParams? = null
            private var splitChat: FrameLayout.LayoutParams? = null

            private fun restore() {
                if (layoutParams === splitPage && parent === container) layoutParams = fullPage
                if (chat.layoutParams === splitChat && chat.parent === container) chat.layoutParams = fullChat
                columns = null
                splitPage = null
                splitChat = null
            }

            fun refresh() {
                if (closed) return
                if (parent !== container || chat.parent !== container || !surfaceOptions.line ||
                    !runCatching(current).getOrDefault(false)) return close()
                val width = container.width - container.paddingStart - container.paddingEnd
                val next = DriveTaskColumns.measure(width, resources.displayMetrics.density)
                if (next == columns) return
                if (next == null) return restore()
                columns = next
                splitPage = FrameLayout.LayoutParams(next.page, MATCH, Gravity.START or Gravity.TOP)
                splitChat = FrameLayout.LayoutParams(next.chat, MATCH, Gravity.END or Gravity.TOP)
                layoutParams = splitPage
                chat.layoutParams = splitChat
            }

            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) = refresh()
            override fun onViewAttachedToWindow(v: View) = refresh()
            override fun onViewDetachedFromWindow(v: View) = close()
            override fun close() {
                if (closed) return
                closed = true
                container.removeOnLayoutChangeListener(this)
                removeOnAttachStateChangeListener(this)
                chat.removeOnAttachStateChangeListener(this)
                if (pairedChat === this) pairedChat = null
                restore()
            }
        }
        pairedChat = split
        container.addOnLayoutChangeListener(split)
        addOnAttachStateChangeListener(split)
        chat.addOnAttachStateChangeListener(split)
        split.refresh()
        return split
    }

    private val column = stack()
    private val page = FrameLayout(context)
    private var rim: DriveRim? = null
    private var coveredHost: LineHost? = null
    private var pausedAside = false

    /** Presentation only, supplied after a successful put-aside. Never pauses or authorises a task. */
    fun setPausedAside(value: Boolean?) {
        val next = value == true && surfaceOptions.line && state.mode == DriveMode.YOU_ARE_DRIVING &&
            state.approval == null && passkey == null && paymentPrompt == null && sessionEnd > scheduler.nowMillis()
        if (next == pausedAside) return
        pausedAside = next
        render()
    }

    private fun updateLineBar(active: Boolean) {
        val next = if (active && surfaceOptions.line && isAttachedToWindow) browserView?.lineHost() else null
        if (coveredHost === next) return
        val previous = coveredHost
        coveredHost = next
        previous?.coverBar(this, false)
        next?.coverBar(this, true)
    }
    private val activityInput = DriveInputFrame(context, ownerInput, ::openActivityOnTouch, ::openActivityOnKey)
    private var activityToggle: View? = null
    private var activityModeButton: Button? = null
    private val band = stack()
    private var bandStop: View? = null
    private val bandInput = DriveInputFrame(context, ownerInput, ::stopOnBandTouch, ::stopOnBandKey)
    private val handOff = stack()
    private val companionStrip = FrameLayout(context)
    private var workflowStrip: DriveInputFrame? = null
    private var companionStripHost: ViewGroup? = null
    private val handOffOverlay = ScrollView(context).apply {
        visibility = GONE
        addView(handOff, LayoutParams(MATCH, WRAP))
    }
    private val toolbar = DriveInputFrame(context, ownerInput, ::openPillOnTouch, ::openPillOnKey)
    private val tabTray = DriveInputFrame(context, ownerInput, ::stopOnTrayTouch, ::stopOnTrayKey).apply { visibility = GONE }
    private val trayColumn = stack()
    private val trayStatus = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
    private val trayContent = FrameLayout(context)
    private class TaskGroupHost(
        val tabs: () -> List<DriveTab>, val select: (String) -> Boolean, val open: () -> Boolean,
        val close: (String) -> Boolean, val files: () -> List<DriveEndFile>, val taskChat: () -> Unit,
        val switchMode: (String, DriveTabProfile) -> Boolean, val canSwitch: () -> Boolean,
        val pendingRequest: () -> Boolean,
        val openPersonal: ((DriveTabBinding) -> Boolean)?,
    )
    private var taskGroupHost: TaskGroupHost? = null
    private var taskProgress: (() -> DriveStepProgress?)? = null
    private var taskAlternative: (() -> (() -> Boolean)?)? = null
    private class LostPage(val closed: Boolean, val reopen: (() -> Boolean)?)
    private var lostPage: LostPage? = null

    internal fun pageEnded(closed: Boolean, reopen: (() -> Boolean)?) {
        if (!surfaceOptions.line || !isAttachedToWindow || state.mode != DriveMode.YOU_ARE_DRIVING) return
        lostPage = LostPage(closed, reopen)
        render()
    }

    private var blockedOffer: View? = null

    fun setTaskAlternative(source: (() -> (() -> Boolean)?)?) {
        clearBlockedOffer()
        taskAlternative = source
    }

    private var routineDraft: (() -> (() -> Boolean)?)? = null
    private var finishedDraft: (() -> Boolean)? = null

    fun setTaskProgress(source: (() -> DriveStepProgress?)?) {
        taskProgress = source
        if (surfaceOptions.line) updateB48Band()
    }

    /** The host can create a one-use offer from the last live Personal binding, before Stop. */
    fun setTaskRoutineDraft(source: (() -> (() -> Boolean)?)?) { routineDraft = source }

    private var taskGroupShowing = false
    private var taskGroupEnded = false
    private var taskActivity: Map<String, String> = emptyMap()
    private var taskEndFiles: List<DriveEndFile> = emptyList()
    private var taskEndPersonal: List<DriveGroupRow> = emptyList()
    private var personalSheetShowing = false
    private var taskTitles: DriveTabTitles? = null
    private var privateNames: AutoCloseable? = null
    private val groupNames = DriveGroupNames(
        if (Build.VERSION.SDK_INT >= 29 && context is Activity) NameShield(ActivityShieldedWindow(context)) else null,
    ) { taskTitles?.read().orEmpty() }

    /** B60: page names for the open group and its activity list. No other part of Drive's screen reads them. */
    fun setTaskTabTitles(titles: DriveTabTitles?) {
        taskTitles?.watch(null)
        taskTitles = titles
        if (isAttachedToWindow) titles?.watch(groupNames::changed)
        groupNames.changed()
    }

    fun setTaskGroup(tabs: () -> List<DriveTab>, select: (String) -> Boolean, open: () -> Boolean,
                     close: (String) -> Boolean, files: () -> List<DriveEndFile> = { emptyList() },
                     taskChat: () -> Unit = {},
                     switchMode: (String, DriveTabProfile) -> Boolean = { _, _ -> false },
                     canSwitch: () -> Boolean = { false },
                     pendingRequest: () -> Boolean = { false },
                     openPersonal: ((DriveTabBinding) -> Boolean)? = null) {
        taskGroupHost = TaskGroupHost(tabs, select, open, close, files, taskChat,
            switchMode, canSwitch, pendingRequest, openPersonal)
        renderActivity()
    }

    /** Only trusted task-host status is supplied here, never a page's preview or a grant. */
    fun setTaskTabActivity(activity: Map<String, String>) {
        taskActivity = activity.filterKeys { ref -> taskGroupHost?.tabs?.invoke()?.any { it.id == ref } == true }
        if (taskGroupShowing) refreshTaskGroup()
    }

    fun showTaskGroup() {
        if (taskGroupHost == null || state.mode == DriveMode.STOPPED || state.approval != null || passkey != null) return
        takeOver()
        if (state.mode == DriveMode.STOPPED || state.approval != null || passkey != null) return
        taskGroupShowing = true
        refreshTaskGroup()
    }

    private fun refreshTaskGroup() {
        val host = taskGroupHost ?: return
        if (taskGroupEnded) {
            val report = DriveEndSheet.finished(context, taskEndFiles, System.currentTimeMillis(), host.taskChat,
                taskEndPersonal, task.takeIf { surfaceOptions.line }, finishedDraft.takeIf { surfaceOptions.line })
            setTabTray(if (surfaceOptions.line) android.widget.ScrollView(context).apply { addView(report) } else report)
            return
        }
        if (!taskGroupShowing || state.mode == DriveMode.STOPPED) return
        val tabs = host.tabs()
        taskActivity = taskActivity.filterKeys { ref -> tabs.any { it.id == ref } }
        val pages = DriveGroupPresentation.from(task, tabs, taskActivity)
        val model = if (surfaceOptions.line) activity?.let(pages::withHistory) ?: pages else pages
        fun inspect(ref: String) {
            takeOver()
            if (host.select(ref)) {
                taskGroupShowing = false
                setTabTray(null)
            }
        }
        fun openPersonal(ref: String) {
            val binding = tabs.singleOrNull { it.id == ref }?.identity?.binding ?: return
            if (!taskGroupShowing || taskGroupEnded || taskGroupHost !== host || !host.canSwitch() ||
                state.mode == DriveMode.STOPPED || binding.profile != DriveTabProfile.PRIVATE) return
            takeOver()
            if (host.openPersonal?.invoke(binding) == true) {
                taskGroupShowing = false
                setTabTray(null)
            }
        }
        val group = DriveGroupView(context, model, ::inspect, {
            takeOver()
            if (host.open()) { taskGroupShowing = false; setTabTray(null) }
        }, { ref ->
            takeOver()
            if (host.close(ref)) { taskGroupShowing = false; setTabTray(null) }
        }, { ref ->
            takeOver()
            if (host.select(ref)) { taskGroupShowing = false; setTabTray(null); giveBack() }
        }, { taskGroupShowing = false; setTabTray(null); takeOver() }, ::showTaskEnd,
            if (host.canSwitch()) ::showTaskProfileSwitch else null,
            if (host.canSwitch() && host.openPersonal != null) ::openPersonal else null,
            if (surfaceOptions.line) ({
                if (taskGroupShowing && taskGroupHost === host && !taskGroupEnded) {
                    taskGroupShowing = false
                    setTabTray(null)
                    host.taskChat()
                }
            }) else null,
            stop.takeIf { surfaceOptions.line && state.mode == DriveMode.YOU_ARE_DRIVING && paymentPrompt == null },
            "Stop $recipient's drive session")
        if (Build.VERSION.SDK_INT >= 26) group.importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) group.importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        setTabTray(group)
        groupNames.opened(model.rows.associate { it.ref to it.profile }, group::titles)
    }

    private fun showTaskEnd() {
        val host = taskGroupHost ?: return
        takeOver()
        if (state.mode == DriveMode.STOPPED) return
        val rows = DriveGroupPresentation.from(task, host.tabs()).rows
        val count = rows.count { it.profile == DriveTabProfile.PRIVATE }
        taskEndPersonal = rows.filter { it.profile == DriveTabProfile.PERSONAL }
        val content = DriveEndSheet.view(context, count, {
            taskEndFiles = host.files().toList()
            finishedDraft = if (surfaceOptions.line) routineDraft?.invoke() else null
            taskGroupShowing = true
            taskGroupEnded = true
            stop()
            refreshTaskGroup()
        }, host.taskChat, taskEndPersonal, surfaceOptions.line)
        modal(content, context.getString(R.string.b50_end_drive))
    }

    /** May be called directly from the Owner's mode button without pausing a pending upload. */
    fun showTaskProfileSwitch(ref: String) {
        val host = taskGroupHost ?: return
        if (!host.canSwitch() || state.mode == DriveMode.STOPPED || personalSheetShowing) return
        val binding = host.tabs().singleOrNull { it.selected && it.id == ref }?.identity?.binding ?: return
        val from = binding.profile
        val target = if (from == DriveTabProfile.PRIVATE) DriveTabProfile.PERSONAL else DriveTabProfile.PRIVATE
        if (sheet != null) {
            // Overlay the existing upload approval without resolving it. Stay must restore it.
            if (state.approval == null || passkey != null) return
            clearSheet()
        }
        personalSheetShowing = true
        modal(PersonalDriveNotice.switchSheet(context, from, host.pendingRequest(), {
            clearSheet() // Stay keeps the pending native request and its grant untouched.
            render()
        }, {
            if (personalSheetShowing && taskGroupHost === host && host.canSwitch() &&
                host.tabs().singleOrNull { it.selected }?.identity?.binding == binding) {
                takeOver() // Only Switch cancels in-flight work and invalidates B50's binding.
                if (host.tabs().singleOrNull { it.selected }?.identity?.binding == binding &&
                    host.switchMode(ref, target) && taskGroupShowing) refreshTaskGroup()
            }
            clearSheet()
            render()
        }), "Switch Drive tab profile")
    }

    /** A denied Personal map read shows the host's screen-lock tier, never an automatic grant. */
    fun showPersonalReadAccess(site: String, unlock: (() -> Unit)?) {
        if (state.mode == DriveMode.STOPPED || personalSheetShowing || sheet != null) return
        personalSheetShowing = true
        modal(PersonalDriveNotice.readAccess(context, site, ::clearSheet, unlock), "Read access")
    }

    private var browserView: View? = null
    private var browserAccessibility: Int? = null
    private val toastLayer = FrameLayout(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val highlight = Highlight(context)
    private val pointRipple = PointRipple(context)
    private var b48StepLabel: String? = null
    private var b48LabelTimer: AutoCloseable? = null
    private var b48ApprovalVisual: B48ApprovalVisual? = null
    private var b48ApprovalReady = false
    private var sheet: FrameLayout? = null
    private val coveredStops = mutableListOf<View>()
    internal val lineQuestions: Boolean get() = surfaceOptions.line && usesV8Surfaces
    private var positionSheet: (() -> Unit)? = null
    private var shownApprovalId: Long? = null
    private var ticker: AutoCloseable? = null
    private var toastTimer: AutoCloseable? = null
    private class Setup(val request: DriveSetupRequest, val start: (DriveSetupSelection) -> Boolean) {
        var draft = DriveSetupSelection(request.selectedPreset, request.minutes, request.historySearch, request.task)
        var panel: DriveSetupPanel? = null
    }

    private var setup: Setup? = null
    private var state = DriveState(DriveMode.STOPPED)
    internal var writeMessage: ((PasskeyPrompt) -> Unit)? = null
    internal fun ownerWrites(prompt: PasskeyPrompt) = lineQuestions && writeMessage != null &&
        prompt.summary.details is org.lemma.browser.agent.approval.ApprovalDetails.Send

    private var passkey: PasskeyPrompt? = null
    private var passkeySheet: PasskeySheet? = null
    private var paymentPrompt: PaymentPrompt? = null
    private var paymentPayee: String? = null
    private var paymentCheckoutVisible = false
    private val paymentLaunch = PaymentLaunchSignal()
    private var retryPayment: () -> Unit = {}
    private class Receipt(val confirmation: DriveOrderConfirmation, val openOrder: () -> Unit)
    private var orderReceipt: Receipt? = null
    private var orderConfirmation: View? = null
    private var activity: DriveActivityLog? = null
    private var activityObservation: AutoCloseable? = null
    private var activityExpanded = false
    private val yourTurnTimeout = YourTurnTimeout()
    private var reportedClient = "Claude"
    private var taskAssistant: Assistant? = null
    private val confirmedAssistant: Assistant get() = taskAssistant ?: coveredHost?.assistant ?: Assistant.OTHER
    private val client: String get() = if (!surfaceOptions.line) reportedClient else confirmedAssistant.displayName(context)
    private val recipient: String get() = if (!surfaceOptions.line) reportedClient
        else confirmedAssistant.displayName(context, inSentence = true)
    internal val questionClient: String get() = if (surfaceOptions.line) recipient else "Claude"

    /** Only a verified attachment can supply a display name. The requester label is untrusted. */
    fun setTaskAssistant(assistant: Assistant?) {
        val next = assistant.takeIf { surfaceOptions.line }
        if (taskAssistant == next) return
        taskAssistant = next
        render()
    }
    private var task = ""
    private var sessionEnd = 0L
    private var sessionPillListener: ((View?) -> Unit)? = null
    private var sessionPill: V12SessionPill? = null
    private var watchPresentation: WatchSessionPresentation? = null
    private var pillWatch: WatchSessionPresentation? = null
    private var pillPalette: LemmaColors? = null
    private var sessionActionsVisible = false
    private enum class DriveDetailRoute { TASKS, STOPPED }
    private var detailRoute: DriveDetailRoute? = null
    private var mountedDetail: View? = null
    private var beginTask: (() -> Unit)? = null
    private var openTask: (() -> Unit)? = null

    /** Host-owned task actions. The presentation cannot create or approve Drive tasks. */
    fun setDriveTasksActions(startTask: (() -> Unit)?, openCurrentTask: (() -> Unit)?) {
        beginTask = startTask
        openTask = openCurrentTask
        if (detailRoute == DriveDetailRoute.TASKS) renderDriveDetail()
    }

    fun canOpenV12DriveTasks(): Boolean = usesV12DrivePresentation

    /** Menu destination: navigate through the live session instead of constructing a detached view. */
    fun openV12DriveTasks(): Boolean {
        if (!canOpenV12DriveTasks()) return false
        detailRoute = DriveDetailRoute.TASKS
        renderDriveDetail()
        return true
    }

    fun dismissV12DriveDetail(): Boolean {
        if (detailRoute == null) return false
        detailRoute = null
        mountedDetail?.let(page::removeView)
        mountedDetail = null
        return true
    }

    private fun renderDriveDetail() {
        if (!usesV12DrivePresentation) {
            dismissV12DriveDetail()
            return
        }
        val content = when (detailRoute) {
            DriveDetailRoute.TASKS -> v12DriveTasksPage(beginTask, openTask)
            DriveDetailRoute.STOPPED -> v12StoppedDrivePage(
                viewTasks = { openV12DriveTasks() },
                returnToPage = { dismissV12DriveDetail() },
            )
            null -> null
        }
        mountedDetail?.let(page::removeView)
        mountedDetail = null
        if (content == null) {
            detailRoute = null
            return
        }
        val wrapper = FrameLayout(context).apply {
            id = R.id.b47c_detail_route
            addView(content, LayoutParams(MATCH, MATCH))
            addView(button("‹", "Back to page") { dismissV12DriveDetail() },
                LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }
        page.addView(wrapper, LayoutParams(MATCH, MATCH))
        mountedDetail = wrapper
    }
    private var rev = 0L
    private var bandDetail: TextView? = null
    private var v8Band: V8DriveBand? = null
    private var v8TrayBand: V8DriveBand? = null
    private var approvalClock: TextView? = null
    private var approvalRing: ApprovalRing? = null
    private var blockChoice: Button? = null
    private var approvalButtons: List<Button> = emptyList()
    private var cropReady = false
    private var locating = false
    private var legacyPalette = colors
    private var optionsOverride: BrowserSurfaceOptions? = null
    private var surfaceOptions = BrowserSurfaceOptions.from(context)
    internal val usesV8Surfaces: Boolean get() = surfaceOptions.enabled

    internal val usesV12DrivePresentation: Boolean get() = surfaceOptions.v12 || b48Look != null
    internal val b48Look: B48V12Look? get() = surfaceOptions.pointLook
    private val b48Colors: B48SurfaceColors get() = B48SurfaceLook.resolve(palette, b48Look)
    internal var palette = if (usesV8Surfaces) surfaceOptions.palette(context) else colors
        private set

    init {
        pointRipple.look = b48Look
        setBackgroundColor(palette.surfacePage.toInt())
        page.addView(highlight, LayoutParams(MATCH, MATCH))
        page.addView(pointRipple, LayoutParams(MATCH, MATCH))
        page.addView(handOffOverlay, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        column.addView(page, LinearLayout.LayoutParams(MATCH, 0, 1f))
        column.addView(activityInput, LinearLayout.LayoutParams(MATCH, WRAP))
        bandInput.addView(band, LayoutParams(MATCH, WRAP))
        column.addView(bandInput, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(companionStrip, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(toolbar, LinearLayout.LayoutParams(MATCH, WRAP))
        arrangeChrome()
        toolbar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionSheet?.invoke() }
        addView(column, LayoutParams(MATCH, MATCH))
        trayColumn.addView(trayStatus, LinearLayout.LayoutParams(MATCH, WRAP))
        trayColumn.addView(trayContent, LinearLayout.LayoutParams(MATCH, 0, 1f))
        tabTray.addView(trayColumn, LayoutParams(MATCH, MATCH))
        addView(tabTray, LayoutParams(MATCH, MATCH))
        addView(toastLayer, LayoutParams(MATCH, MATCH))
        render()
    }

    fun setBrowserView(view: View) {
        clearB48Dispatch()
        val reviewInvalidated = b48ApprovalVisual != null
        b48ApprovalVisual = b48ApprovalVisual?.invalidated()
        clearOrderConfirmation()
        orderReceipt = null
        if (browserView !== view) pausedAside = false
        browserView?.let(page::removeView)
        browserView = view
        page.addView(view, 0, LayoutParams(MATCH, MATCH))
        updateLineBar(sessionEnd > 0 && state.mode != DriveMode.STOPPED)
        if (reviewInvalidated || surfaceOptions.line && state.mode == DriveMode.YOU_ARE_DRIVING) render() else renderOrderConfirmation()
    }

    fun setToolbar(view: View?) {
        toolbar.removeAllViews()
        if (view != null) toolbar.addView(view, LayoutParams(MATCH, WRAP))
    }

    /**
     * The v12 host mounts this view in the toolbar's Ask slot; null restores Ask.
     * Until the host supplies a listener, retain the existing Drive controls.
     */
    fun setSessionPillListener(listener: ((View?) -> Unit)?) {
        if (sessionPillListener === listener) return
        clearSessionPill()
        if (sessionActionsVisible) clearSheet()
        sessionPillListener = listener
        if (surfaceOptions.v12 && (state.mode == DriveMode.DRIVING ||
                state.mode == DriveMode.STOPPED && watchPresentation != null)
        ) render()
    }

    /** The independent Watch host supplies display state and its existing owner controls. */
    fun setWatchSessionPresentation(presentation: WatchSessionPresentation?) {
        if (watchPresentation == presentation) return
        watchPresentation = presentation
        if (surfaceOptions.v12 && state.mode == DriveMode.STOPPED && setup == null) render()
    }

    /** B34 may mount the owner-handoff reason in its Companion strip. Null uses the
     * native strip above the toolbar; this content never follows a page target. */
    fun setCompanionStripHost(host: ViewGroup?) {
        require(host !== handOff && host !== handOffOverlay)
        companionStripHost = host
        arrangeChrome()
        render()
    }

    /** Add the native Companion controls without detaching, selecting or refocusing the live browser. */
    fun mountWorkflowBar(view: View): AutoCloseable {
        check(workflowStrip == null && view.parent == null)
        val strip = DriveInputFrame(context, ownerInput).apply {
            visibility = GONE
            addView(view, LayoutParams(MATCH, WRAP))
        }
        workflowStrip = strip
        column.addView(strip, column.indexOfChild(companionStrip), LinearLayout.LayoutParams(MATCH, WRAP))
        updateWorkflowBar()
        return AutoCloseable {
            if (workflowStrip === strip) {
                workflowStrip = null
                column.removeView(strip)
                strip.removeView(view)
            }
        }
    }

    private fun updateWorkflowBar() {
        workflowStrip?.visibility = if (sessionEnd > 0 && state.mode != DriveMode.STOPPED &&
            state.approval == null && passkey == null && paymentPrompt == null && setup == null
        ) VISIBLE else GONE
    }

    private fun arrangeChrome() {
        // Move only chrome children; the live Gecko page must stay attached during theme changes.
        column.removeView(bandInput)
        column.removeView(activityInput)
        if (usesV8Surfaces && !surfaceOptions.line) {
            column.addView(bandInput, 0, LinearLayout.LayoutParams(MATCH, WRAP))
            column.addView(activityInput, 1, LinearLayout.LayoutParams(MATCH, WRAP))
        } else {
            val afterPage = column.indexOfChild(page) + 1
            column.addView(activityInput, afterPage, LinearLayout.LayoutParams(MATCH, WRAP))
            column.addView(bandInput, afterPage + 1, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        val handOffParent: ViewGroup = if (usesV8Surfaces) companionStripHost ?: companionStrip else page
        if (handOffOverlay.parent !== handOffParent) {
            (handOffOverlay.parent as? ViewGroup)?.removeView(handOffOverlay)
            if (handOffParent === page) handOffParent.addView(handOffOverlay, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
            else handOffParent.addView(handOffOverlay, ViewGroup.LayoutParams(MATCH, WRAP))
        }
    }

    /** Mount the host's tab tray below its native session indicator. */
    fun setTabTray(view: View?) {
        groupNames.closed()
        if (view != null) clearB48Dispatch()
        if (view != null && tabTray.visibility != VISIBLE) ownerInput(PauseReason.TOUCH)
        trayContent.removeAllViews()
        if (view != null) trayContent.addView(view, LayoutParams(MATCH, MATCH))
        tabTray.visibility = if (view == null) GONE else VISIBLE
        column.importantForAccessibility = if (view == null && sheet == null) IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        renderTrayStatus()
    }

    private fun renderTrayStatus() {
        tabTray.setBackgroundColor(palette.surfacePage.toInt())
        trayStatus.removeAllViews()
        v8TrayBand = null
        trayStatus.visibility = if (sessionEnd > 0 && state.mode != DriveMode.STOPPED && groupStop() == null) VISIBLE else GONE
        if (trayStatus.visibility != VISIBLE) return
        if (usesV8Surfaces) {
            trayStatus.setPadding(0, 0, 0, 0)
            val presentation = v8BandPresentation(scheduler.nowMillis()) ?: return
            val shown = buildV8Band(presentation)
            v8TrayBand = shown
            trayStatus.addView(shown.view, LinearLayout.LayoutParams(MATCH, if (surfaceOptions.line) WRAP else dp(56)))
            return
        }
        val driving = state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU
        val status = when (state.mode) {
            DriveMode.DRIVING -> "$client is driving"
            DriveMode.WAITING_FOR_YOU -> "$client is waiting for you"
            DriveMode.YOUR_TURN -> "Your turn"
            else -> "$client is paused"
        }
        trayStatus.setPadding(dp(16), dp(12), dp(16), dp(12))
        trayStatus.setBackgroundColor((if (driving) palette.trustAiSubtle else palette.trustYoursSubtle).toInt())
        trayStatus.addView(View(context).apply {
            background = round(palette.trustAi, LemmaTokens.Shape.round)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        trayStatus.addView(label(status, LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
            contentDescription = "Drive session, $status"
        })
    }

    fun setPalette(colors: LemmaColors) {
        legacyPalette = colors
        updateSurfacePalette()
    }

    /** Supply options directly when this view is mounted outside a [BrowserSurfaceHost]. */
    fun setBrowserSurfaceOptions(options: BrowserSurfaceOptions?) {
        optionsOverride = options
        refreshSurfaceOptions()
    }

    /** Reread the host's in-app appearance after it changes on an already attached view. */
    fun refreshSurfaceOptions() {
        val options = optionsOverride ?: BrowserSurfaceOptions.from(context)
        val colors = if (options.enabled) options.palette(context) else legacyPalette
        if (surfaceOptions == options && palette == colors &&
            (!options.v12 || sessionPill == null || pillPalette == options.palette(context))
        ) return
        surfaceOptions = options
        if (!options.line) {
            pausedAside = false
            taskAssistant = null
        }
        updateSurfacePalette()
    }

    private fun updateSurfacePalette() {
        palette = if (usesV8Surfaces) surfaceOptions.palette(context) else legacyPalette
        pointRipple.setPalette(palette)
        pointRipple.look = b48Look
        setBackgroundColor(palette.surfacePage.toInt())
        arrangeChrome()
        render()
    }

    /** Bind the same audit destination that supplies the host's What Claude saw screen. */
    fun setDriveActivityLog(log: DriveActivityLog?) {
        if (activity !== log) clearTaskPictures()
        activity = log
        observeActivity()
        renderActivity()
    }

    /**
     * Presentation for the host's existing Drive tasks destination. No navigation or session
     * decisions are performed here; the host may pass its already available actions.
     * A null result leaves the legacy destination untouched.
     */
    fun v12DriveTasksPage(startTask: (() -> Unit)? = null, openCurrentTask: (() -> Unit)? = null): View? {
        if (!usesV12DrivePresentation) return null
        val running = state.mode != DriveMode.STOPPED && sessionEnd > 0
        val status = when (state.mode) {
            DriveMode.DRIVING -> "$client is driving"
            DriveMode.WAITING_FOR_YOU -> if (state.approval != null || passkey != null) "Needs your approval" else "Waiting for you"
            DriveMode.YOUR_TURN -> state.handOff?.prompt ?: "Your turn"
            DriveMode.YOU_ARE_DRIVING -> "$client is paused"
            DriveMode.STOPPED -> "Stopped"
        }
        val waiting = running && state.mode in setOf(DriveMode.WAITING_FOR_YOU, DriveMode.YOUR_TURN)
        val detail = if (running && state.approval != null) state.approval?.displayAddress else activity?.summary
        return createDriveTasksPage(task, running, waiting, status, detail, startTask, openCurrentTask)
    }

    /** A stopped-session snapshot, using only the task and the already screened audit entries. */
    fun v12StoppedDrivePage(viewTasks: (() -> Unit)? = null, returnToPage: (() -> Unit)? = null): View? {
        if (!usesV12DrivePresentation || state.mode != DriveMode.STOPPED || task.isBlank()) return null
        return createStoppedDrivePage(client, task, activity?.steps.orEmpty(), viewTasks, returnToPage)
    }

    /** Bind independently verified payee information to the checkout that requested it. */
    fun paymentPayeeUpdater(): ((String?) -> Boolean)? {
        val checkout = paymentPrompt ?: return null
        return update@{ payee ->
            if (paymentPrompt !== checkout || state.mode == DriveMode.STOPPED) return@update false
            val label = payee?.trim()?.takeIf(String::isNotEmpty)
            if (paymentPayee != label) {
                paymentPayee = label
                if (usesV8Surfaces && !paymentCheckoutVisible) render()
            }
            true
        }
    }

    /**
     * Capture on the UI thread at the start of a trusted app handoff. Invoke only after
     * Android accepts the owner-initiated launch. Departure, return, and payment success
     * are separate from that signal.
     */
    fun paymentAppLaunchAcknowledgement(): (() -> Boolean)? {
        val acknowledge = paymentLaunch.acknowledgement() ?: return null
        return { acknowledge().also { accepted -> if (accepted) render() } }
    }

    /** Present a trusted merchant confirmation while the owner has control of the browser. */
    fun setOrderConfirmation(confirmation: DriveOrderConfirmation?, openOrder: () -> Unit = {}) {
        orderReceipt = confirmation?.let { Receipt(it.copy(items = it.items.toList()), openOrder) }
        renderOrderConfirmation()
    }

    fun update(state: DriveState, client: String, task: String, expiresAt: Long) =
        update(state, client, task, expiresAt, state.passkeyApproval, null, {})

    fun update(state: DriveState, client: String, task: String, expiresAt: Long, approval: PasskeyPrompt?) =
        update(state, client, task, expiresAt, approval, null, {})

    internal fun update(
        state: DriveState, client: String, task: String, expiresAt: Long, payment: PaymentPrompt?, retry: () -> Unit = {},
    ) = update(state, client, task, expiresAt, state.passkeyApproval, payment, retry)

    private fun update(
        state: DriveState, client: String, task: String, expiresAt: Long, approval: PasskeyPrompt?,
        payment: PaymentPrompt?, retry: () -> Unit,
    ) {
        require(approval == null || state.mode == DriveMode.WAITING_FOR_YOU && state.approval == null)
        val retired = passkey?.takeIf { it !== approval }
        val stoppedNow = this.state.mode != DriveMode.STOPPED && state.mode == DriveMode.STOPPED &&
            task.isNotBlank() && surfaceOptions.v12
        if (state.mode != DriveMode.STOPPED && detailRoute == DriveDetailRoute.STOPPED) dismissV12DriveDetail()
        if (state.mode != DriveMode.YOU_ARE_DRIVING || state.pauseReason != this.state.pauseReason ||
            client != reportedClient || task != this.task || expiresAt != sessionEnd ||
            state.approval != null || approval != null || payment != null) pausedAside = false
        if (state.mode != DriveMode.DRIVING || payment != null || approval != null || state.approval != null ||
            task != this.task || client != reportedClient || expiresAt != sessionEnd) clearBlockedOffer()
        if (state.mode == DriveMode.STOPPED || state.mode == DriveMode.DRIVING ||
            payment !== orderReview?.payment || task != this.task || client != reportedClient || expiresAt != sessionEnd)
            orderReview = null
        if (state.mode != DriveMode.YOU_ARE_DRIVING || payment != null || task != this.task ||
            client != reportedClient || expiresAt != sessionEnd) lostPage = null
        if (state.mode == DriveMode.STOPPED || task != this.task ||
            client != reportedClient || expiresAt != sessionEnd) clearTaskPictures()
        this.state = state
        if (b48ApprovalVisual?.owner !== state.approval && b48ApprovalVisual?.owner !== approval) b48ApprovalVisual = null
        if (state.mode != DriveMode.DRIVING || payment != null) clearB48Dispatch()
        this.passkey = approval
        if (payment == null || payment.site != paymentPrompt?.site) {
            paymentCheckoutVisible = false
        }
        if (paymentPrompt !== payment) paymentPayee = null
        this.paymentPrompt = payment
        this.retryPayment = retry
        if (state.mode == DriveMode.STOPPED || sessionEnd > 0 &&
            (expiresAt != sessionEnd || client != reportedClient || task != this.task)) taskAssistant = null
        reportedClient = client
        this.task = task
        this.sessionEnd = expiresAt
        if (state.mode != DriveMode.STOPPED && expiresAt > 0) {
            finishedDraft = null
            setup = null
        }
        retired?.cancel()
        if (stoppedNow) detailRoute = DriveDetailRoute.STOPPED
        render()
    }

    fun showSetup(request: DriveSetupRequest, start: (DriveSetupSelection) -> Boolean) {
        if (sessionEnd > 0 && state.mode != DriveMode.STOPPED) return
        dismissV12DriveDetail()
        orderReceipt = null
        setup = Setup(request, start)
        render()
    }

    /** Call from the activity's Back handler while a native sheet is displayed. */
    fun dismissSheet(): Boolean {
        if (personalSheetShowing) {
            clearSheet()
            if (state.approval != null) render()
            return true
        }
        passkey?.let {
            it.choose(PasskeyChoice.BLOCK)
            return true
        }
        val approval = state.approval
        if (approval != null) {
            decide(approval.id, ApprovalChoice.BLOCK)
            return true
        }
        if (usesV8Surfaces && paymentPrompt != null && sheet != null) {
            orderReview = null
            revealPaymentCheckout()
            return true
        }
        if (sessionActionsVisible) {
            clearSheet()
            return true
        }
        if (taskGroupShowing && sheet != null) {
            clearSheet()
            return true
        }
        if (taskGroupShowing && !taskGroupEnded) {
            taskGroupShowing = false
            setTabTray(null)
            return true
        }
        if (setup == null) return dismissV12DriveDetail()
        if (setup?.panel?.dismissKeyboard() == true) return true
        setup = null
        render()
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (surfaceOptions.v12) setup?.panel?.hideKeyboardOutside(event)
        return super.dispatchTouchEvent(event)
    }

    fun tabBadge(tab: DriveTab): View = if (tab.openedByChat) {
        label("C", LemmaTokens.Type.caption, palette.trustAi, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = round(palette.trustAiSubtle, LemmaTokens.Shape.round)
            contentDescription = "$client’s tab"
        }
    } else View(context).apply { visibility = GONE }

    /** Bind before publishing this exact pending approval to update(). Never bind by kind alone. */
    internal fun bindB48Approval(approval: DriveApproval, step: DriveStep, screenshot: DriveScreenshot? = null): Boolean {
        b48ApprovalVisual = null
        val summary = B48StepSummary.from(step) ?: return false
        if (approval.kind != summary.kind) return false
        val visual = B48ApprovalVisual(approval, summary, screenshot, approval.target)
        b48ApprovalVisual = visual
        return visual.canPresent
    }

    /** The runner must bind the exact step for a B48 passkey prompt before publishing it. */
    internal fun bindB48PasskeyApproval(
        prompt: PasskeyPrompt, step: DriveStep, screenshot: DriveScreenshot? = null, target: StepTarget? = null,
    ): Boolean {
        b48ApprovalVisual = null
        val summary = B48StepSummary.from(step) ?: return false
        val valid = (target == null || target.ref == prompt.summary.element) &&
            (screenshot == null || screenshot.tabId == prompt.summary.tabId)
        val visual = B48ApprovalVisual(prompt, summary, screenshot, target, valid)
        b48ApprovalVisual = if (valid) visual else visual.invalidated()
        return visual.canPresent
    }

    /** UI-only notification from the trusted native dispatch path, after its authorization and staleness checks.
     * The source must be the actual active GeckoView; the screenshot must be its checked binding.
     * This never delivers input or grants permission.
     */
    internal fun showDispatchedB48Step(step: DriveStep, source: DriveGeckoView, screenshot: DriveScreenshot? = null) {
        if (state.mode != DriveMode.DRIVING || paymentPrompt != null || tabTray.visibility == VISIBLE ||
            !isAttachedToWindow || !source.isShown || !isShown
        ) return
        val mounted = browserView ?: return
        if (source !== mounted && source.parent !== mounted) return
        val summary = B48StepSummary.from(step) ?: return
        if (summary.point != null && !pointRipple.showFromScreenshot(summary, source, screenshot, palette)) return
        b48StepLabel = b48Label(summary.kind, summary.key)
        b48LabelTimer?.close()
        updateB48Band()
        b48LabelTimer = scheduler.after(PointRipple.DURATION_MS) {
            b48StepLabel = null
            updateB48Band()
        }
    }

    private fun updateB48Band() {
        val now = scheduler.nowMillis()
        v8BandPresentation(now)?.let { v8Band?.update(it); v8TrayBand?.update(it) }
        val remaining = ((sessionEnd - now + 59_999) / 60_000).coerceAtLeast(0)
        if (state.mode == DriveMode.DRIVING) bandDetail?.text =
            listOfNotNull(b48StepLabel, task, "$remaining min left").filter(String::isNotBlank).joinToString(" · ")
        if (b48Look != null) bandDetail?.setTextColor(b48Colors.muted)
    }

    private fun clearB48Dispatch() {
        pointRipple.clear()
        b48LabelTimer?.close()
        b48LabelTimer = null
        b48StepLabel = null
    }

    private fun clearBlockedOffer() {
        blockedOffer?.let(page::removeView)
        val wasBlocked = blockedOffer != null
        blockedOffer = null
        if (wasBlocked) refreshOfferBand()
    }

    private fun refreshOfferBand() {
        val old = v8Band ?: return
        if (!surfaceOptions.line || !isAttachedToWindow || state.mode != DriveMode.DRIVING || old.view.parent !== band) return
        band.removeView(old.view)
        showV8Band()
    }

    fun showBlocked() {
        toastTimer?.close()
        toastLayer.removeAllViews()
        clearBlockedOffer()
        val another = if (surfaceOptions.line && activity?.blocked == true && isAttachedToWindow)
            taskAlternative?.invoke() else null
        if (another != null) {
            // Keep the offer in the page, well away from the fixed Stop control.
            val panel = stack().apply {
                setBackgroundColor(LineFill.sheet.of(context))
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            panel.addView(label(context.getString(R.string.line_drive_step_blocked), LemmaTokens.Type.body, palette.statusDanger, bold = true).apply {
                lineAppearance(LineTypes.section, LineWords.alarmWords)
                accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            })
            val offer = ScrollView(context).apply { addView(panel) }
            blockedOffer = offer
            panel.addView(Button(context).apply {
                lineDriveControl(context.getString(R.string.line_drive_another))
                setOnClickListener {
                    if (blockedOffer !== offer || !isAttachedToWindow || !hasWindowFocus() ||
                        state.mode != DriveMode.DRIVING || sessionEnd <= scheduler.nowMillis() ||
                        passkey != null || state.approval != null || paymentPrompt != null) return@setOnClickListener
                    clearBlockedOffer()
                    if (!another()) android.widget.Toast.makeText(context, R.string.line_drive_another_unavailable,
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            })
            panel.addView(Button(context).apply {
                lineDriveControl(context.getString(android.R.string.cancel))
                setOnClickListener { if (blockedOffer === offer) clearBlockedOffer() }
            })
            page.addView(offer, LayoutParams(MATCH, WRAP, Gravity.TOP))
            refreshOfferBand()
            return
        }
        val notice = label("Step blocked",
            if (usesV12DrivePresentation) LemmaTokens.Type.body else LemmaTokens.Type.supporting,
            if (usesV12DrivePresentation) palette.statusDanger else palette.trustBlocked, bold = true).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = if (usesV12DrivePresentation)
                round(palette.statusDangerSubtle, LemmaTokens.Shape.radius3, palette.borderSubtle)
            else round(palette.trustBlockedSubtle, LemmaTokens.Shape.radius2, palette.trustBlocked)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        toastLayer.addView(notice, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(14)
        })
        toastTimer = scheduler.after(3_000) { toastLayer.removeView(notice) }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        groupNames.front(hasWindowFocus)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observeActivity()
        groupNames.locked(PrivateNames.locked)
        privateNames = PrivateNames.watch { groupNames.locked(PrivateNames.locked) }
        groupNames.front(hasWindowFocus())
        taskTitles?.watch(groupNames::changed)
        render()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshSurfaceOptions()
    }

    override fun onDetachedFromWindow() {
        lostPage = null
        orderReview = null
        clearTaskPictures()
        pausedAside = false
        clearBlockedOffer()
        taskAssistant = null
        updateLineBar(false)
        b48ApprovalVisual = null
        clearB48Dispatch()
        paymentLaunch.update(null)
        val retired = passkey
        passkey = null
        ticker?.close()
        toastTimer?.close()
        toastLayer.removeAllViews()
        activityObservation?.close()
        activityObservation = null
        groupNames.closed()
        groupNames.front(false)
        privateNames?.close()
        privateNames = null
        taskTitles?.watch(null)
        clearSessionPill()
        clearSheet()
        dismissV12DriveDetail()
        rev++
        super.onDetachedFromWindow()
        retired?.cancel()
    }

    private fun render() {
        val version = ++rev
        ticker?.close()
        ticker = null
        clearSheet()
        band.removeAllViews()
        handOff.removeAllViews()
        bandDetail = null
        v8Band = null
        locating = false
        highlight.set(null, null, palette.trustYours)
        val visible = sessionEnd > 0 && state.mode != DriveMode.STOPPED
        updateWorkflowBar()
        paymentLaunch.update(paymentPrompt?.takeIf { usesV8Surfaces && visible && paymentCheckoutVisible && !it.canRetry })
        val pillReplacesBand = renderSessionPill(visible)
        updateLineBar(visible)
        val working = surfaceOptions.line && visible && state.mode == DriveMode.DRIVING &&
            paymentPrompt == null && passkey == null && state.approval == null
        if (working && rim == null) {
            rim = DriveRim(context).also { page.addView(it, LayoutParams(MATCH, MATCH)) }
        }
        rim?.visibility = if (working) VISIBLE else GONE
        bandInput.visibility = if (visible && !pillReplacesBand) VISIBLE else GONE
        band.visibility = if (pillReplacesBand) GONE else VISIBLE
        bandStop = null
        handOffOverlay.visibility = GONE
        companionStrip.visibility = GONE
        yourTurnTimeout.update(usesV8Surfaces && visible && state.mode == DriveMode.YOUR_TURN,
            scheduler.nowMillis(), surfaceOptions.line)
        renderActivity()
        renderOrderConfirmation()
        renderTrayStatus()
        if (taskGroupHost != null && state.mode == DriveMode.STOPPED && !taskGroupEnded) {
            taskActivity = emptyMap()
            if (taskGroupShowing) { taskGroupShowing = false; setTabTray(null) }
        }
        if (taskGroupShowing) refreshTaskGroup()
        if (visible) {
            val payment = paymentPrompt
            if (payment != null) {
                if (usesV8Surfaces) {
                    showV8Band()
                    if (paymentCheckoutVisible && payment.canRetry) showPaymentRetry()
                } else showPaymentBand(payment)
            } else {
                when (state.mode) {
                    DriveMode.DRIVING -> highlight.set(if (pillReplacesBand || surfaceOptions.line) null else palette.trustAi, null, palette.trustYours)
                    DriveMode.YOUR_TURN -> state.handOff?.let(::showHandOff)
                    else -> Unit
                }
                if (!pillReplacesBand) {
                    if (usesV8Surfaces) showV8Band() else showBand()
                }
            }
        }
        val approval = state.approval
        if (approval == null) shownApprovalId = null
        val passkey = this.passkey
        when {
            passkey != null -> {
                fun stillVisible() = this.passkey === passkey && rev == version && isAttachedToWindow &&
                    isShown && windowVisibility == VISIBLE
                val visual = b48ApprovalVisual?.takeIf { it.owner === passkey }
                val pointPreview = visual?.takeIf { it.summary.kind.isB48Point() }?.let { pointApprovalRow(it) }
                val previewMissing = visual != null && (!visual.canPresent ||
                    visual.summary.kind.isB48Point() && pointPreview == null)
                val built = createPasskeySheet(passkey, client, task) { choice ->
                    if (stillVisible() && (choice != PasskeyChoice.APPROVE ||
                            !previewMissing && (visual == null || b48ApprovalVisual === visual))
                    ) {
                        if (choice == PasskeyChoice.YOUR_TURN && ownerWrites(passkey)) writeMessage?.invoke(passkey)
                        else passkey.choose(choice)
                    }
                }
                val b48Label = visual?.summary?.let { b48Label(it.kind, it.key) }
                val body = if (previewMissing) stack().apply {
                    addView(b48Heading(checkNotNull(b48Label)))
                    addView(label(context.getString(R.string.b48_point_preview_unavailable),
                        LemmaTokens.Type.supporting, b48Muted()))
                    addView(button("Block", "Block this step") { if (stillVisible()) passkey.choose(PasskeyChoice.BLOCK) })
                } else built.content.apply {
                    if (b48Label != null) addView(b48Heading(b48Label), minOf(2, childCount))
                    if (pointPreview != null) addView(pointPreview, minOf(3, childCount))
                }
                val caption = if (usesV8Surfaces) "Review step" else "$client paused before this step"
                val header = approvalHeader(caption, built.approvalClock.takeIf { usesV8Surfaces }) {
                    if (stillVisible()) stop()
                }
                passkeySheet = built
                modal(body, built.title, header, surfaceId = R.id.b40_approval_sheet) {
                    if (stillVisible() && passkey.markPresented()) {
                        ticker?.close()
                        tick(version)
                    }
                }
            }
            approval != null -> renderApproval(approval, version)
            lineQuestions && visible && orderReview != null -> renderReceipt(checkNotNull(orderReview))
            usesV8Surfaces && visible && paymentPrompt != null && !paymentCheckoutVisible -> {
                renderPaymentSheet(checkNotNull(paymentPrompt), version)
            }
            setup != null -> {
                val current = checkNotNull(setup)
                val cancel = cancel@{
                    if (rev != version || setup !== current) return@cancel
                    current.panel?.hideKeyboard()
                    setup = null
                    render()
                }
                val shown = if (surfaceOptions.line) current.request.copy(client = recipient) else current.request
                val panel = createDriveSetup(shown, current.draft, surfaceOptions.v12, cancel) start@{ selection ->
                    if (rev != version || setup !== current) return@start
                    if (!current.start(selection) || setup !== current) return@start
                    setup = null
                    render()
                }
                current.panel = panel
                if (surfaceOptions.v12) {
                    val overlay = createV12SetupOverlay(panel.view,
                        context.getString(R.string.b47c_setup_title, shown.client), cancel)
                    column.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    tabTray.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(overlay, LayoutParams(MATCH, MATCH))
                    sheet = overlay
                    overlay.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                } else modal(panel.view, "Let $client drive")
            }
        }
        if ((visible || passkey != null || sessionPill != null) && ticker == null) tick(version)
        renderDriveDetail()
    }

    /** Only the running indicator is replaced. Paused, review and payment controls stay as before. */
    private fun renderSessionPill(visible: Boolean): Boolean {
        val driving = visible && state.mode == DriveMode.DRIVING && paymentPrompt == null &&
            state.approval == null && passkey == null
        val watching = watchPresentation?.takeIf {
            state.mode == DriveMode.STOPPED && setup == null && passkey == null && paymentPrompt == null
        }
        val listener = sessionPillListener
        if (!surfaceOptions.v12 || listener == null || (surfaceOptions.line && driving) || !driving && watching == null) {
            clearSessionPill()
            return false
        }
        if (sessionPill != null && pillWatch !== watching) clearSessionPill()
        pillWatch = watching
        val colors = surfaceOptions.palette(context)
        val previous = sessionPill
        val shown = previous ?: V12SessionPill(context) { clicked ->
            if (sessionPill === clicked) openSessionPill(PauseReason.TOUCH)
        }
        if (previous == null || pillPalette != colors) shown.applyPalette(colors)
        pillPalette = colors
        sessionPill = shown
        updateSessionPill(scheduler.nowMillis())
        page.foreground = GradientDrawable().apply {
            setColor(android.graphics.Color.TRANSPARENT)
            setStroke(dp(3), colors.actionBg.toInt())
        }
        if (previous == null) listener(shown)
        return true
    }

    private fun clearSessionPill() {
        if (sessionPill == null) return
        sessionPill = null
        pillWatch = null
        pillPalette = null
        page.foreground = null
        sessionPillListener?.invoke(null)
    }

    private fun updateSessionPill(now: Long): Long? {
        val shown = sessionPill ?: return null
        val watch = pillWatch
        val remaining = (watch?.expiresAt ?: sessionEnd) - now
        shown.update(watch?.client ?: client, watch != null, remaining)
        return sessionPillNextUpdate(remaining)
    }

    private fun openPillOnTouch(event: MotionEvent): Boolean {
        val shown = sessionPill ?: return false
        if (!hit(toolbar, shown, event)) return false
        openSessionPill(PauseReason.TOUCH)
        return true
    }

    private fun openPillOnKey(event: KeyEvent): Boolean {
        if (sessionPill?.hasFocus() != true || !isActivationKey(event)) return false
        openSessionPill(PauseReason.KEY)
        return true
    }

    private fun openSessionPill(reason: PauseReason) {
        if (sessionPill == null || sheet != null) return
        val watch = pillWatch
        val expiresAt = sessionEnd
        // A native chrome gesture still goes through the existing owner-input pause boundary.
        // Capture the indicator first: the pause can synchronously remove it from the toolbar.
        ownerInput(reason)
        if (!surfaceOptions.v12 || sessionPillListener == null || sheet != null ||
            paymentPrompt != null || state.approval != null || passkey != null
        ) return
        if (watch != null) {
            if (watchPresentation !== watch || state.mode != DriveMode.STOPPED || setup != null) return
        } else if (sessionEnd != expiresAt || state.mode !in setOf(DriveMode.DRIVING, DriveMode.YOU_ARE_DRIVING)) return

        val version = rev
        fun choose(action: () -> Unit) {
            if (rev != version || !sessionActionsVisible) return
            clearSheet()
            action()
        }
        val takeOverText = context.getString(R.string.b47c_take_over)
        val stopText = context.getString(if (watch != null) R.string.b47c_stop_watching else R.string.b47c_stop)
        val body = sheetBody().apply {
            addView(button(takeOverText, takeOverText) { choose(watch?.takeOver ?: takeOver) },
                LinearLayout.LayoutParams(MATCH, dp(48)))
            addView(button(stopText, stopText, danger = true) { choose(watch?.stop ?: stop) },
                LinearLayout.LayoutParams(MATCH, dp(48)))
        }
        if (watch == null && taskGroupHost != null) {
            val groupText = context.getString(R.string.b50_drive_group)
            body.addView(button(groupText, groupText) { choose(::showTaskGroup) })
            val endText = context.getString(R.string.b50_end_drive)
            body.addView(button(endText, endText) { choose(::showTaskEnd) })
        }
        sessionActionsVisible = true
        val title = context.getString(if (watch != null) R.string.b47c_watch_title else R.string.b47c_drive_title)
        modal(body, title, surfaceId = R.id.b47c_session_sheet)
    }

    private fun v8BandPresentation(now: Long): DriveBandPresentation? {
        if (paymentPrompt != null) return DriveBandPresentation(
            "Payment handoff",
            when {
                usesV12DrivePresentation && paymentCheckoutVisible && paymentLaunch.reported ->
                    "Finish in your UPI app, then return"
                paymentCheckoutVisible -> "Tap the site's UPI option"
                else -> "$client is paused"
            },
            amber = true,
        )
        val presentation = driveBandPresentation(state.mode, client, task, sessionEnd - now, state.handOff?.prompt)
        val lost = lostPage
        if (lost != null && surfaceOptions.line && state.mode == DriveMode.YOU_ARE_DRIVING && presentation != null)
            return presentation.copy(title = context.getString(if (lost.closed) R.string.line_drive_page_closed
                else R.string.line_drive_page_lost), amber = true, detail = context.getString(R.string.line_drive_paused), action = null)
        if (blockedOffer != null && state.mode == DriveMode.DRIVING && presentation != null)
            return presentation.copy(title = context.getString(R.string.line_drive_step_blocked), amber = true)
        if (pausedAside && presentation?.action == DriveBandAction.GIVE_BACK) {
            return presentation.copy(detail = context.getString(R.string.line_drive_aside_detail))
        }
        if (surfaceOptions.line && state.mode == DriveMode.DRIVING && presentation != null &&
            state.approval == null && passkey == null && sessionEnd > now &&
            activity?.blocked != true) {
            val progress = taskProgress?.invoke()
            if (progress != null) return presentation.withStep(progress)
        }
        val action = b48StepLabel
        return if (action != null && state.mode == DriveMode.DRIVING && presentation != null) presentation.copy(
            detail = listOf(action, presentation.detail).filter(String::isNotBlank).joinToString(" · "),
        ) else presentation
    }

    private fun showV8Band() {
        band.setPadding(0, 0, 0, 0)
        band.background = null
        val shown = buildV8Band(checkNotNull(v8BandPresentation(scheduler.nowMillis())))
        v8Band = shown
        bandStop = shown.stop
        shown.view.id = R.id.b40_drive_band
        band.addView(shown.view, LinearLayout.LayoutParams(MATCH, if (surfaceOptions.line) WRAP else dp(56)))
    }

    private fun buildV8Band(presentation: DriveBandPresentation): V8DriveBand {
        val payment = paymentPrompt
        val lost = lostPage
        val action = when {
            lost != null && surfaceOptions.line && payment == null -> lost.reopen?.let { reopen ->
                val words = context.getString(R.string.line_drive_open_again)
                button(words, words) {
                    if (lostPage !== lost || !isAttachedToWindow || !hasWindowFocus() || !surfaceOptions.line ||
                        state.mode != DriveMode.YOU_ARE_DRIVING || sessionEnd <= scheduler.nowMillis()) return@button
                    val success = runCatching(reopen).getOrDefault(false)
                    if (lostPage === lost) {
                        lostPage = if (success) null else LostPage(lost.closed, null)
                        render()
                    }
                }
            }
            payment != null && paymentCheckoutVisible ->
                button(if (paymentLaunch.reported) "Done, I paid" else "Give back",
                    "Give back to $recipient after your payment handover", primary = true) { returnFromPayment(payment) }
            presentation.action == DriveBandAction.TAKE_OVER -> button("Take over", "Take over browsing", press = takeOver)
            pausedAside && presentation.action == DriveBandAction.GIVE_BACK -> {
                val title = context.getString(R.string.line_drive_continue)
                val version = rev
                button(title, title) {
                    if (version == rev && pausedAside && surfaceOptions.line && sessionEnd > scheduler.nowMillis() &&
                        state.mode == DriveMode.YOU_ARE_DRIVING && paymentPrompt == null &&
                        state.approval == null && passkey == null) giveBack()
                }
            }
            presentation.action == DriveBandAction.GIVE_BACK -> button("Give back", "Give back to $recipient", press = giveBack)
            else -> null
        }
        val stopDescription = if (payment == null) "Stop $recipient's drive session" else "Cancel payment handover and stop Drive"
        if (surfaceOptions.line) return createLineBand(state.mode, presentation, action, stopDescription, stop,
            pausedAside, ::toggleActivity)
        return createV8DriveBand(presentation, action, stopDescription, stop)
    }

    internal var orderPage: ((PaymentPrompt) -> GeckoDriveBrowser.OrderPage?)? = null
    private var orderReview: DriveOrderReview? = null
    private var orderReminder: ((Reminder, () -> Boolean, (Undo?) -> Unit) -> Unit)? = null

    fun setOrderReminder(create: ((Reminder, () -> Boolean, (Undo?) -> Unit) -> Unit)?) {
        if (orderReminder === create) return
        orderReminder = create
        if (orderReview != null) {
            orderReview = null
            render()
        }
    }

    /** Return is an Owner tap. Keep the drive paused while confirming and reviewing the local result. */
    private fun returnFromPayment(payment: PaymentPrompt) {
        if (paymentPrompt !== payment || orderReview != null) return
        val source = orderPage
        if (!lineQuestions || source == null) return giveBack()
        if (!hasWindowFocus() || !isAttachedToWindow || sessionEnd <= scheduler.nowMillis()) return
        val local = source(payment)
        orderReview = DriveOrderReview(payment, local)
        render()
    }

    private fun renderReceipt(review: DriveOrderReview) {
        fun current() = orderReview === review && lineQuestions && isAttachedToWindow && hasWindowFocus() &&
            state.mode != DriveMode.STOPPED && sessionEnd > scheduler.nowMillis() &&
            paymentPrompt === review.payment && review.page?.current?.invoke() != false
        val body = review.content(this, ::current, ::render, orderReminder) { resume ->
            if (current()) {
                orderReview = null
                paymentCheckoutVisible = true
                if (resume) giveBack()
                render()
            }
        }
        val title = context.getString(R.string.line_order_title)
        modal(body, title, approvalHeader(title) { if (orderReview === review) stop() }, R.id.b40_payment_sheet)
    }

    private fun renderPaymentSheet(payment: PaymentPrompt, version: Long) {
        val body = createPaymentSheet(payment, paymentPayee, {
            if (rev == version && paymentPrompt === payment) revealPaymentCheckout()
        }, {
            if (rev == version && paymentPrompt === payment) retryPayment()
        }, {
            if (rev == version && paymentPrompt === payment) returnFromPayment(payment)
        })
        val header = approvalHeader("UPI payment") { if (rev == version && paymentPrompt === payment) stop() }
        modal(body, "UPI payment", header, surfaceId = R.id.b40_payment_sheet)
    }

    private fun revealPaymentCheckout() {
        // The B24 boundary launches the chooser from a physical tap on the site's own UPI option.
        paymentCheckoutVisible = true
        render()
    }

    private fun showPaymentRetry() {
        handOffOverlay.visibility = VISIBLE
        companionStrip.visibility = if (companionStripHost == null) VISIBLE else GONE
        handOff.setPadding(dp(16), dp(10), dp(16), dp(12))
        handOff.background = round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderSubtle)
        handOff.addView(label("Checkout is paused. Continue when you're ready.", LemmaTokens.Type.supporting, palette.textSecondary))
        handOff.addView(button("Continue checkout", "Continue checkout", press = retryPayment))
    }

    // This cache is UI-only. It has no route back into the agent screenshot store.
    private val taskPictures = mutableMapOf<Int, Bitmap>()

    internal fun rememberPicture(index: Int, masked: Bitmap) {
        val log = activity ?: return
        if (!surfaceOptions.line || state.mode != DriveMode.DRIVING || !isAttachedToWindow ||
            paymentPrompt != null || sessionEnd <= scheduler.nowMillis() || index in taskPictures ||
            masked.isRecycled || masked.width <= 0 || masked.height <= 0) return
        // A small independent RGB copy, never the runner's mutable pixels or its JPEG.
        val scale = minOf(1f, 288f / maxOf(masked.width, masked.height))
        val thumb = Bitmap.createBitmap(maxOf(1, (masked.width * scale).roundToInt()),
            maxOf(1, (masked.height * scale).roundToInt()), Bitmap.Config.RGB_565)
        android.graphics.Canvas(thumb).drawBitmap(masked, null, android.graphics.Rect(0, 0, thumb.width, thumb.height),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        taskPictures[index] = thumb
        log.retainedPictures.add(index)
        if (activityExpanded) renderActivity()
    }

    private fun clearTaskPictures() {
        activity?.retainedPictures?.clear()
        taskPictures.values.forEach { if (!it.isRecycled) it.eraseColor(android.graphics.Color.BLACK) }
        taskPictures.clear()
    }

    internal fun stepPicture(entry: DriveActivityEntry): View? {
        if (!surfaceOptions.line || state.mode == DriveMode.STOPPED || paymentPrompt != null) return null
        val picture = taskPictures[entry.localPicture ?: return null] ?: return null
        return ImageView(context).apply {
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            adjustViewBounds = true
            maxHeight = dp(168)
            contentDescription = context.getString(R.string.line_drive_local_picture, entry.time.orEmpty())
            setImageBitmap(picture)
        }
    }

    private fun observeActivity() {
        activityObservation?.close()
        activityObservation = if (isAttachedToWindow) activity?.observe {
            clearBlockedOffer()
            renderActivity()
        } else null
    }

    private fun taskModeButton(): Button? {
        val host = taskGroupHost ?: return null
        val binding = host.tabs().singleOrNull { it.selected }?.identity?.binding ?: return null
        val text = context.getString(if (binding.profile == DriveTabProfile.PRIVATE)
            R.string.b50_mode_private else R.string.b50_mode_personal)
        return button(text, text) {
            if (taskGroupHost === host && host.canSwitch()) showTaskProfileSwitch(binding.tabRef)
        }.apply { isEnabled = host.canSwitch() }
    }

    private fun renderActivity() {
        activityInput.removeAllViews()
        activityToggle = null
        activityModeButton = null
        if (state.mode == DriveMode.STOPPED) activityExpanded = false
        val visible = usesV8Surfaces && sessionEnd > 0 && state.mode != DriveMode.STOPPED && paymentPrompt == null
        activityInput.visibility = if (visible) VISIBLE else GONE
        if (!visible) return
        val steps = if (activityExpanded) localizedActivity() else emptyList()
        val summary = activity?.let { log ->
            if (surfaceOptions.line && log.coverage != null) "${log.coverage} · ${log.elapsed}" else log.summary
        }
        val (card, toggle) = createActivityCard(summary ?: "No activity yet", steps, activityExpanded, ::toggleActivity)
        taskModeButton()?.let { mode ->
            activityModeButton = mode
            card.addView(mode)
            val groupText = context.getString(R.string.b50_drive_group)
            card.addView(button(groupText, groupText, press = ::showTaskGroup))
        }
        card.id = R.id.b40_activity_card
        activityToggle = toggle
        activityInput.addView(card, LayoutParams(MATCH, WRAP).apply {
            marginStart = dp(12)
            marginEnd = dp(12)
            bottomMargin = dp(6)
        })
    }

    private fun toggleActivity() {
        val expanded = !activityExpanded
        ownerInput(PauseReason.TOUCH)
        if (state.mode == DriveMode.STOPPED) return
        activityExpanded = expanded
        renderActivity()
    }

    private fun openActivityOnTouch(event: MotionEvent): Boolean {
        // DriveInputFrame normally pauses on ACTION_DOWN. Stay must leave the pending request intact.
        activityModeButton?.let { if (it.isEnabled && hit(activityInput, it, event)) return it.performClick() }
        val header = activityToggle ?: return false
        return hit(activityInput, header, event) && header.performClick()
    }

    private fun openActivityOnKey(event: KeyEvent): Boolean {
        activityModeButton?.let { if (it.isEnabled && it.hasFocus() && isActivationKey(event)) return it.performClick() }
        val header = activityToggle ?: return false
        return header.hasFocus() && isActivationKey(event) && header.performClick()
    }

    private fun renderOrderConfirmation() {
        clearOrderConfirmation()
        val receipt = orderReceipt ?: return
        if (!usesV8Surfaces || setup != null || !receipt.confirmation.visibleFor(state.mode, paymentPrompt != null)) return
        val view = createOrderConfirmation(receipt.confirmation, task, localizedActivity()) {
            if (orderReceipt === receipt) {
                orderReceipt = null
                clearOrderConfirmation()
                receipt.openOrder()
            }
        }
        view.id = R.id.b40_order_confirmation
        browserView?.let {
            browserAccessibility = it.importantForAccessibility
            it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        orderConfirmation = view
        page.addView(view, LayoutParams(MATCH, MATCH))
    }

    private fun clearOrderConfirmation() {
        orderConfirmation?.let(page::removeView)
        browserAccessibility?.let { browserView?.importantForAccessibility = it }
        browserAccessibility = null
        orderConfirmation = null
    }

    private fun showPaymentBand(payment: PaymentPrompt) {
        band.setBackgroundColor(palette.trustYoursSubtle.toInt())
        band.setPadding(dp(12), dp(8), dp(8), dp(4))
        band.addView(label(payment.text, LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (payment.canRetry) band.addView(button("Continue checkout", "Continue checkout", press = retryPayment))
        band.addView(horizontal().apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(button("Give back to Claude", "Confirm payment finished and give back to Claude", press = giveBack))
            val stopButton = button("Stop", "Cancel payment handover and stop Drive", danger = true, press = stop)
            bandStop = stopButton
            addView(stopButton)
        })
    }

    private fun showBand() {
        band.setPadding(0, 0, 0, 0)
        val yours = state.mode == DriveMode.YOUR_TURN || state.mode == DriveMode.YOU_ARE_DRIVING
        val tone = if (yours) palette.trustYours else palette.trustAi
        val tint = if (yours) palette.trustYoursSubtle else palette.trustAiSubtle
        val title = when (state.mode) {
            DriveMode.DRIVING -> "$client is driving"
            DriveMode.WAITING_FOR_YOU -> "Waiting for you"
            DriveMode.YOUR_TURN -> "Your turn"
            DriveMode.YOU_ARE_DRIVING -> "You are driving"
            DriveMode.STOPPED -> return
        }
        band.setBackgroundColor(tint.toInt())
        val row = horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        val indicator = View(context).apply {
            background = round(tone, LemmaTokens.Shape.round)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(indicator, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        val copy = stack()
        copy.addView(label(title, LemmaTokens.Type.supporting, palette.textPrimary, bold = true).apply {
            setLines(1)
            ellipsize = TextUtils.TruncateAt.END
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
        bandDetail = label("", LemmaTokens.Type.caption, if (b48Look != null) b48Muted() else palette.textSecondary).apply {
            setLines(2)
            ellipsize = TextUtils.TruncateAt.END
        }.also(copy::addView)
        row.addView(copy, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU) {
            row.addView(button("Take over", "Take over browsing", press = takeOver))
        } else if (state.mode == DriveMode.YOU_ARE_DRIVING) {
            row.addView(button("Give back", "Give back to $recipient", press = giveBack))
        }
        val stopButton = button("Stop", "Stop $recipient's drive session", danger = true, press = stop)
        bandStop = stopButton
        row.addView(stopButton)
        band.addView(row)
    }

    private fun stopOnBandTouch(event: MotionEvent): Boolean {
        val button = bandStop ?: return false
        if (!hit(bandInput, button, event)) return false
        stop()
        return true
    }

    private fun groupStop(): Button? = (trayContent.getChildAt(0) as? DriveGroupView)?.stopControl

    private fun stopOnTrayTouch(event: MotionEvent): Boolean {
        val button = v8TrayBand?.stop ?: groupStop() ?: return false
        if (!hit(tabTray, button, event)) return false
        stop()
        return true
    }

    private fun hit(frame: View, button: View, event: MotionEvent): Boolean {
        val bandPosition = IntArray(2).also(frame::getLocationOnScreen)
        val buttonPosition = IntArray(2).also(button::getLocationOnScreen)
        val x = bandPosition[0] + event.x - buttonPosition[0]
        val y = bandPosition[1] + event.y - buttonPosition[1]
        return x >= 0 && y >= 0 && x < button.width && y < button.height
    }

    private fun stopOnBandKey(event: KeyEvent): Boolean {
        if (bandStop?.hasFocus() != true || !isActivationKey(event)) return false
        stop()
        return true
    }

    private fun stopOnTrayKey(event: KeyEvent): Boolean {
        if ((v8TrayBand?.stop ?: groupStop())?.hasFocus() != true || !isActivationKey(event)) return false
        stop()
        return true
    }

    private fun isActivationKey(event: KeyEvent): Boolean = event.action == KeyEvent.ACTION_DOWN &&
        (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_SPACE)

    private fun showHandOff(info: DriveHandOff) {
        handOff.id = R.id.b40_your_turn_reason
        handOffOverlay.visibility = if (usesV8Surfaces || info.target == null) VISIBLE else INVISIBLE
        companionStrip.visibility = if (usesV8Surfaces && companionStripHost == null) VISIBLE else GONE
        val radius = if (usesV8Surfaces) LemmaTokens.Shape.radius3 else 0f
        handOff.background = round(palette.surfaceRaised, radius, palette.borderSubtle)
        handOff.setPadding(dp(16), dp(if (usesV12DrivePresentation) 16 else 10), dp(16), dp(12))
        val prompt = if (usesV8Surfaces) info.prompt else "Your turn: ${info.prompt.replaceFirstChar { it.lowercase() }}"
        if (usesV12DrivePresentation) {
            handOff.addView(chip("Your turn", palette.statusWarning, palette.statusWarningSubtle))
            handOff.addView(sheetHeadline(prompt))
        } else handOff.addView(heading(prompt))
        handOff.addView(label(info.explanation,
            if (usesV12DrivePresentation) LemmaTokens.Type.body else LemmaTokens.Type.supporting, palette.textSecondary))
        handOff.addView(horizontal().apply {
            if (usesV12DrivePresentation) setPadding(0, dp(12), 0, 0)
            addView(button("Give back to $recipient", "Give back to $recipient", press = giveBack))
            if (!usesV8Surfaces) addView(button("Stop", "Stop $recipient's drive session", danger = true, press = stop))
        })
        placeHandOff(null)
    }

    private fun placeHandOff(bounds: RectF?) {
        if (usesV8Surfaces) return
        val params = handOffOverlay.layoutParams as LayoutParams
        val top = bounds != null && bounds.centerY() >= page.height / 2f
        val space = if (bounds == null) page.height
            else if (top) bounds.top.toInt() else page.height - bounds.bottom.toInt()
        val available = (space - dp(8)).coerceAtLeast(0)
        val width = page.width
        val height = if (width <= 0 || page.height <= 0) WRAP else {
            handOff.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val uncovered = minOf(available, handOff.measuredHeight)
            if (uncovered >= minOf(handOff.measuredHeight, page.height / 3)) uncovered
            else minOf(handOff.measuredHeight, page.height / 2)
        }
        val gravity = if (top) Gravity.TOP else Gravity.BOTTOM
        if (params.gravity != gravity || params.height != height) {
            params.gravity = gravity
            params.height = height
            handOffOverlay.layoutParams = params
        }
    }

    private fun refreshHighlight(version: Long) {
        val driving = state.mode == DriveMode.DRIVING
        val target = if (driving) state.activeTarget else state.handOff?.target
        if (target == null || locating) return
        locating = true
        val publication = if (driving) locateForDisplay(target) else locate(target)
        publication.whenComplete { bounds, _ ->
            scheduler.dispatch {
                if (rev == version) {
                    locating = false
                    if (isAttachedToWindow) {
                        if (driving) {
                            paintDrivingTarget(target, bounds)
                        } else {
                            placeHandOff(bounds)
                            handOffOverlay.visibility = VISIBLE
                            highlight.set(null, bounds, palette.trustYours)
                        }
                    }
                }
            }
        }
    }

    private fun paintDrivingTarget(target: StepTarget, bounds: RectF?) {
        highlight.set(if (sessionPill != null) null else palette.trustAi, bounds, palette.trustAi,
            bounds?.let { target.name.ifBlank { target.role.ifBlank { "Selected element" } } }, palette.textOnAction)
    }

    internal fun afterReadOutline(target: StepTarget, read: () -> Unit) {
        val version = rev
        locateForDisplay(target).whenComplete { bounds, _ ->
            scheduler.dispatch {
                if (version != rev || bounds == null || !isAttachedToWindow) read()
                else {
                    paintDrivingTarget(target, bounds)
                    postOnAnimation { postOnAnimation(read) }
                }
            }
        }
    }

    private fun renderApproval(approval: DriveApproval, version: Long) {
        val first = shownApprovalId != approval.id
        shownApprovalId = approval.id
        val content = if (usesV8Surfaces) sheetBody() else stack().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        val siteApproval = approval.kind == StepKind.NAVIGATE || approval.kind == StepKind.TAB_OPEN
        val caption = when {
            !usesV8Surfaces -> "$client wants to"
            siteApproval -> "Site approval"
            else -> "Review step"
        }
        if (usesV8Surfaces) approvalClock = countdownLabel()
        val header = approvalHeader(caption, approvalClock) { if (rev == version) stop() }
        // The approval modal covers the activity card. Keep the same selected-tab control reachable.
        if (taskGroupHost?.canSwitch?.invoke() == true) taskModeButton()?.let { header.addView(it) }
        modal(content, "Approve a step", header, surfaceId = R.id.b40_approval_sheet)
        if (first && approval.target?.requestMethod == null) {
            showApproval(approval, version, content)
            return
        }
        val pending = label("Checking the preview", LemmaTokens.Type.supporting, palette.textSecondary)
        content.addView(pending)
        refreshApproval(approval).whenComplete { preview, error ->
            scheduler.dispatch {
                val bitmap = preview?.bitmap
                if (rev == version && state.approval === approval && preview != null && error == null &&
                    (approval.target?.requestMethod == null || bitmap != null)
                ) {
                    // Keep the laid-out Stop button available while the verified body replaces the placeholder.
                    content.removeView(pending)
                    showApproval(approval, version, content, bitmap)
                    ticker?.close()
                    tick(version)
                } else bitmap?.recycle()
            }
        }
    }

    private fun approvalHeader(caption: String, clock: TextView? = null, stopAction: () -> Unit): LinearLayout =
        if (lineQuestions) lineQuestionHeader(caption, recipient, clock, stopAction, ::isActivationKey)
        else (if (usesV8Surfaces) stack() else panel()).apply {
        setPadding(if (usesV8Surfaces) dp(16) else paddingLeft, if (usesV8Surfaces) 0 else paddingTop,
            if (usesV8Surfaces) dp(12) else paddingRight, 0)
        addView(horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            if (usesV8Surfaces) minimumHeight = dp(56)
            val color = if (usesV8Surfaces) palette.textPrimary else palette.trustAi
            val size = if (usesV12DrivePresentation) LemmaTokens.Type.body
                else if (usesV8Surfaces) LemmaTokens.Type.supporting else LemmaTokens.Type.caption
            addView(label(caption, size, color, bold = true),
                LinearLayout.LayoutParams(0, WRAP, 1f))
            clock?.let { addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginEnd = dp(8) }) }
            addView(button("Stop", "Stop $recipient's drive session", danger = true, press = stopAction).apply {
                setOnTouchListener { view, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) view.performClick()
                    true
                }
                setOnKeyListener { view, _, event -> isActivationKey(event) && view.performClick() }
            })
        })
        if (usesV8Surfaces) addView(divider(), LinearLayout.LayoutParams(MATCH, dp(1)))
    }

    private fun showApproval(approval: DriveApproval, version: Long, content: LinearLayout, screenedCrop: Bitmap? = null) {
        val target = approval.target
        if (target?.requestMethod != null && screenedCrop == null) return
        val address = approval.displayAddress ?: "Address hidden"
        val visual = b48ApprovalVisual?.takeIf { it.owner === approval }
        val action = if (usesV8Surfaces && approval.kind in setOf(StepKind.NAVIGATE, StepKind.TAB_OPEN)) {
            if (approval.kind == StepKind.TAB_OPEN) "Open $address in a new tab?" else "Open $address?"
        } else b48Label(approval.kind, visual?.summary?.key) ?: actionName(approval.kind, target)
        val table = if (usesV8Surfaces) detailsTable().apply { id = R.id.b40_approval_details } else content
        if (usesV8Surfaces) {
            content.addView(chip("Waiting for approval", palette.statusWarning, palette.statusWarningSubtle))
            content.addView(sheetHeadline(action))
            fieldRow(table, "Site", address)
        } else {
            content.addView(if (b48Look != null && visual != null && b48Label(approval.kind, visual.summary.key) != null) b48Heading(action)
                else heading(action))
            content.addView(label(address, LemmaTokens.Type.caption, palette.textSecondary, mono = true))
        }
        b48ApprovalReady = when {
            approval.kind.isB48Point() -> {
                val row = visual?.let { pointApprovalRow(it) }
                if (row != null) content.addView(row)
                else content.addView(label(context.getString(R.string.b48_point_preview_unavailable),
                    LemmaTokens.Type.caption, b48Muted()))
                row != null
            }
            approval.kind == StepKind.KEY -> visual?.canPresent == true && visual.summary.key != null
            else -> true
        }
        val image = ImageView(context).apply {
            contentDescription = "Preview of ${target?.name.orEmpty().ifEmpty { "the selected element" }}"
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = GONE
        }
        cropReady = target == null
        if (target != null) {
            content.addView(image, LinearLayout.LayoutParams(MATCH, dp(84)).apply { topMargin = dp(8) })
            val preview: CompletableFuture<Bitmap?> = if (screenedCrop != null) {
                CompletableFuture.completedFuture(screenedCrop)
            } else crop(target)
            preview.whenComplete { bitmap, _ ->
                scheduler.dispatch {
                    if (rev != version) {
                        bitmap?.recycle()
                    } else {
                        cropReady = bitmap != null
                        if (bitmap != null) {
                            image.background = round(palette.surfaceSunken, LemmaTokens.Shape.radius2, palette.borderSubtle)
                            image.setImageBitmap(bitmap)
                            image.visibility = VISIBLE
                        } else {
                            content.addView(label("Element preview unavailable. You can only block this step.", LemmaTokens.Type.caption, palette.textSecondary),
                                content.indexOfChild(image) + 1)
                        }
                    }
                }
            }
        }
        b48PressedButton(approval.kind, target)?.let { fieldRow(table, "Button", it) }
        if (target != null && (target.formMethod != null || target.requestMethod != null)) {
            table.addView(heading("Fields to submit"))
            if (target.fields.isEmpty()) table.addView(label("No fields", LemmaTokens.Type.supporting, palette.textSecondary))
            for (field in target.fields) fieldRow(table, field.name, if (field.masked) "••••" else field.value,
                field.masked, field.type.announcement)
        }
        when (approval.kind) {
            StepKind.TYPE -> fieldRow(table, "Text to enter", approval.textToEnter.orEmpty())
            StepKind.SELECT -> fieldRow(table, "Option", target?.choiceLabel.orEmpty())
            StepKind.CHECK -> fieldRow(table, "Set to", if (approval.checked == true) "Checked" else "Unchecked")
            else -> Unit
        }
        if (task.isNotBlank()) fieldRow(table, "Your task", task)
        if (usesV8Surfaces) {
            content.addView(table, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
            content.addView(sheetNotice("Approve only this step"), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
        }
        fun choose(choice: ApprovalChoice) {
            if (rev == version && state.approval === approval &&
                (choice == ApprovalChoice.BLOCK || b48ApprovalReady && cropReady &&
                    (visual == null || b48ApprovalVisual === visual))
            ) decide(approval.id, choice)
        }
        val choices = horizontal()
        val block = button("Block", "Block this step", press = { choose(ApprovalChoice.BLOCK) }).apply {
            isEnabled = false
        }
        blockChoice = block
        choices.addView(block, LinearLayout.LayoutParams(0, WRAP, 1f))
        val allow = button("Allow once", "Allow this step once", primary = true) {
            choose(ApprovalChoice.ALLOW_ONCE)
        }.apply { isEnabled = false }
        choices.addView(allow, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(8) })
        content.addView(choices, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        val footer = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
        val allowSession = if (approval.allowForSession) {
            val sites = approval.sessionOrigins
            val action = if (sites.size == 1) "Allow on this site for this session" else "Allow on these sites for this session"
            val description = "$action, ${sites.joinToString(", ")}"
            button(action, description) {
                choose(ApprovalChoice.ALLOW_FOR_SESSION)
            }.apply { isEnabled = false }.also { footer.addView(it, LinearLayout.LayoutParams(0, WRAP, 1f)) }
        } else null
        if (approval.allowForSession) {
            content.addView(label(approval.sessionOrigins.joinToString(" · "), LemmaTokens.Type.caption, palette.textSecondary, mono = true))
        }
        approvalButtons = listOfNotNull(allow, allowSession)
        if (!usesV8Surfaces) {
            val timer = FrameLayout(context).apply {
                approvalRing = ApprovalRing(context, palette.trustAi.toInt(), palette.borderSubtle.toInt()).also {
                    addView(it, LayoutParams(MATCH, MATCH))
                }
                approvalClock = label("", LemmaTokens.Type.caption, palette.textSecondary, mono = true).also {
                    addView(it, LayoutParams(WRAP, WRAP, Gravity.CENTER))
                }
            }
            footer.addView(timer, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginStart = dp(8) })
        }
        content.addView(footer)
        content.addView(label("Orders, payments and passwords come back to you.", LemmaTokens.Type.caption, palette.textSecondary))
    }

    private fun tick(version: Long) {
        if (rev != version) return
        val now = scheduler.nowMillis()
        val activeReview = orderReview
        if (activeReview != null && (!lineQuestions || now >= sessionEnd || paymentPrompt !== activeReview.payment ||
                activeReview.page?.current?.invoke() == false)) {
            orderReview = null
            render()
            return
        }
        val pillDelay = updateSessionPill(now)
        if (usesV8Surfaces) {
            if (yourTurnTimeout.expired(now)) {
                if (surfaceOptions.line) {
                    stop()
                    android.widget.Toast.makeText(context, R.string.line_drive_wait_ended, android.widget.Toast.LENGTH_LONG).show()
                } else takeOver()
                if (rev != version) return
            }
            v8BandPresentation(now)?.let {
                v8Band?.update(it)
                v8TrayBand?.update(it)
            }
        }
        val remaining = ((sessionEnd - now + 59_999) / 60_000).coerceAtLeast(0)
        bandDetail?.text = if (state.mode == DriveMode.DRIVING) {
            listOfNotNull(b48StepLabel, task, "$remaining min left").filter(String::isNotBlank).joinToString(" · ")
        } else listOf("$client is paused", task).filter(String::isNotBlank).joinToString(" · ")
        val approval = state.approval
        val enableAt = approval?.shownAt?.plus(StepRunner.APPROVAL_TAP_GUARD_MS)
        passkeySheet?.tick()
        if (approval != null) {
            val countdown = ApprovalCountdown(approval.expiresAt - now)
            approvalClock?.let { clock ->
                if (usesV8Surfaces) setApprovalCountdown(clock, countdown)
                else {
                    clock.text = countdown.display
                    clock.contentDescription = countdown.announcement("Approval time left")
                }
            }
            val ready = now >= checkNotNull(enableAt) && now < approval.expiresAt
            blockChoice?.isEnabled = ready
            approvalButtons.forEach { it.isEnabled = ready && cropReady && b48ApprovalReady }
            val total = (approval.expiresAt - approval.shownAt).coerceAtLeast(1)
            approvalRing?.update((approval.expiresAt - now).toFloat() / total)
        }
        val tracking = state.mode == DriveMode.YOUR_TURN || state.mode == DriveMode.DRIVING && state.activeTarget != null
        if (tracking && isAttachedToWindow) refreshHighlight(version)
        val interval = when {
            enableAt != null && now < enableAt -> minOf(100L, enableAt - now)
            approval != null || passkeySheet != null || tracking -> 100L
            pillDelay != null -> pillDelay
            else -> 1_000L
        }
        if (isAttachedToWindow) ticker = scheduler.after(minOf(interval, pillDelay ?: interval)) {
            tick(version)
        }
    }

    private fun modal(
        content: LinearLayout, title: String, header: View? = null, surfaceId: Int = View.NO_ID,
        onPresented: (() -> Unit)? = null,
    ) {
        val restyled = surfaceId != View.NO_ID && (usesV8Surfaces ||
            surfaceOptions.v12 && surfaceId == R.id.b47c_session_sheet)
        val question = lineQuestions && restyled && header != null
        val wide = resources.configuration.screenWidthDp >= 700
        if (question) {
            // The native question owns its own fixed Stop. Do not also paint one through the scrim.
            listOfNotNull(bandStop, v8TrayBand?.stop, groupStop()).filter { it.visibility == VISIBLE }.forEach {
                coveredStops += it
                it.visibility = INVISIBLE
            }
            (header?.tag as? String)?.let { caption ->
                content.addView(heading(caption).apply {
                    lineAppearance(LineTypes.assistant)
                    setPadding(0, 0, 0, dp(12))
                }, 0, LinearLayout.LayoutParams(MATCH, WRAP))
            }
        }
        val overlay = FrameLayout(context).apply {
            if (!restyled) setBackgroundColor((LemmaTokens.warmGraphite.surfaceSunken.toInt() and 0x00ffffff) or 0x66000000)
            isClickable = true
            if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title
        }
        val panel = object : LinearLayout(context) {
            private var onFirstDraw = onPresented

            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                val notify = onFirstDraw ?: return
                if (!isAttachedToWindow || !isShown || windowVisibility != VISIBLE || width == 0 || height == 0) return
                onFirstDraw = null
                notify()
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val height = MeasureSpec.getSize(heightMeasureSpec)
                val limit = if (question) (height - dp(44)).coerceAtLeast(0) else (height * .88f).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            elevation = dp(8).toFloat()
            background = if (question) context.lineShape(LineFill.sheet, 30).apply {
                val r = dp(30).toFloat()
                if (!wide) cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            } else if (restyled && usesV12DrivePresentation && surfaceId != R.id.b47c_session_sheet)
                round(palette.surfaceOverlay, LemmaTokens.Shape.radius4, palette.borderSubtle)
            else if (restyled) round(palette.surfaceOverlay, LemmaTokens.Shape.radius3, palette.borderSubtle)
            else round(palette.surfaceOverlay, LemmaTokens.Shape.radius4)
            if (restyled) id = surfaceId
            header?.let { addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
            addView(ScrollView(context).apply {
                addView(content, LayoutParams(MATCH, WRAP))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        if (restyled) {
            val scrim = View(context).apply {
                setBackgroundColor(if (question) {
                    val alpha = if (context.lineNight) .72f else .5f
                    (LineFill.scrim.of(context) and 0xffffff) or ((alpha * 255).toInt() shl 24)
                } else if (palette == LemmaTokens.v8WarmGraphite) 0x8c000000.toInt() else 0x61181716)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            overlay.addView(scrim, LayoutParams(MATCH, MATCH))
            overlay.addView(panel, LayoutParams(
                if (question && wide) dp(560) else MATCH, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                if (!question) {
                    marginStart = dp(16)
                    marginEnd = dp(16)
                }
            })
            positionSheet = {
                val bottomInset = toolbar.height
                applyBottomMargin(scrim, bottomInset)
                applyBottomMargin(panel, bottomInset + dp(if (question && !wide) 0 else 12))
            }.also { it() }
        } else overlay.addView(panel, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        column.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        tabTray.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(overlay, LayoutParams(MATCH, MATCH))
        sheet = overlay
        overlay.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun applyBottomMargin(view: View, margin: Int) {
        val params = view.layoutParams as LayoutParams
        if (params.bottomMargin == margin) return
        params.bottomMargin = margin
        view.layoutParams = params
    }

    private fun clearSheet() {
        personalSheetShowing = false
        setup?.let { current ->
            current.panel?.let { current.draft = it.selection() }
            current.panel = null
        }
        positionSheet = null
        sessionActionsVisible = false
        coveredStops.forEach { it.visibility = VISIBLE }
        coveredStops.clear()
        sheet?.let(::removeView)
        sheet = null
        passkeySheet = null
        approvalClock = null
        approvalRing = null
        blockChoice = null
        approvalButtons = emptyList()
        cropReady = false
        b48ApprovalReady = false
        tabTray.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        column.importantForAccessibility = if (tabTray.visibility == VISIBLE) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private class ApprovalRing(context: Context, private val foreground: Int, private val track: Int) : View(context) {
        private val bounds = RectF()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
        }
        private var fraction = 1f

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun update(fraction: Float) {
            this.fraction = fraction.coerceIn(0f, 1f)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val inset = paint.strokeWidth * 2
            bounds.set(inset, inset, width - inset, height - inset)
            paint.color = track
            canvas.drawOval(bounds, paint)
            paint.color = foreground
            canvas.drawArc(bounds, -90f, fraction * 360f, false, paint)
        }
    }

    internal fun startAfterEditing(editor: EditText, start: () -> Unit) {
        editor.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(editor.windowToken, 0)
        val version = rev
        val deadline = scheduler.nowMillis() + 2_000L
        fun tryStart() {
            if (rev != version || !editor.isAttachedToWindow || scheduler.nowMillis() >= deadline) return
            val imeVisible = (browserView as? DriveGeckoView)?.keyboardVisible() == true
            if (imeVisible) scheduler.after(40, ::tryStart) else start()
        }
        tryStart()
    }

    internal fun panel() = stack().apply {
        setPadding(dp(16), dp(9), dp(16), dp(20))
        val grab = View(context).apply {
            background = round(palette.borderDefault, LemmaTokens.Shape.round)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(grab, LinearLayout.LayoutParams(dp(30), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(12)
        })
    }

    internal fun fieldRow(
        parent: LinearLayout, name: String, value: String, masked: Boolean = false, type: String? = null,
    ) {
        parent.addView(detailRow(name, value, masked, type))
    }

    internal fun detailRow(
        name: String, value: String, masked: Boolean = false, type: String? = null, fallback: String = "Empty",
    ): LinearLayout {
        val row = (if (lineQuestions) stack() else horizontal()).apply {
            setPadding(0, dp(8), 0, dp(8))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            val spoken = if (masked) "sensitive value masked"
                else listOfNotNull(value.ifEmpty { fallback.lowercase() }, type).joinToString(", ")
            contentDescription = "$name, $spoken"
        }
        row.addView(label(name, LemmaTokens.Type.supporting, palette.textSecondary).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, if (lineQuestions) LinearLayout.LayoutParams(MATCH, WRAP) else LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(label(value.ifEmpty { fallback },
            if (usesV12DrivePresentation) LemmaTokens.Type.body else LemmaTokens.Type.supporting,
            palette.textPrimary, bold = usesV8Surfaces).apply {
            gravity = if (usesV8Surfaces) Gravity.START else Gravity.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, if (lineQuestions) LinearLayout.LayoutParams(MATCH, WRAP) else LinearLayout.LayoutParams(0, WRAP, 2f).apply { marginStart = dp(6) })
        return row
    }

    internal fun heading(text: String) = label(text, LemmaTokens.Type.subhead, palette.textPrimary, bold = true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    /** B48 labels take the host's v12 text colour when its v12 look is on, else the palette's own. */
    internal fun b48Heading(text: String) = if (b48Look == null) heading(text)
        else label(text, LemmaTokens.Type.subhead, b48Colors.text.toLong() and 0xFFFFFFFFL, bold = true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }

    internal fun b48Muted(): Long = b48Colors.muted.toLong() and 0xFFFFFFFFL

    internal fun countdownLabel() = label("", LemmaTokens.Type.caption, palette.textSecondary, mono = true).apply {
        id = R.id.b40_approval_countdown
        maxLines = 2
        maxWidth = dp(132)
    }

    internal fun setApprovalCountdown(view: TextView, countdown: ApprovalCountdown) {
        val caption = "Expires in ${countdown.display}"
        if (view.text.toString() == caption) return
        view.text = caption
        if (lineQuestions) view.lineAppearance(LineTypes.second,
            if (countdown.finalMinute || countdown.expired) LineWords.alarmWords else LineWords.quiet)
        else view.setTextColor((if (countdown.finalMinute || countdown.expired) palette.statusWarning else palette.textSecondary).toInt())
        view.contentDescription = countdown.announcement("Approval time left")
    }

    internal fun label(value: String, size: Float, color: Long, bold: Boolean = false, mono: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color.toInt())
            typeface = context.resources.getFont(when {
                mono -> R.font.lemma_drive_numbers_regular
                bold -> R.font.lemma_drive_body_semibold
                else -> R.font.lemma_drive_body_regular
            })
            if (lineQuestions) lineAppearance(
                if (bold) LineTypes.section else if (size >= LemmaTokens.Type.body) LineTypes.read else LineTypes.second,
                if (color == palette.textSecondary) LineWords.quiet else LineWords.words,
            )
        }

    internal fun button(
        text: String, description: String, primary: Boolean = false, danger: Boolean = false, press: () -> Unit,
    ) = Button(context).apply {
        this.text = text
        contentDescription = description
        isAllCaps = false
        gravity = Gravity.CENTER
        textSize = LemmaTokens.Type.supporting
        typeface = context.resources.getFont(R.font.lemma_drive_body_semibold)
        minimumHeight = dp(LemmaTokens.Shape.button)
        minimumWidth = dp(if (usesV8Surfaces) LemmaTokens.Shape.button else LemmaTokens.Shape.touch)
        minWidth = minimumWidth
        minHeight = minimumHeight
        setPadding(dp(if (usesV12DrivePresentation) 12 else 9), dp(5), dp(if (usesV12DrivePresentation) 12 else 9), dp(5))
        val fg = if (primary) palette.textOnAction else if (danger) palette.statusDangerMenu else palette.textPrimary
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(palette.textDisabled.toInt(), fg.toInt()),
        ))
        val fill = if (primary) palette.actionBg else if (usesV8Surfaces) palette.surfaceRaised else palette.surfaceMuted
        background = RippleDrawable(
            ColorStateList.valueOf(palette.statePressed.toInt()),
            round(fill, if (usesV12DrivePresentation) LemmaTokens.Shape.radius3 else LemmaTokens.Shape.radius2,
                if (usesV12DrivePresentation && primary) null else palette.borderSubtle),
            null,
        )
        if (lineQuestions) questionStyle(primary, danger)
        setOnClickListener { if (isEnabled) press() }
    }

    internal fun round(fill: Long, radius: Float, stroke: Long? = null) = GradientDrawable().apply {
        setColor(fill.toInt())
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it.toInt()) }
    }

    internal fun stack() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    internal fun horizontal() = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    internal fun dp(value: Number) = (value.toFloat() * resources.displayMetrics.density).roundToInt()

    private fun localizedActivity() = (if (surfaceOptions.line) activity?.timeline() else activity?.steps).orEmpty().map { entry ->
        entry.copy(localizedLabel = b48Label(entry.kind, entry.key))
    }

    private fun actionName(kind: StepKind, target: StepTarget?): String {
        val action = when (kind) {
            StepKind.CLICK -> "Tap"
            StepKind.TYPE -> "Type in"
            StepKind.SELECT -> "Select an option in"
            StepKind.CHECK -> "Change"
            StepKind.DOWNLOAD -> "Download"
            StepKind.NAVIGATE -> "Open a page"
            StepKind.TAB_OPEN -> "Open a tab"
            StepKind.TAB_SWITCH -> "Switch tabs"
            StepKind.TAB_CLOSE -> "Close a tab"
            StepKind.BACK -> "Go back"
            StepKind.FORWARD -> "Go forward"
            StepKind.RELOAD -> "Reload"
            StepKind.SCROLL -> "Scroll"
            StepKind.READ_MAP -> "Read this page"
            StepKind.KEY, StepKind.TYPE_FOCUSED, StepKind.POINT_TAP, StepKind.POINT_DRAG,
            StepKind.POINT_SCROLL, StepKind.WAIT -> return checkNotNull(b48Label(kind))
        }
        val name = target?.name?.ifBlank { "the selected ${target.role}" }
        return if (name == null) action else "$action $name"
    }

    private class Highlight(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val labelPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = resources.getFont(R.font.lemma_drive_body_semibold)
        }
        private var edge: Long? = null
        private var box: RectF? = null
        private var outline = 0L
        private var description: String? = null
        private var labelColor = 0L

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun set(edge: Long?, bounds: RectF?, outline: Long, description: String? = null, labelColor: Long = 0L) {
            this.edge = edge
            box = bounds
            this.outline = outline
            this.description = description
            this.labelColor = labelColor
            val text = description?.takeIf { bounds != null }
            contentDescription = text?.let { "Active drive target, $it" }
            importantForAccessibility = if (text == null) IMPORTANT_FOR_ACCESSIBILITY_NO else IMPORTANT_FOR_ACCESSIBILITY_YES
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val density = resources.displayMetrics.density
            edge?.let {
                paint.strokeWidth = 2f * density
                paint.color = it.toInt()
                canvas.drawRect(density, density, width - density, height - density, paint)
            }
            box?.let {
                paint.strokeWidth = 3f * density
                paint.color = outline.toInt()
                canvas.drawRoundRect(it, 6f * density, 6f * density, paint)
                val label = description ?: return@let
                labelPaint.textSize = android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, LemmaTokens.Type.caption, resources.displayMetrics,
                )
                labelPaint.color = labelColor.toInt()
                val pad = 6f * density
                val available = (width - 2f * pad).coerceAtLeast(0f)
                val shown = TextUtils.ellipsize(label, labelPaint, available, TextUtils.TruncateAt.END).toString()
                val badgeWidth = minOf(width.toFloat(), labelPaint.measureText(shown) + 2 * pad)
                val badgeHeight = labelPaint.textSize + 2 * pad
                val left = it.left.coerceIn(0f, (width - badgeWidth).coerceAtLeast(0f))
                val top = if (it.top >= badgeHeight) it.top - badgeHeight else it.top
                paint.style = Paint.Style.FILL
                canvas.drawRoundRect(left, top, left + badgeWidth, top + badgeHeight, pad, pad, paint)
                canvas.drawText(shown, left + pad, top + pad - labelPaint.ascent(), labelPaint)
                paint.style = Paint.Style.STROKE
            }
        }

    }

    internal companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}

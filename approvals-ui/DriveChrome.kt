// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.ColorStateList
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
import org.lemma.browser.agent.approval.PasskeyChoice
import org.lemma.browser.agent.approval.PasskeyPrompt
import org.lemma.browser.agent.payment.PaymentPrompt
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
    private val column = stack()
    private val page = FrameLayout(context)
    private val band = stack()
    private var bandStop: View? = null
    private val bandInput = DriveInputFrame(context, ownerInput, ::stopOnBandTouch, ::stopOnBandKey)
    private val handOff = stack()
    private val handOffOverlay = ScrollView(context).apply {
        visibility = GONE
        addView(handOff, LayoutParams(MATCH, WRAP))
    }
    private val toolbar = DriveInputFrame(context, ownerInput)
    private val tabTray = DriveInputFrame(context, ownerInput).apply { visibility = GONE }
    private val trayColumn = stack()
    private val trayStatus = horizontal().apply { gravity = Gravity.CENTER_VERTICAL }
    private val trayContent = FrameLayout(context)
    private var browserView: View? = null
    private val toastLayer = FrameLayout(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val highlight = Highlight(context)
    private var sheet: FrameLayout? = null
    private var shownApprovalId: Long? = null
    private var ticker: AutoCloseable? = null
    private var toastTimer: AutoCloseable? = null
    private class Setup(val request: DriveSetupRequest, val start: (DriveSetupSelection) -> Boolean) {
        var draft = DriveSetupSelection(request.selectedPreset, request.minutes, request.historySearch, request.task)
        var panel: DriveSetupPanel? = null
    }

    private var setup: Setup? = null
    private var state = DriveState(DriveMode.STOPPED)
    private var passkey: PasskeyPrompt? = null
    private var passkeySheet: PasskeySheet? = null
    private var paymentPrompt: PaymentPrompt? = null
    private var retryPayment: () -> Unit = {}
    private var client = "Claude"
    private var task = ""
    private var sessionEnd = 0L
    private var rev = 0L
    private var bandDetail: TextView? = null
    private var approvalClock: TextView? = null
    private var approvalRing: ApprovalRing? = null
    private var blockChoice: Button? = null
    private var approvalButtons: List<Button> = emptyList()
    private var cropReady = false
    private var locating = false
    internal var palette = colors
        private set

    init {
        setBackgroundColor(colors.surfacePage.toInt())
        page.addView(highlight, LayoutParams(MATCH, MATCH))
        page.addView(handOffOverlay, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        column.addView(page, LinearLayout.LayoutParams(MATCH, 0, 1f))
        bandInput.addView(band, LayoutParams(MATCH, WRAP))
        column.addView(bandInput, LinearLayout.LayoutParams(MATCH, WRAP))
        column.addView(toolbar, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(column, LayoutParams(MATCH, MATCH))
        trayColumn.addView(trayStatus, LinearLayout.LayoutParams(MATCH, WRAP))
        trayColumn.addView(trayContent, LinearLayout.LayoutParams(MATCH, 0, 1f))
        tabTray.addView(trayColumn, LayoutParams(MATCH, MATCH))
        addView(tabTray, LayoutParams(MATCH, MATCH))
        addView(toastLayer, LayoutParams(MATCH, MATCH))
        render()
    }

    fun setBrowserView(view: View) {
        browserView?.let(page::removeView)
        browserView = view
        page.addView(view, 0, LayoutParams(MATCH, MATCH))
    }

    fun setToolbar(view: View?) {
        toolbar.removeAllViews()
        if (view != null) toolbar.addView(view, LayoutParams(MATCH, WRAP))
    }

    /** Mount the host's tab tray below its native session indicator. */
    fun setTabTray(view: View?) {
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
        trayStatus.visibility = if (sessionEnd > 0 && state.mode != DriveMode.STOPPED) VISIBLE else GONE
        if (trayStatus.visibility != VISIBLE) return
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
        palette = colors
        setBackgroundColor(colors.surfacePage.toInt())
        render()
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
        this.state = state
        this.passkey = approval
        this.paymentPrompt = payment
        this.retryPayment = retry
        this.client = client
        this.task = task
        this.sessionEnd = expiresAt
        if (state.mode != DriveMode.STOPPED && expiresAt > 0) setup = null
        retired?.cancel()
        render()
    }

    fun showSetup(request: DriveSetupRequest, start: (DriveSetupSelection) -> Boolean) {
        if (sessionEnd > 0 && state.mode != DriveMode.STOPPED) return
        setup = Setup(request, start)
        render()
    }

    /** Call from the activity's Back handler while a native sheet is displayed. */
    fun dismissSheet(): Boolean {
        passkey?.let {
            it.choose(PasskeyChoice.BLOCK)
            return true
        }
        val approval = state.approval
        if (approval != null) {
            decide(approval.id, ApprovalChoice.BLOCK)
            return true
        }
        if (setup == null) return false
        setup = null
        render()
        return true
    }

    fun tabBadge(tab: DriveTab): View = if (tab.openedByChat) {
        label("C", LemmaTokens.Type.caption, palette.trustAi, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            background = round(palette.trustAiSubtle, LemmaTokens.Shape.round)
            contentDescription = "$client’s tab"
        }
    } else View(context).apply { visibility = GONE }

    fun showBlocked() {
        toastTimer?.close()
        toastLayer.removeAllViews()
        val notice = label("Step blocked", LemmaTokens.Type.supporting, palette.trustBlocked, bold = true).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = round(palette.trustBlockedSubtle, LemmaTokens.Shape.radius2, palette.trustBlocked)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        toastLayer.addView(notice, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(14)
        })
        toastTimer = scheduler.after(3_000) { toastLayer.removeView(notice) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        render()
    }

    override fun onDetachedFromWindow() {
        val retired = passkey
        passkey = null
        ticker?.close()
        toastTimer?.close()
        toastLayer.removeAllViews()
        clearSheet()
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
        locating = false
        highlight.set(null, null, palette.trustYours)
        val visible = sessionEnd > 0 && state.mode != DriveMode.STOPPED
        bandInput.visibility = if (visible) VISIBLE else GONE
        bandStop = null
        handOffOverlay.visibility = GONE
        renderTrayStatus()
        if (visible) {
            val payment = paymentPrompt
            if (payment != null) {
                showPaymentBand(payment)
            } else {
                when (state.mode) {
                    DriveMode.DRIVING -> highlight.set(palette.trustAi, null, palette.trustYours)
                    DriveMode.YOUR_TURN -> state.handOff?.let(::showHandOff)
                    else -> Unit
                }
                showBand()
            }
        }
        val approval = state.approval
        if (approval == null) shownApprovalId = null
        val passkey = this.passkey
        when {
            passkey != null -> {
                fun stillVisible() = this.passkey === passkey && rev == version && isAttachedToWindow &&
                    isShown && windowVisibility == VISIBLE
                val built = createPasskeySheet(passkey, client, task) { choice ->
                    if (stillVisible()) passkey.choose(choice)
                }
                val header = approvalHeader("$client paused before this step") { if (stillVisible()) stop() }
                passkeySheet = built
                modal(built.content, built.title, header) {
                    if (stillVisible() && passkey.markPresented()) {
                        ticker?.close()
                        tick(version)
                    }
                }
            }
            approval != null -> renderApproval(approval, version)
            setup != null -> {
                val current = checkNotNull(setup)
                val panel = createDriveSetup(current.request, current.draft) start@{ selection ->
                    if (rev != version || setup !== current) return@start
                    if (!current.start(selection) || setup !== current) return@start
                    setup = null
                    render()
                }
                current.panel = panel
                modal(panel.view, "Let $client drive")
            }
        }
        if ((visible || passkey != null) && ticker == null) tick(version)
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
        bandDetail = label("", LemmaTokens.Type.caption, palette.textSecondary).apply {
            setLines(2)
            ellipsize = TextUtils.TruncateAt.END
        }.also(copy::addView)
        row.addView(copy, LinearLayout.LayoutParams(0, WRAP, 1f))
        if (state.mode == DriveMode.DRIVING || state.mode == DriveMode.WAITING_FOR_YOU) {
            row.addView(button("Take over", "Take over browsing", press = takeOver))
        } else if (state.mode == DriveMode.YOU_ARE_DRIVING) {
            row.addView(button("Give back", "Give back to $client", press = giveBack))
        }
        val stopButton = button("Stop", "Stop $client's drive session", danger = true, press = stop)
        bandStop = stopButton
        row.addView(stopButton)
        band.addView(row)
    }

    private fun stopOnBandTouch(event: MotionEvent): Boolean {
        val button = bandStop ?: return false
        val bandPosition = IntArray(2).also(bandInput::getLocationOnScreen)
        val buttonPosition = IntArray(2).also(button::getLocationOnScreen)
        val x = bandPosition[0] + event.x - buttonPosition[0]
        val y = bandPosition[1] + event.y - buttonPosition[1]
        if (x < 0 || y < 0 || x >= button.width || y >= button.height) return false
        stop()
        return true
    }

    private fun stopOnBandKey(event: KeyEvent): Boolean {
        if (bandStop?.hasFocus() != true || !isActivationKey(event)) return false
        stop()
        return true
    }

    private fun isActivationKey(event: KeyEvent): Boolean = event.action == KeyEvent.ACTION_DOWN &&
        (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_SPACE)

    private fun showHandOff(info: DriveHandOff) {
        handOffOverlay.visibility = if (info.target == null) VISIBLE else INVISIBLE
        handOff.background = round(palette.surfaceRaised, 0f, palette.borderSubtle)
        handOff.setPadding(dp(16), dp(10), dp(16), dp(12))
        handOff.addView(heading("Your turn: ${info.prompt.replaceFirstChar { it.lowercase() }}"))
        handOff.addView(label(info.explanation, LemmaTokens.Type.supporting, palette.textSecondary))
        handOff.addView(horizontal().apply {
            addView(button("Give back to $client", "Give back to $client", press = giveBack))
            addView(button("Stop", "Stop $client's drive session", danger = true, press = stop))
        })
        placeHandOff(null)
    }

    private fun placeHandOff(bounds: RectF?) {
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
        highlight.set(palette.trustAi, bounds, palette.trustAi,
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
        val content = stack().apply { setPadding(dp(16), 0, dp(16), dp(20)) }
        val header = approvalHeader("$client wants to") { if (rev == version) stop() }
        modal(content, "Approve a step", header)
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

    private fun approvalHeader(caption: String, stopAction: () -> Unit): LinearLayout = panel().apply {
        setPadding(paddingLeft, paddingTop, paddingRight, 0)
        addView(horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(caption, LemmaTokens.Type.caption, palette.trustAi, bold = true),
                LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(button("Stop", "Stop $client's drive session", danger = true, press = stopAction).apply {
                setOnTouchListener { view, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) view.performClick()
                    true
                }
                setOnKeyListener { view, _, event -> isActivationKey(event) && view.performClick() }
            })
        })
    }

    private fun showApproval(approval: DriveApproval, version: Long, content: LinearLayout, screenedCrop: Bitmap? = null) {
        val target = approval.target
        if (target?.requestMethod != null && screenedCrop == null) return
        content.addView(heading(actionName(approval.kind, target)))
        content.addView(label(approval.displayAddress ?: "Address hidden", LemmaTokens.Type.caption, palette.textSecondary, mono = true))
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
                            content.addView(label("Element preview unavailable", LemmaTokens.Type.caption, palette.textSecondary), 3)
                        }
                    }
                }
            }
        }
        if (target != null && (target.formMethod != null || target.requestMethod != null)) {
            content.addView(heading("Fields to submit"))
            if (target.fields.isEmpty()) content.addView(label("No fields", LemmaTokens.Type.supporting, palette.textSecondary))
            for (field in target.fields) fieldRow(content, field.name, if (field.masked) "••••" else field.value,
                field.masked, field.type.announcement)
        }
        when (approval.kind) {
            StepKind.TYPE -> fieldRow(content, "Text to enter", approval.textToEnter.orEmpty())
            StepKind.SELECT -> fieldRow(content, "Option", target?.choiceLabel.orEmpty())
            StepKind.CHECK -> fieldRow(content, "Set to", if (approval.checked == true) "Checked" else "Unchecked")
            else -> Unit
        }
        if (task.isNotBlank()) fieldRow(content, "Your task", task)
        fun choose(choice: ApprovalChoice) {
            if (rev == version && state.approval === approval) decide(approval.id, choice)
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
        val timer = FrameLayout(context).apply {
            approvalRing = ApprovalRing(context, palette.trustAi.toInt(), palette.borderSubtle.toInt()).also {
                addView(it, LayoutParams(MATCH, MATCH))
            }
            approvalClock = label("", LemmaTokens.Type.caption, palette.textSecondary, mono = true).also {
                addView(it, LayoutParams(WRAP, WRAP, Gravity.CENTER))
            }
        }
        footer.addView(timer, LinearLayout.LayoutParams(dp(54), dp(54)).apply { marginStart = dp(8) })
        content.addView(footer)
        content.addView(label("Orders, payments and passwords come back to you.", LemmaTokens.Type.caption, palette.textSecondary))
    }

    private fun tick(version: Long) {
        if (rev != version) return
        val now = scheduler.nowMillis()
        val remaining = ((sessionEnd - now + 59_999) / 60_000).coerceAtLeast(0)
        bandDetail?.text = if (state.mode == DriveMode.DRIVING) {
            listOf(task, "$remaining min left").filter(String::isNotBlank).joinToString(" · ")
        } else listOf("$client is paused", task).filter(String::isNotBlank).joinToString(" · ")
        val approval = state.approval
        val enableAt = approval?.shownAt?.plus(StepRunner.APPROVAL_TAP_GUARD_MS)
        passkeySheet?.tick()
        if (approval != null) {
            val seconds = ((approval.expiresAt - now + 999L) / 1_000L).coerceAtLeast(0)
            approvalClock?.text = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
            approvalClock?.contentDescription = "Approval time left, ${seconds / 60} minutes ${seconds % 60} seconds"
            val ready = now >= checkNotNull(enableAt) && now < approval.expiresAt
            blockChoice?.isEnabled = ready
            approvalButtons.forEach { it.isEnabled = ready && cropReady }
            val total = (approval.expiresAt - approval.shownAt).coerceAtLeast(1)
            approvalRing?.update((approval.expiresAt - now).toFloat() / total)
        }
        val tracking = state.mode == DriveMode.YOUR_TURN || state.mode == DriveMode.DRIVING && state.activeTarget != null
        if (tracking && isAttachedToWindow) refreshHighlight(version)
        val interval = when {
            enableAt != null && now < enableAt -> minOf(100L, enableAt - now)
            approval != null || passkeySheet != null || tracking -> 100L
            else -> 1_000L
        }
        if (isAttachedToWindow) ticker = scheduler.after(interval) {
            tick(version)
        }
    }

    private fun modal(content: LinearLayout, title: String, header: View? = null, onPresented: (() -> Unit)? = null) {
        val overlay = FrameLayout(context).apply {
            setBackgroundColor((LemmaTokens.warmGraphite.surfaceSunken.toInt() and 0x00ffffff) or 0x66000000)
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
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((height * 0.88f).toInt(), MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            elevation = dp(8).toFloat()
            background = round(palette.surfaceOverlay, LemmaTokens.Shape.radius4)
            header?.let { addView(it, LinearLayout.LayoutParams(MATCH, WRAP)) }
            addView(ScrollView(context).apply {
                addView(content, LayoutParams(MATCH, WRAP))
            }, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        overlay.addView(panel, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        column.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        tabTray.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(overlay, LayoutParams(MATCH, MATCH))
        sheet = overlay
        overlay.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun clearSheet() {
        setup?.let { current ->
            current.panel?.let { current.draft = it.selection() }
            current.panel = null
        }
        sheet?.let(::removeView)
        sheet = null
        passkeySheet = null
        approvalClock = null
        approvalRing = null
        blockChoice = null
        approvalButtons = emptyList()
        cropReady = false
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

    internal fun fieldRow(parent: LinearLayout, name: String, value: String, masked: Boolean = false, type: String? = null) {
        val row = horizontal().apply {
            setPadding(0, dp(8), 0, dp(8))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            val spoken = if (masked) "sensitive value masked" else listOfNotNull(value.ifEmpty { "empty" }, type).joinToString(", ")
            contentDescription = "$name, $spoken"
        }
        row.addView(label(name, LemmaTokens.Type.supporting, palette.textSecondary).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        row.addView(label(value.ifEmpty { "Empty" }, LemmaTokens.Type.supporting, palette.textPrimary).apply {
            gravity = Gravity.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, WRAP, 2f).apply { marginStart = dp(6) })
        parent.addView(row)
    }

    internal fun heading(text: String) = label(text, LemmaTokens.Type.subhead, palette.textPrimary, bold = true).apply {
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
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
        minimumWidth = dp(LemmaTokens.Shape.touch)
        minWidth = minimumWidth
        minHeight = minimumHeight
        setPadding(dp(9), dp(5), dp(9), dp(5))
        val fg = if (primary) palette.textOnAction else if (danger) palette.statusDangerMenu else palette.textPrimary
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(palette.textDisabled.toInt(), fg.toInt()),
        ))
        background = RippleDrawable(
            ColorStateList.valueOf(palette.statePressed.toInt()),
            round(if (primary) palette.actionBg else palette.surfaceMuted, LemmaTokens.Shape.radius2, palette.borderSubtle),
            null,
        )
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

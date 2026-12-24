// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import org.lemma.browser.core.R
import org.lemma.browser.approvals.look.*
import kotlin.math.roundToInt

enum class SetupRuleColor { ALLOW, ASK, YOUR_TURN, BLOCK }

data class DriveSetupRule(val decision: SetupRuleColor, val description: String)

data class DriveSetupPreset(val id: String, val label: String, val rules: List<DriveSetupRule>)

data class DriveSetupRequest(
    val client: String,
    val host: String,
    val task: String,
    val presets: List<DriveSetupPreset>,
    val selectedPreset: String,
    val minutes: Int = 30,
    val historySearch: Boolean = false,
) {
    init {
        require(presets.isNotEmpty() && presets.any { it.id == selectedPreset })
        require(minutes in setOf(15, 30, 60))
    }
}

data class DriveSetupSelection(val preset: String, val minutes: Int, val historySearch: Boolean, val task: String)

internal class DriveSetupPanel(
    val view: LinearLayout,
    val selection: () -> DriveSetupSelection,
    private val editor: EditText,
    private val v12: Boolean,
) {
    private var outsideDown: Pair<Float, Float>? = null
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop

    fun hideKeyboard() = hideSetupKeyboard(editor, view)

    fun dismissKeyboard(): Boolean {
        if (!v12 || !editor.setupImeVisible()) return false
        hideSetupKeyboard(editor, view)
        return true
    }

    fun hideKeyboardOutside(event: MotionEvent) {
        if (!v12) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val position = IntArray(2).also(editor::getLocationOnScreen)
                outsideDown = if (editor.setupImeVisible() &&
                    (event.rawX < position[0] || event.rawX >= position[0] + editor.width ||
                        event.rawY < position[1] || event.rawY >= position[1] + editor.height)
                ) event.rawX to event.rawY else null
            }
            MotionEvent.ACTION_MOVE -> outsideDown?.let { (x, y) ->
                if (kotlin.math.abs(event.rawX - x) > touchSlop || kotlin.math.abs(event.rawY - y) > touchSlop) {
                    outsideDown = null
                }
            }
            MotionEvent.ACTION_UP -> {
                val down = outsideDown
                outsideDown = null
                if (down != null && kotlin.math.abs(event.rawX - down.first) <= touchSlop &&
                    kotlin.math.abs(event.rawY - down.second) <= touchSlop && editor.setupImeVisible()
                ) hideSetupKeyboard(editor, view)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> outsideDown = null
        }
    }
}

private fun View.setupImeVisible(): Boolean {
    val insets = rootWindowInsets ?: return false
    if (Build.VERSION.SDK_INT >= 30) return insets.isVisible(WindowInsets.Type.ime())
    val visible = Rect()
    getWindowVisibleDisplayFrame(visible)
    return rootView.height - visible.height() - insets.stableInsetTop - insets.stableInsetBottom >
        100 * resources.displayMetrics.density
}

private fun hideSetupKeyboard(editor: EditText, layout: LinearLayout) {
    editor.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(editor.windowToken, 0)
    editor.clearFocus()
    layout.requestFocus()
}

internal fun DriveChrome.createDriveSetup(
    request: DriveSetupRequest,
    draft: DriveSetupSelection,
    v12: Boolean = false,
    cancel: () -> Unit = {},
    start: (DriveSetupSelection) -> Unit,
): DriveSetupPanel {
    var preset = request.presets.first { it.id == draft.preset }
    var duration = draft.minutes
    val layout = (if (v12) sheetBody() else panel()).apply { if (v12) isFocusableInTouchMode = true }
    if (v12) {
        layout.addView(label(context.getString(R.string.b47c_setup_intro), LemmaTokens.Type.supporting, palette.textSecondary))
    } else {
        layout.addView(label("${request.client} asks to drive your browser", LemmaTokens.Type.caption, palette.trustAi, bold = true))
        layout.addView(label("Let ${request.client} drive", LemmaTokens.Type.headline, palette.textPrimary).apply {
            typeface = context.resources.getFont(R.font.lemma_drive_display_medium)
        })
    }
    layout.addView(label(if (v12) context.getString(R.string.b47c_setup_task) else "Task · in your words", LemmaTokens.Type.supporting, palette.textSecondary).apply {
        setPadding(0, dp(12), 0, dp(6))
    })
    val task = object : EditText(context) {
        private var handlingBack = false

        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
            if (v12 && keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    handlingBack = setupImeVisible()
                }
                if (handlingBack) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        handlingBack = false
                        if (!event.isCanceled) hideSetupKeyboard(this, layout)
                    }
                    return true
                }
            }
            return super.onKeyPreIme(keyCode, event)
        }
    }.apply {
        hint = "Your task"
        contentDescription = "Task · in your words"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        if (v12) {
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
        }
        setText(draft.task)
        textSize = LemmaTokens.Type.body
        setTextColor(palette.textPrimary.toInt())
        setHintTextColor(palette.textSecondary.toInt())
        typeface = context.resources.getFont(R.font.lemma_drive_body_regular)
        if (lineQuestions) {
            lineAppearance(LineTypes.read)
            setHintTextColor(LineWords.quiet.of(context))
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        background = if (lineQuestions) context.lineShape(LineFill.tint, 18) else round(palette.surfaceRaised, LemmaTokens.Shape.radius3, palette.borderDefault)
        setPadding(dp(12), dp(9), dp(12), dp(9))
    }
    layout.addView(task, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    layout.addView(label("From ${request.client} · ${request.host}", LemmaTokens.Type.caption, palette.textSecondary).apply {
        setPadding(0, dp(8), 0, dp(8))
    })
    layout.addView(label(if (v12) context.getString(R.string.b47c_setup_session_type) else "Rules for this session", LemmaTokens.Type.supporting, palette.textPrimary, bold = true))
    val presets = (if (v12) stack() else horizontal()).apply {
        if (v12) {
            background = if (lineQuestions) context.lineShape(LineFill.tint, 24)
                else round(palette.surfaceMuted, LemmaTokens.Shape.radius3, palette.borderSubtle)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
    }
    val rules = stack()
    val presetButtons = mutableMapOf<String, Button>()
    fun markPreset() {
        for ((id, choice) in presetButtons) {
            choice.isSelected = id == preset.id
            if (lineQuestions) {
                choice.lineAppearance(LineTypes.button, if (choice.isSelected) LineWords.buttonWords else LineWords.words)
                choice.background = context.lineShape(if (choice.isSelected) LineFill.fieldButton else LineFill.tint, 24)
                continue
            }
            choice.setTextColor((if (choice.isSelected) palette.selectionFg else palette.textPrimary).toInt())
            choice.background = round(
                if (choice.isSelected) palette.selectionSubtle else palette.surfaceMuted, LemmaTokens.Shape.radius2,
            )
        }
        rules.removeAllViews()
        for (rule in preset.rules) {
            val name = when (rule.decision) {
                SetupRuleColor.ALLOW -> "Allow"
                SetupRuleColor.ASK -> "Ask me"
                SetupRuleColor.YOUR_TURN -> "Your turn"
                SetupRuleColor.BLOCK -> "Block"
            }
            val tone = when (rule.decision) {
                SetupRuleColor.ALLOW -> palette.statusSuccess
                SetupRuleColor.ASK -> palette.trustAi
                SetupRuleColor.YOUR_TURN -> palette.trustYours
                SetupRuleColor.BLOCK -> palette.trustBlocked
            }
            rules.addView(horizontal().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label(name, LemmaTokens.Type.supporting, tone, bold = true),
                    LinearLayout.LayoutParams(dp(85), DriveChrome.WRAP))
                addView(label(rule.description, LemmaTokens.Type.supporting, palette.textSecondary),
                    LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
                setPadding(0, dp(6), 0, dp(6))
                if (v12) minimumHeight = dp(48)
            })
        }
    }
    for (option in request.presets) {
        val button = button(option.label, "${option.label} preset") {
            preset = option
            markPreset()
        }
        presetButtons[option.id] = button
        if (v12) {
            button.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            presets.addView(button, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP).apply {
                bottomMargin = dp(2)
            })
        } else presets.addView(button, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
    }
    layout.addView(presets, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    layout.addView(rules)
    markPreset()

    layout.addView(label(if (v12) context.getString(R.string.b47c_setup_time_limit) else "Length",
        LemmaTokens.Type.supporting, palette.textPrimary, bold = true))
    val durations = horizontal().apply {
        if (v12) {
            background = if (lineQuestions) context.lineShape(LineFill.tint, 24)
                else round(palette.surfaceMuted, LemmaTokens.Shape.radius3, palette.borderSubtle)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
    }
    val timeButtons = mutableMapOf<Int, Button>()
    fun markDuration() {
        for ((minutes, option) in timeButtons) {
            option.isSelected = minutes == duration
            if (lineQuestions) {
                option.lineAppearance(LineTypes.button, if (option.isSelected) LineWords.buttonWords else LineWords.words)
                option.background = context.lineShape(if (option.isSelected) LineFill.fieldButton else LineFill.tint, 24)
                continue
            }
            option.setTextColor((if (option.isSelected) palette.selectionFg else palette.textPrimary).toInt())
            option.background = round(
                if (option.isSelected) palette.selectionSubtle else palette.surfaceMuted, LemmaTokens.Shape.radius2,
            )
        }
    }
    for ((minutes, caption) in listOf(15 to "15 min", 30 to "30 min", 60 to (if (v12) context.getString(R.string.b47c_setup_hour) else "1 h"))) {
        val option = button(caption, "$minutes minutes") {
            duration = minutes
            markDuration()
        }
        timeButtons[minutes] = option
        durations.addView(option, LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
    }
    markDuration()
    layout.addView(durations)
    val history = Switch(context).apply {
        text = if (v12) context.getString(R.string.b47c_setup_history) else "History search"
        contentDescription = "Allow browsing history search"
        setTextColor(palette.textPrimary.toInt())
        textSize = LemmaTokens.Type.supporting
        typeface = context.resources.getFont(R.font.lemma_drive_body_regular)
        thumbTintList = ColorStateList.valueOf(palette.actionBg.toInt())
        trackTintList = ColorStateList.valueOf(palette.surfaceTrack.toInt())
        isChecked = draft.historySearch
        minHeight = dp(LemmaTokens.Shape.button)
        if (lineQuestions) {
            lineAppearance(LineTypes.row)
            minHeight = dp(58)
            thumbTintList = ColorStateList.valueOf(LineWords.words.of(context))
            trackTintList = ColorStateList.valueOf(LineFill.tint2.of(context))
        }
    }
    layout.addView(history)
    fun selection() = DriveSetupSelection(preset.id, duration, history.isChecked, task.text.toString())
    val startButton = button("Start", "Start ${request.client}'s drive session", primary = true) {
        val chosen = selection()
        startAfterEditing(task) { start(chosen) }
    }
    val notice = label("Touch the page at any time to take over.", LemmaTokens.Type.caption, palette.textSecondary).apply {
        setPadding(0, dp(8), 0, 0)
    }
    if (v12) {
        layout.addView(notice)
        val actions = horizontal().apply {
            setPadding(0, dp(12), 0, 0)
        }
        val cancelText = context.getString(R.string.b47c_setup_cancel)
        actions.addView(button(cancelText, cancelText, press = cancel).apply { id = R.id.b47c_setup_cancel },
            LinearLayout.LayoutParams(0, if (lineQuestions) DriveChrome.WRAP else dp(48), 1f))
        actions.addView(startButton.apply { id = R.id.b47c_setup_start },
            LinearLayout.LayoutParams(0, if (lineQuestions) DriveChrome.WRAP else dp(48), 1f).apply { marginStart = dp(8) })
        layout.addView(actions, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    } else {
        layout.addView(startButton, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
        layout.addView(notice)
    }
    return DriveSetupPanel(layout, ::selection, task, v12)
}

/** A native setup-only overlay: the browser's chrome stays in its existing row. */
internal fun DriveChrome.createV12SetupOverlay(content: LinearLayout, title: String, close: () -> Unit): FrameLayout {
    val header = stack().apply {
        setPadding(dp(16), dp(8), dp(8), 0)
        addView(View(context).apply {
            background = round(palette.borderDefault, LemmaTokens.Shape.round)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(30), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(horizontal().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(heading(title), LinearLayout.LayoutParams(0, DriveChrome.WRAP, 1f))
            addView(button(context.getString(R.string.b47c_setup_close_glyph),
                context.getString(R.string.b47c_setup_close), press = close).apply { id = R.id.b47c_setup_close },
                LinearLayout.LayoutParams(dp(48), dp(48)))
        }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    }
    val panel = stack().apply {
        id = R.id.b47c_setup_sheet
        background = if (lineQuestions) context.lineShape(LineFill.sheet, 30)
            else round(palette.surfaceOverlay, LemmaTokens.Shape.radius3, palette.borderSubtle)
        clipToOutline = true
        elevation = dp(8).toFloat()
        addView(header, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
        addView(ScrollView(context).apply {
            id = R.id.b47c_setup_scroll
            addView(content, FrameLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
        }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP))
    }
    return V12SetupOverlay(context, panel).apply {
        isClickable = true
        if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title
        setBackgroundColor(if (lineQuestions) {
            val alpha = if (context.lineNight) .72f else .5f
            (LineFill.scrim.of(context) and 0xffffff) or ((alpha * 255).toInt() shl 24)
        } else if (palette == LemmaTokens.v8WarmGraphite) 0x8c000000.toInt() else 0x61181716)
    }
}

/** Size only the drawer, not the browser, to the unobscured portion of the owner window. */
private class V12SetupOverlay(context: Context, private val panel: View) : FrameLayout(context) {
    private val visible = Rect()
    private var measuredAvailable = -1
    private val layoutObserver = ViewTreeObserver.OnGlobalLayoutListener {
        if (availableHeight(height) != measuredAvailable) requestLayout()
    }

    init { addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun availableHeight(height: Int): Int {
        if (!setupImeVisible()) return height
        getWindowVisibleDisplayFrame(visible)
        val origin = IntArray(2)
        (parent as? View ?: this).getLocationOnScreen(origin)
        // adjustResize may already have reduced our height; never subtract the IME twice.
        return (visible.bottom - origin[1]).coerceIn(0, height)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(layoutObserver)
        requestApplyInsets()
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalLayoutListener(layoutObserver)
        super.onDetachedFromWindow()
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        measuredAvailable = availableHeight(height)
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val panelWidth = if (tablet) minOf(dp(560), (width - dp(24)).coerceAtLeast(0)) else width
        val cap = if (setupImeVisible()) measuredAvailable else (measuredAvailable * 0.88f).toInt()
        panel.measure(MeasureSpec.makeMeasureSpec(panelWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val x = (width - panel.measuredWidth) / 2
        val free = (measuredAvailable - panel.measuredHeight).coerceAtLeast(0)
        val y = if (tablet) free / 2 else free
        panel.layout(x, y, x + panel.measuredWidth, y + panel.measuredHeight)
    }
}

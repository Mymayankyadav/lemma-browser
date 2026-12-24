// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.R

internal fun CompanionCallPhase.callWords(): Int = when (this) {
    CompanionCallPhase.WAITING -> R.string.line_call_waiting
    CompanionCallPhase.JOINED -> R.string.line_call_here
    CompanionCallPhase.LEFT -> R.string.line_call_left
    CompanionCallPhase.NOBODY -> R.string.line_call_nobody
    CompanionCallPhase.BUSY -> R.string.line_call_busy
    CompanionCallPhase.OFTEN -> R.string.line_call_often
    CompanionCallPhase.UNCERTAIN -> R.string.line_call_uncertain
    CompanionCallPhase.SETUP, CompanionCallPhase.REPLACE -> R.string.line_call_setup
    CompanionCallPhase.UNAVAILABLE -> R.string.line_who_unavailable
    CompanionCallPhase.NONE, CompanionCallPhase.CANCELLED -> R.string.line_who_title
}

/** In-window sheet. A separate window would take focus away from the authorized Personal page. */
internal class LineCallSheet(
    context: Context,
    private val actions: Actions,
    private val options: CompanionCallOptions?,
    private val task: (() -> Unit)?,
) : FrameLayout(context) {
    interface Actions {
        fun dismiss()
        fun current(state: CompanionCallStatus): Boolean
        fun refresh()
        fun notice(label: Int)
        fun choose(state: CompanionCallStatus, recipient: CompanionRecipient)
        fun cancel(state: CompanionCallStatus)
        fun code(state: CompanionCallStatus)
        fun draft(words: String)
        fun send(state: CompanionCallStatus, words: String)
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val gap = context.lineDp(20)
        setPadding(gap, gap, gap, gap)
        isClickable = true
    }
    private val scroll = ScrollView(context).apply {
        val r = context.lineDp(30).toFloat()
        background = context.lineShape(LineFill.sheet, 30).apply {
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private var bar: LineBar? = null
    private var submitting = false
    private var setup = false
    private var configuring = false
    private var setupHint = R.string.line_call_url_token

    fun close() {
        options?.close()
    }

    init {
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setBackgroundColor((LineFill.scrim.of(context) and 0xffffff) or 0x55000000)
        setOnClickListener { actions.dismiss() }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        scroll.layoutParams.width = minOf(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight,
            context.lineDp(560)).coerceAtLeast(1)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun add(view: View, top: Int = 0) {
        column.addView(view, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.lineDp(top)
        })
    }

    private fun detail(words: Int) = add(context.lineWords(context.getText(words), LineTypes.second, LineWords.quiet), 6)

    /** Keep the active text editor while an owner submission is in flight. */
    fun submission(busy: Boolean) {
        submitting = busy
        bar?.let {
            it.editor.isEnabled = !busy
            it.submission(context.getText(R.string.companion_send), !busy && validQuestion(it.editor.text.toString()))
        }
    }

    private fun composer(state: CompanionCallStatus, draft: String) {
        val who = checkNotNull(state.joined)
        val entry = LineBar(context)
        bar = entry
        entry.editor.filters = arrayOf(InputFilter.LengthFilter(QUESTION_LIMIT * 2))
        entry.bind(LineBar.Model(
            mode = LineBar.Mode.BUBBLE, assistant = who, dismissOnSubmit = false,
            hint = context.getString(Signs.string.line_ask_app, who.displayName(context, true)),
            typed = { actions.draft(it); submission(submitting) },
            submit = { actions.send(state, it) },
        ), draft)
        submission(false)
        add(entry, 14)
    }

    fun render(
        state: CompanionCallStatus?, draft: String, wordsOnly: Boolean, code: Boolean, pending: Boolean, offline: Boolean,
        watchFiles: (() -> Unit)? = null,
    ) {
        bar = null
        column.removeAllViews()
        if (watchFiles != null) add(LineButtons.button(context, context.getText(R.string.line_call_cancel),
            LineButtons.Style.SECOND) { actions.dismiss() })
        if (setup && state != null && state.canConfigure && options != null && !pending) {
            showSetup(state, options)
            return
        }
        if (setup) {
            setup = false
            actions.refresh()
            return
        }
        val title = when {
            state == null -> context.getText(R.string.line_call_loading)
            pending -> context.getText(R.string.line_call_connecting)
            state.joined != null -> context.getString(R.string.line_call_here, state.joined.displayName(context))
            else -> context.getText(state.phase.callWords())
        }
        if (state == null || pending || state.phase == CompanionCallPhase.WAITING) {
            val cancel = state?.takeIf { !pending && it.canCancel }?.let {
                LineButtons.button(context, context.getText(R.string.line_call_cancel), LineButtons.Style.NOTE) {
                    actions.cancel(it)
                }
            }
            add(LineRows.row(context, title, face = LineStates.waiting(context, title), end = cancel))
            return
        }
        add(context.lineWords(title, LineTypes.sheet).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE })
        when {
            offline -> detail(R.string.line_chat_offline)
            state.phase == CompanionCallPhase.LEFT || state.phase == CompanionCallPhase.NOBODY ->
                detail(if (draft.isBlank()) R.string.line_who_detail else R.string.line_call_kept)
            state.canSend && watchFiles != null -> {
                detail(R.string.line_call_attached)
                add(LineButtons.button(context, context.getText(R.string.line_video_watch)) {
                    if (actions.current(state)) watchFiles()
                }, 14)
            }
            state.canSend && !wordsOnly -> detail(R.string.line_call_attached)
            state.canSend -> {
                detail(R.string.line_call_words)
                composer(state, draft)
            }
            state.joined != null -> detail(R.string.line_call_unselected)
            state.canChoose -> detail(R.string.line_who_detail)
        }
        if (state.limited && state.phase != CompanionCallPhase.OFTEN && state.canChoose) detail(R.string.line_call_often)
        if (state.busy && state.canSend) detail(R.string.line_call_queued)
        if (state.workPaused && state.canSend) detail(R.string.line_call_paused)
        state.reply?.let { add(context.lineWords(it.text, LineTypes.row), 14) }
        if (state.canCancel) {
            add(LineButtons.button(context, context.getText(R.string.line_call_stop), LineButtons.Style.STOP) {
                actions.cancel(state)
            }, 14)
        }
        if (offline) return
        if (options != null && state.phase == CompanionCallPhase.UNCERTAIN) {
            add(LineButtons.button(context, context.getText(R.string.line_call_open_claude)) {
                open(state, CompanionDestination.SESSION)
            }, 12)
        }
        val rows = mutableListOf<View>()
        if (state.canChoose) for (offer in state.offers) {
            if (offer.cloud && (state.limited || state.phase in setOf(CompanionCallPhase.OFTEN,
                    CompanionCallPhase.REPLACE, CompanionCallPhase.SETUP))) continue
            val label = if (offer.cloud) context.getString(R.string.line_call_cloud) else offer.assistant.displayName(context)
            val detail = if (offer.cloud) R.string.line_call_start else R.string.line_call_offer
            val button = if (offer.cloud) R.string.line_call_wake else R.string.line_call_use
            rows.add(option(label, detail, button) { if (!configuring) actions.choose(state, offer) })
        }
        if (options != null && state.canChoose && watchFiles == null) {
            if (state.canConfigure) rows.add(option(context.getString(R.string.line_call_cloud),
                R.string.line_call_once, R.string.line_call_set_up) {
                if (actions.current(state) && !configuring) {
                    setup = true
                    showSetup(state, options)
                }
            })
            if (wordsOnly) {
                val field = LineButtons.field(context, context.getText(R.string.line_call_write), draft).apply {
                    maxLines = 6
                    filters = arrayOf(InputFilter.LengthFilter(QUESTION_LIMIT * 2))
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(text: Editable) {
                            if (actions.current(state)) actions.draft(text.toString())
                        }
                    })
                }
                rows.add(field)
                fun recipient(label: Int, destination: CompanionDestination) = option(context.getString(label),
                    R.string.line_who_paste, R.string.line_who_copy) {
                    val words = field.text.toString()
                    if (validQuestion(words)) open(state, destination, words)
                    else if (actions.current(state)) field.requestFocus()
                }
                rows.add(recipient(R.string.line_who_claude, CompanionDestination.CLAUDE))
                if (state.offers.isEmpty() && !state.configured) {
                    rows.add(recipient(R.string.line_call_chatgpt, CompanionDestination.CHATGPT))
                } else rows.add(recipient(R.string.line_who_codex, CompanionDestination.CODEX))
            }
            if (state.configured) rows.add(LineButtons.button(context,
                context.getText(R.string.line_call_remove), LineButtons.Style.SECOND) {
                if (actions.current(state) && !configuring) {
                    configuring = true
                    options.remove { result ->
                        configuring = false
                        if (result == CompanionSetupResult.REMOVED) actions.refresh()
                        else actions.notice(R.string.line_call_setup_failed)
                    }
                }
            })
        }
        if (task != null && state.canChoose && watchFiles == null) rows.add(LineRows.row(context, context.getText(R.string.line_ask_task),
            icon = Signs.drawable.line_icon_book, onTap = { if (actions.current(state) && !configuring) task.invoke() }))
        if (code && state.canUseCode && watchFiles == null) rows.add(option(context.getString(R.string.line_call_code),
            R.string.line_call_code_detail, R.string.line_who_copy) { if (!configuring) actions.code(state) })
        if (rows.isNotEmpty()) add(LineRows.list(context, rows), 14)
    }

    private fun open(state: CompanionCallStatus, app: CompanionDestination, words: String = "") {
        if (!actions.current(state) || configuring || options == null) return
        when (options.open(app, words)) {
            CompanionOpenResult.OPENED -> actions.dismiss()
            CompanionOpenResult.COPIED -> actions.notice(R.string.line_who_copied)
            CompanionOpenResult.FAILED -> actions.notice(R.string.line_call_open_failed)
        }
    }

    private fun showSetup(state: CompanionCallStatus, tools: CompanionCallOptions) {
        column.removeAllViews()
        add(context.lineWords(context.getText(R.string.line_call_cloud), LineTypes.sheet))
        detail(R.string.line_call_once)
        val steps = listOf(R.string.line_call_make to R.string.line_call_make_detail,
            R.string.line_call_api to R.string.line_call_api_detail, R.string.line_call_paste to R.string.line_call_paste_detail)
        for ((index, step) in steps.withIndex()) add(LineRows.row(context, context.getText(step.first),
            context.getText(step.second), face = context.lineWords((index + 1).toString(), LineTypes.sheet).apply {
                gravity = Gravity.CENTER
                background = context.lineShape(LineFill.tint, 22)
            }), 8)
        add(option(context.getString(setupHint), R.string.line_call_private_input, R.string.line_call_paste_button) {
            if (actions.current(state) && !configuring) {
                configuring = true
                tools.paste { result ->
                    configuring = false
                    when (result) {
                        CompanionSetupResult.CONFIGURED -> actions.refresh()
                        else -> {
                            setupHint = when (result) {
                                CompanionSetupResult.NEED_TOKEN -> R.string.line_call_need_token
                                CompanionSetupResult.NEED_URL -> R.string.line_call_need_url
                                else -> R.string.line_call_setup_failed
                            }
                            if (setup && actions.current(state)) showSetup(state, tools)
                        }
                    }
                }
            }
        }, 14)
        add(LineButtons.button(context, context.getText(R.string.line_call_routines)) {
            open(state, CompanionDestination.ROUTINES)
        }, 12)
        scroll.scrollTo(0, 0)
    }

    private fun option(title: String, detail: Int, button: Int, tap: () -> Unit): View {
        val label = context.getText(button)
        val action = LineButtons.button(context, label, LineButtons.Style.NOTE, tap).apply {
            contentDescription = context.getString(R.string.line_call_action, label, title)
        }
        val stack = context.lineLarge || resources.configuration.screenWidthDp < 365
        val row = LineRows.row(context, title, context.getText(detail), Signs.drawable.line_icon_chat,
            end = action.takeUnless { stack })
        if (!stack) return row
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, context.lineDp(10))
            addView(row, -1, -2)
            addView(action, -1, -2)
        }
    }
}

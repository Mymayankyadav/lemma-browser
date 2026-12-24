// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.text.InputFilter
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
) : FrameLayout(context) {
    interface Actions {
        fun dismiss()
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

    fun render(state: CompanionCallStatus?, draft: String, wordsOnly: Boolean, code: Boolean, pending: Boolean) {
        bar = null
        column.removeAllViews()
        val offline = context.lineOffline()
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
        val rows = mutableListOf<View>()
        if (state.canChoose) for (offer in state.offers) {
            if (offer.cloud && (state.limited || state.phase in setOf(CompanionCallPhase.OFTEN,
                    CompanionCallPhase.REPLACE, CompanionCallPhase.SETUP))) continue
            val label = if (offer.cloud) context.getString(R.string.line_call_cloud) else offer.assistant.displayName(context)
            val detail = if (offer.cloud) R.string.line_call_start else R.string.line_call_offer
            val button = if (offer.cloud) R.string.line_call_wake else R.string.line_call_use
            rows.add(option(label, detail, button) { actions.choose(state, offer) })
        }
        if (code && state.canUseCode) rows.add(option(context.getString(R.string.line_call_code),
            R.string.line_call_code_detail, R.string.line_who_copy) { actions.code(state) })
        if (rows.isNotEmpty()) add(LineRows.list(context, rows), 14)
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

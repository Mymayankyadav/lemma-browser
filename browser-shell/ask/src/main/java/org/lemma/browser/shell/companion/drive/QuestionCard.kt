// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButton
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveRow
import org.lemma.browser.approvals.driveBelow
import org.lemma.browser.approvals.drivePx
import org.lemma.browser.approvals.driveShape
import org.lemma.browser.approvals.driveText
import org.lemma.browser.shell.companion.validQuestion
import java.time.Instant

object QuestionCard {
    fun view(
        context: Context,
        question: DriveTaskEvent.Question,
        sender: String,
        now: () -> Instant,
        available: () -> Boolean,
        answer: (String) -> Unit,
    ): LinearLayout = taskCard(context, cardTones(context)).apply {
        val tones = cardTones(context)
        val header = DriveRow(context, DriveRow.Kind.SPREAD, 12).apply { isSaveFromParentEnabled = false }
        addView(header, context.driveBelow(0))
        header.words(if (question.clarification) "Clarification · $sender" else "Question · $sender", tones.info.ink)
            .caption(null, tones.info.ink)
        val countdown = header.words(timeLeft(now(), question.endsAt), tones.muted, 14.5f)
        heading(question.question, tones, 18.5f, 10)
        val selected = object : TextView(context) {
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, after: Int) {
                super.onTextChanged(text, start, before, after)
                visibility = if (text.isNullOrEmpty()) GONE else VISIBLE
            }
        }.apply {
            isSaveEnabled = false
            driveText(tones.muted, 14f)
            text = ""
        }
        val actions = actionList()
        if (question.clarification) words("No reply leaves this field open.", tones.muted, 14.5f, top = 12)
        var answered = false
        fun waiting() = !answered && question.state == QuestionState.WAITING && now() < question.endsAt && available()
        fun finish(value: String) {
            if (!waiting() || !validQuestion(value) || !question.allowText && value !in question.choices) return
            answered = true
            actions.removeAllViews()
            selected.text = ""
            countdown.text = "Answer sent"
            answer(value)
        }
        if (waiting()) {
            var choice: String? = null
            val choices = question.choices.distinct()
            val buttons = mutableMapOf<String, DriveButton>()
            if (choices.isNotEmpty()) {
                val row = actions.actionRow(DriveRow.Kind.EQUAL)
                choices.forEach { value ->
                    buttons[value] = row.press(value, tones, DriveButtonKind.OUTLINED) {
                        if (question.clarification) {
                            if (waiting()) {
                                choice = value
                                selected.text = "Selected: $value"
                                buttons.forEach { (name, button) ->
                                    button.look(tones, if (name == value) DriveButtonKind.SOFT else DriveButtonKind.OUTLINED)
                                }
                            }
                        } else finish(value)
                    }
                }
            }
            actions.addView(selected, context.driveBelow(8))
            val input = if (question.allowText) EditText(context).apply {
                hint = "Type another answer"
                isSaveEnabled = false
                driveText(tones.text, 15.5f)
                setHintTextColor(tones.muted)
                background = context.driveShape(tones.sunken, 24)
                minHeight = context.drivePx(48)
                setPaddingRelative(context.drivePx(19), context.drivePx(10), context.drivePx(19), context.drivePx(10))
                actions.addView(this, context.driveBelow(10))
            } else null
            if (question.clarification || input != null) actions.press("Send answer", tones, DriveButtonKind.PRIMARY) {
                val value = input?.text?.toString()?.takeIf { it.isNotBlank() } ?: choice
                if (value != null) finish(value)
            }
        } else countdown.text = when (question.state) {
            QuestionState.REPLACED -> "Replaced"
            QuestionState.ANSWERED -> "Answered"
            QuestionState.CANCELLED -> "Cancelled"
            else -> "Not answered"
        }
        // Countdown and stale controls are refreshed without discarding the owner's draft.
        val tick = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow || answered) return
                if (!waiting()) {
                    actions.removeAllViews()
                    selected.text = ""
                    countdown.text = "Not answered"
                } else {
                    countdown.text = timeLeft(now(), question.endsAt)
                    postDelayed(this, 1000)
                }
            }
        }
        addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) { post(tick) }
            override fun onViewDetachedFromWindow(v: android.view.View) { removeCallbacks(tick) }
        })
    }

}

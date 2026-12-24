// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.widget.EditText
import android.widget.LinearLayout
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
    ): LinearLayout = driveCard(context).apply {
        line(if (question.clarification) "Clarification · $sender" else "Question · $sender", true)
        line(question.question)
        val countdown = line(timeLeft(now(), question.endsAt))
        if (question.clarification) line("No reply leaves this field open.")
        val selected = line("")
        val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; isSaveFromParentEnabled = false }
        addView(actions)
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
            question.choices.distinct().forEach { value ->
                actions.control(value) {
                    if (question.clarification) {
                        if (waiting()) { choice = value; selected.text = "Selected: $value" }
                    } else finish(value)
                }
            }
            val input = if (question.allowText) (if (BrowserChromePreferences(context).lineLook)
                LineButtons.field(context, "Type another answer") else EditText(context)).apply {
                hint = "Type another answer"
                isSaveEnabled = false
                actions.addView(this)
            } else null
            if (question.clarification || input != null) actions.control("Send answer") {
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

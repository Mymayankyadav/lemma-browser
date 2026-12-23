// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.app.Activity
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.PrivateCompanionEvent
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.PrivateCompanionEventKind
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.dp

/** No saved-state, clipboard, autofill or Personal Companion integration. The binder owns the thread. */
internal class PrivateCompanionPanel(
    activity: Activity,
    number: Int,
    canRead: Boolean,
    canStartTask: Boolean,
    private val send: (PrivateCompanionEventKind, String, String?, String?) -> Boolean,
    askPage: () -> Unit,
    hide: () -> Unit,
    stop: () -> Unit,
) : LinearLayout(activity) {
    private val line = BrowserChromePreferences(activity).lineLook
    private val palette = V12Tokens.privatePalette(activity)
    private data class Attachment(val kind: PrivateCompanionEventKind, val context: String,
                                  val origin: String, val current: () -> Boolean)
    private var staged: Attachment? = null
    private var displayed = 0
    private var connection = PrivateReply.external
    private var preparingContext = false
    private var canAskPage = canRead
    private val disclosure = label(if (line) context.getString(R.string.line_private_disclosure)
        else PrivateCompanionHeader.DISCLOSURE, 13f)
    private val messages = LinearLayout(activity).apply { orientation = VERTICAL }
    private val scroll = ScrollView(activity).apply { addView(messages) }
    private val status = label("")
    private val attachment = label("")
    private val question = EditText(activity).apply {
        hint = if (line) context.getText(R.string.line_private_draft) else "Message Claude"
        contentDescription = hint
        setTextColor(palette.text)
        setHintTextColor(palette.muted)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(QUESTION_LIMIT))
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        maxLines = 4
        if (line) {
            lineAppearance(LineTypes.read, LineWords.privateWords)
            setHintTextColor(LineWords.privateQuiet.of(context))
            background = context.lineShape(LineFill.privateBubble, 24)
            minimumHeight = context.dp(58)
            setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
        }
    }
    private val clearAttachment = button("Remove attachment") { clearStage() }.apply { visibility = GONE }
    private val sendButton = button("Send") { submit() }
    private val pageButton = button("Ask about this page", askPage).apply { isEnabled = canRead }

    init {
        orientation = VERTICAL
        setBackgroundColor(if (line) LineFill.privateGround.of(context) else palette.surface)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isClickable = true
        isFocusable = true
        addView(label(PrivateCompanionHeader.TITLE, 18f))
        addView(label(PrivateCompanionHeader.tabLine(number), 14f))
        if (line) {
            messages.addView(label(context.getString(R.string.line_private_notice), 13f))
        }
        addView(disclosure)
        addView(LinearLayout(activity).apply {
            addView(button("Close Companion", hide), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(button("Stop", stop), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(attachment)
        addView(clearAttachment)
        addView(status)
        addView(question)
        addView(LinearLayout(activity).apply {
            addView(pageButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(sendButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        if (canStartTask) addView(button(PrivateThread.NEW_TASK) {
            if (send(PrivateCompanionEventKind.NEW_TASK, PrivateThread.NEW_TASK, null, null)) hide()
            else status.text = "Could not start task"
        })
    }

    private fun label(value: String, size: Float = 14f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(palette.text)
        if (line) {
            lineAppearance(when {
                size >= 18f -> LineTypes.assistant
                size >= 16f -> LineTypes.read
                else -> LineTypes.second
            }, if (size >= 16f) LineWords.privateWords else LineWords.privateQuiet)
            setPadding(0, context.dp(4), 0, context.dp(4))
        }
        isSaveEnabled = false
    }

    private fun button(value: String, action: () -> Unit) = Button(context).apply {
        text = value
        isAllCaps = false
        if (line) {
            lineAppearance(LineTypes.button, LineWords.privateWords)
            background = context.lineShape(LineFill.privateRaised, 26)
            minimumHeight = context.dp(52)
            minHeight = context.dp(52)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        }
        setOnClickListener { action() }
    }

    fun setReadAvailable(available: Boolean) {
        canAskPage = available
        pageButton.isEnabled = available && connection.code == null
    }

    fun preparing() {
        clearStage()
        preparingContext = true
        status.text = "Preparing private context…"
        sendButton.isEnabled = false
    }

    fun stage(kind: PrivateCompanionEventKind, text: String, origin: String, current: () -> Boolean) {
        preparingContext = false
        staged = Attachment(kind, text, origin, current)
        attachment.text = if (kind == PrivateCompanionEventKind.SELECTION) "Selection attached" else "Page attached"
        clearAttachment.visibility = VISIBLE
        status.text = ""
        sendButton.isEnabled = connection.code == null
    }

    fun unavailable() {
        clearStage()
        status.text = "Could not prepare private context"
    }

    fun clearStage() {
        preparingContext = false
        staged = null
        attachment.text = ""
        clearAttachment.visibility = GONE
        sendButton.isEnabled = connection.code == null
        status.text = ""
    }

    private fun submit() {
        if (connection.code != null) return
        val value = question.text.toString().trim()
        if (!validQuestion(value)) return
        val selected = staged
        if (selected != null && !selected.current()) {
            unavailable()
            return
        }
        if (send(selected?.kind ?: PrivateCompanionEventKind.MESSAGE, value, selected?.context, selected?.origin)) {
            question.text.clear()
            clearStage()
        } else status.text = "Message not sent"
    }

    @JvmOverloads
    fun render(events: List<PrivateCompanionEvent>, state: PrivateReply = PrivateReply.external) {
        if (events.size == displayed && connection.code == state.code && connection.answersHere == state.answersHere) return
        connection = state
        if (line) {
            disclosure.setText(if (state.answersHere) R.string.line_private_here else R.string.line_private_disclosure)
            sendButton.isEnabled = state.code == null && !preparingContext
            pageButton.isEnabled = canAskPage && state.code == null
        }
        messages.removeAllViews()
        if (line) messages.addView(label(context.getString(R.string.line_private_notice), 13f))
        displayed = events.size
        events.forEach { event ->
            val answer = event.kind == PrivateCompanionEventKind.ANSWER
            if (line && answer && event.text.isBlank()) return@forEach
            val sender = if (!answer) "You" else if (line) Assistant.OTHER.displayName(context) else "Claude"
            messages.addView(label(sender, 12f))
            messages.addView(label(event.text, 16f))
        }
        if (line) state.code?.let { code ->
            messages.addView(label(context.getString(R.string.line_private_prompt), 14f))
            messages.addView(label(code, 18f).apply {
                isSaveEnabled = false
                isSaveFromParentEnabled = false
                setTextIsSelectable(false)
            })
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    fun erase() {
        clearStage()
        question.text.clear()
        messages.removeAllViews()
        displayed = 0
        connection = PrivateReply.external
        status.text = ""
    }
}

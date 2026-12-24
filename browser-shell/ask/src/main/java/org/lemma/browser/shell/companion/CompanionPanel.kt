// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import org.lemma.browser.shell.R
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Chip
import org.lemma.browser.shell.chrome.v12PillBackground
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.chrome.v12Typeface
import org.lemma.browser.shell.chrome.V12Fill
import org.lemma.browser.shell.chrome.chip
import org.lemma.browser.shell.marks.DrawingChip
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.abs

internal enum class SheetHeight { PEEK, HALF, FULL }

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

internal fun CompanionChip.label(): Int = when (this) {
    CompanionChip.SELECTION -> R.string.companion_selection
    CompanionChip.ELEMENT -> R.string.companion_element
    CompanionChip.IMAGE -> R.string.companion_image
    CompanionChip.VIDEO_MOMENT -> R.string.companion_video
    CompanionChip.AREA -> R.string.companion_area
    CompanionChip.WHOLE_PAGE -> R.string.companion_page
    CompanionChip.FILE -> R.string.companion_file
    CompanionChip.ANOTHER_TAB -> R.string.companion_tab
    CompanionChip.VISIBLE_TEXT -> R.string.companion_visible
    CompanionChip.DRAWING -> R.string.b35_drawing
}

/** Why the sheet has nothing to ask about: a page that is not a web page, or a site where Ask is off. */
internal enum class AskUnavailable { PAGE, NEVER_ASK }

internal class CompanionPanel(
    context: Context,
    private val actions: Actions,
) : LinearLayout(context) {
    /** B45: the Claude sheet on the v12 tokens while v12 is on. Read again on every open, so a late host setting counts. */
    private var live: LineComposer? = null
    private var reminderNote: LineNote? = null
    private val inBubble: Boolean get() = live != null
    private val starters = LinearLayout(context).apply { orientation = VERTICAL }
    private var offline = false
    private var unanswered = false
    private val connectionCard = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = GONE
        isSaveFromParentEnabled = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(context.dp(18), context.dp(14), context.dp(18), context.dp(16))
    }

    fun connection(disconnected: Boolean) {
        if (live == null || disconnected == offline) return
        offline = disconnected
        showConnection()
    }

    fun noReply() {
        if (live == null) return
        unanswered = true
        showConnection()
    }

    private fun showConnection() {
        val current = live ?: return
        connectionCard.removeAllViews()
        if (!offline && !unanswered) {
            connectionCard.visibility = GONE
            reflectVisibility()
            return
        }
        connectionCard.apply {
            background = context.lineShape(if (offline) LineFill.seaPale else LineFill.hibiscusPale, 22)
            addView(context.lineWords(context.getText(if (offline) R.string.line_chat_offline else R.string.line_chat_no_reply),
                LineTypes.assistant))
            val detail = if (offline) context.getString(R.string.line_chat_offline_detail,
                current.attachment.assistant.displayName(context)) else context.getString(R.string.line_chat_no_reply_detail)
            addView(context.lineWords(detail, LineTypes.read))
            addView(LineButtons.button(context, context.getText(R.string.line_chat_again), LineButtons.Style.SECOND) {
                if (current !== live) return@button
                connection(context.lineOffline())
                if (!offline) {
                    unanswered = false
                    showConnection()
                    current.bar.openEditor()
                }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(10) })
            visibility = VISIBLE
        }
        reflectVisibility()
    }

    // The answer sheet owns focus and covers the browser toolbar. Keep its receipt here too.
    fun reminderSaved(words: String, undo: () -> Unit) {
        val composer = live ?: return
        reminderNote?.let { removeView(it) }
        val note = LineNote(context)
        reminderNote = note
        addView(note, indexOfChild(composer), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        note.show(words, context.getText(R.string.line_reminder_undo), action = {
            if (reminderNote === note && live === composer) undo()
        })
    }

    fun bindListener(attachment: CompanionAttachment?, choose: () -> Unit,
                     submit: (CompanionAttachment) -> Unit) {
        if (attachment == live?.attachment) return
        reminderNote?.let { removeView(it) }
        reminderNote = null
        live?.let { removeView(it) }
        removeView(connectionCard)
        connectionCard.removeAllViews()
        connectionCard.visibility = GONE
        offline = false
        unanswered = false
        live = null
        starters.removeAllViews()
        if (attachment != null) {
            question.id = NO_ID
            val next = LineComposer(context, actions, choose, submit, attachment, question.text.toString())
            live = next
            addView(connectionCard, indexOfChild(taskBody), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                setMargins(context.dp(20), context.dp(8), context.dp(20), context.dp(12))
            })
            addView(next, indexOfChild(taskBody), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(12)
                marginEnd = context.dp(12)
                topMargin = context.dp(8)
            })
            val explain = context.getString(R.string.line_ask_explain)
            starters.addView(LineRows.row(context, explain, icon = Signs.drawable.line_icon_book, onTap = {
                if (!busy) {
                    actions.draft(explain)
                    next.bar.openEditor()
                }
            }))
            starters.addView(LineRows.row(context, context.getString(R.string.line_ask_draw),
                icon = Signs.drawable.line_icon_pencil, onTap = { if (!busy) actions.draw() }))
            actions.pen()?.let { open ->
                starters.addView(LineRows.row(context, context.getString(R.string.line_pen_open),
                    icon = Signs.drawable.line_icon_pencil, onTap = { if (!busy) open() }))
            }
            next.draft(question.text.toString(), busy)
        } else question.id = R.id.companion_compose
        restyleSurface()
        reflectVisibility()
    }

    private var palette: V12Palette? = null
    private val v12 get() = palette != null
    interface Actions {
        fun resize(distance: Float)
        fun menu(anchor: View)
        fun stop()
        fun keep()
        fun addContext()
        fun keyboardVisible(): Boolean = false
        fun dismissIme() = Unit
        fun voiceAvailable(): Boolean = false
        fun voice() = Unit
        fun draw()
        fun drawingSize(expanded: Boolean)
        fun dismissChip(chip: CompanionChip)
        fun draft(text: String)
        fun send()
        fun canAskChatGpt(text: String): Boolean = false
        fun askChatGpt(text: String) = Unit
        fun expand()
        fun reveal(page: CompanionTab, reference: CompanionReference)
        fun canOpenLink(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>): Boolean = false
        fun openLink(page: CompanionTab, link: CompanionLink, sent: List<CompanionTab>) = Unit
        fun canAnswer(message: CompanionMessage): Boolean = false
        fun answerAsk(message: CompanionMessage, reply: String) = Unit
        fun answered(message: CompanionMessage): Boolean = false
        fun copy(answer: CompanionSay)
        fun pin(page: CompanionTab, answer: CompanionSay, auto: Boolean = false, button: Button? = null)
        fun pinState(page: CompanionTab, answer: CompanionSay, button: Button)
        fun study(message: CompanionMessage): (() -> Unit)? = null
        fun card(page: CompanionTab, answer: CompanionSay)
        fun notes(page: CompanionTab, answer: CompanionSay)
        fun pen(): (() -> Unit)? = null
        fun markState(message: CompanionMessage): MarkQuestion.State? = null
        fun showWhere(message: CompanionMessage) = Unit
        fun canRemind(message: CompanionMessage): Boolean = false
        fun remind(message: CompanionMessage, day: LocalDate, sentence: String) {}
        fun reopenChat()
        /** B45: Close in the v12 head. */
        fun hide() = Unit
    }

    private val dragListener = run {
        var startX = 0f
        var startY = 0f
        View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val x = event.rawX - startX
                    val y = event.rawY - startY
                    if (abs(x) > context.dp(16) || abs(y) > context.dp(16)) {
                        actions.resize(if (abs(x) > abs(y)) x else y)
                    } else view.performClick()
                    true
                }
                else -> true
            }
        }
    }
    private var head: V12SheetHead = newHead(V12Tokens.palette(context))
    private fun newHead(p: V12Palette) = V12SheetHead(context, p, context.getString(R.string.b45_claude),
        context.getString(R.string.companion_hide), grabber = true, onClose = { actions.hide() }).apply {
        visibility = GONE
        titleView.setOnTouchListener(dragListener)
        grabberView?.setOnTouchListener(dragListener)
    }
    private val avatar = TextView(context).apply {
        text = "C"
        gravity = Gravity.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }
    private val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private var taskAvailable = false
    private var taskActive = false
    private val taskBody = FrameLayout(context).apply { visibility = GONE; isSaveFromParentEnabled = false }
    private var showComposerAdd = true
    private val state = text(14f).apply {
        id = R.id.companion_state
        typeface = Typeface.DEFAULT_BOLD
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(context.dp(12), 0, 0, 0)
        setOnTouchListener(dragListener)
        setOnClickListener { actions.expand() }
    }
    private val groupLine = companionGroupLine(context).apply { visibility = GONE }
    private val peekAsk = LinearLayout(context).apply { orientation = VERTICAL; visibility = GONE }
    private var lastAsk: CompanionMessage? = null
    private val stop = action(R.string.companion_stop, actions::stop)
    private val more = action(R.string.companion_more) { }.apply {
        text = "⋯"
        contentDescription = context.getString(R.string.companion_more)
        setOnClickListener { actions.menu(this) }
    }
    private val lastLine = text(12f).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(context.dp(12), 0, context.dp(12), 0)
    }
    private val messages = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(context.dp(12), 0, context.dp(12), context.dp(4))
    }
    private val visibilityHint = TextView(context).apply {
        gravity = Gravity.CENTER
        setPadding(context.dp(20), context.dp(20), context.dp(20), context.dp(12))
        visibility = GONE
    }
    private var threadEmpty = true
    private val scroll = ScrollView(context).apply { addView(messages) }
    /** B45: what the sheet shows instead of an empty body when this page cannot be asked about. */
    private val emptyIcon = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val emptyTitle = text(16f).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD) }
    private val emptyDetail = text(14f).apply { gravity = Gravity.CENTER }
    private val empty = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        visibility = GONE
        setPadding(context.dp(24), context.dp(12), context.dp(24), context.dp(24))
        addView(emptyIcon, LayoutParams(context.dp(56), context.dp(56)).apply { bottomMargin = context.dp(12) })
        addView(emptyTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(emptyDetail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(6) })
    }
    private val status = text(13f).apply {
        id = R.id.companion_status
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(context.dp(12), context.dp(3), context.dp(12), context.dp(3))
    }
    private val statusActions = LinearLayout(context).apply { visibility = GONE }
    private val statusCard = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(status)
        addView(statusActions)
    }
    private var statusCode: String? = null
    private var statusTitle: String? = null
    private val modeAction = LinearLayout(context).apply {
        gravity = Gravity.START
        addView(action(R.string.companion_keep, actions::keep))
    }
    private val openChat = action(R.string.companion_reopen_chat, actions::reopenChat)
    private val chips = LinearLayout(context)
    private val chipsRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; addView(chips) }
    private val chipsScroll = HorizontalScrollView(context).apply {
        addView(chipsRow)
        isHorizontalScrollBarEnabled = false
    }
    private val composer = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val add = action(R.string.companion_attachment, actions::addContext).apply {
        text = "+"
        contentDescription = context.getString(R.string.companion_attachment)
    }
    private val pen = action(R.string.b35_draw, actions::draw).apply {
        id = R.id.b35_composer_pen
        text = "✎"
        contentDescription = context.getString(R.string.b35_draw)
    }
    private var changingDraft = false
    private var exactDraft = false
    private val question: EditText = object : EditText(context) {
        private var imeBack = false
        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
            if (v12 && keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN && actions.keyboardVisible()) imeBack = true
                if (imeBack) {
                    if (event.action == KeyEvent.ACTION_UP) {
                        imeBack = false
                        if (!event.isCanceled) actions.dismissIme()
                    }
                    return true
                }
            }
            return super.onKeyPreIme(keyCode, event)
        }
    }.apply {
        id = R.id.companion_compose
        setHint(R.string.companion_ask_hint)
        setSingleLine()
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        filters = arrayOf(InputFilter.LengthFilter(4_000))
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!changingDraft) actions.draft(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        setOnFocusChangeListener { _, focused -> if (focused && !v12) actions.expand() }
    }
    private val originalQuestionMinHeight = question.minHeight
    private val voice = action(R.string.b47d_voice, actions::voice).apply {
        contentDescription = context.getString(R.string.b47d_voice)
        visibility = GONE
    }
    private val send = action(R.string.companion_send_claude, actions::send).apply { id = R.id.companion_send }
    private val chatGpt = action(R.string.ask_chatgpt) { actions.askChatGpt(question.text.toString()) }.apply {
        id = R.id.b47i_chatgpt_provider
        visibility = GONE
    }
    private var sendLabel = R.string.companion_send_claude
    private var showingPeek = false
    private var side = false
    private var searchable = true
    private var unavailable: AskUnavailable? = null
    private var busy = false
    private var hasChips = false
    private var reviewingPictures = false
    private var listening = false
    private var canKeep = true
    private var canStop = false
    private var canOpenChat = false
    private var modeAvailable = false
    private var makeCardAvailable = false
    private var notesAvailable = false

    init {
        id = R.id.companion_panel
        orientation = VERTICAL
        elevation = context.dp(10).toFloat()
        isClickable = true
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        header.addView(avatar, LayoutParams(context.dp(28), context.dp(28)).apply { marginStart = context.dp(12) })
        header.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(state)
            addView(groupLine)
            addView(lastLine)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(stop)
        header.addView(more)
        addView(head)
        addView(header)
        addView(peekAsk)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(empty)
        addView(statusCard)
        addView(modeAction)
        addView(openChat)
        addView(chatGpt, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(48)).apply {
            gravity = Gravity.END
            marginEnd = context.dp(12)
        })
        addView(chipsScroll)
        composer.addView(add)
        composer.addView(pen)
        composer.addView(question, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        composer.addView(send)
        addView(composer)
        addView(taskBody, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        palette = if (BrowserChromePreferences(context).v12Look) V12Tokens.palette(context) else null
        restyle()
    }

    /** Re-reads the look and restyles every control. Cheap; the browser calls it each time the sheet opens. */
    fun applyLook() {
        val next = if (BrowserChromePreferences(context).v12Look) V12Tokens.palette(context) else null
        val changed = (next != null) != v12 || next !== palette
        palette = next
        if (changed) restyle()
        if (v12) voice.visibility = if (actions.voiceAvailable()) VISIBLE else GONE
    }

    fun setSide(docked: Boolean) {
        if (side == docked) return
        side = docked
        restyleSurface()
    }

    private fun restyleSurface() {
        if (inBubble || taskActive && BrowserChromePreferences(context).lineLook) {
            setBackgroundColor(LineFill.sheet.of(context))
            return
        }
        val p = palette
        if (p == null) {
            setBackgroundColor(context.getColor(R.color.browser_menu_surface))
            return
        }
        val corner = context.dp(V12Sheet.CORNER).toFloat()
        background = GradientDrawable().apply {
            setColor(p.surface)
            // A phone sheet has its top corners at 24; the tablet dock is a flat pane with a hairline on its start edge.
            cornerRadii = if (side) floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
            else floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
            if (side) setStroke(context.dp(1), p.hairline)
        }
    }

    private fun ink(): Int = palette?.text ?: context.getColor(R.color.browser_menu_text)

    private fun restyle() {
        val p = palette
        restyleSurface()
        // The v12 head and avatar only exist in the new look.
        if (p != null) {
            val index = indexOfChild(head)
            removeView(head)
            head = newHead(p)
            addView(head, index)
        }
        avatar.visibility = if (p == null) GONE else VISIBLE
        if (p != null) {
            avatar.setTextColor(p.onAccent)
            avatar.typeface = v12Typeface(600)
            avatar.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.info) }
            state.v12Text(p.text, 14f, 600)
            visibilityHint.v12Text(p.muted, 14f)
            lastLine.v12Text(p.muted, 12f)
            chatGpt.v12Button(p, V12ButtonKind.OUTLINED)
            stop.v12Button(p, V12ButtonKind.OUTLINED)
            stop.setPaddingRelative(context.dp(14), 0, context.dp(14), 0)
            stop.minimumHeight = context.dp(48)
            more.minimumHeight = context.dp(48)
            header.removeView(stop)
            header.addView(stop)
            more.text = ""
            more.setCompoundDrawablesRelativeWithIntrinsicBounds(
                V12IconDrawable(context, V12Icon.MORE, p.text, context.v12Px(22)), null, null, null)
            more.background = RippleDrawableCompat.slot(p)
            more.setPaddingRelative(context.dp(13), 0, context.dp(13), 0)
            emptyTitle.v12Text(p.text, 16f, 600)
            emptyDetail.v12Text(p.muted, 14f)
            emptyIcon.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.sunken) }
            emptyIcon.scaleType = ImageView.ScaleType.CENTER
            emptyIcon.setImageDrawable(V12IconDrawable(context, V12Icon.ASK, p.muted, context.v12Px(24)))
            status.v12Text(p.text, 14f)
            statusCard.background = null
            composer.background = GradientDrawable().apply { setColor(p.sunken); cornerRadius = context.dp(24).toFloat() }
            composer.setPaddingRelative(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
            (composer.layoutParams as? LayoutParams)?.let { it.setMargins(context.dp(12), context.dp(8), context.dp(12), context.dp(12)); composer.layoutParams = it }
            question.background = null
            question.v12Text(p.text, 15f)
            question.setHintTextColor(p.tertiary)
            question.setPadding(context.dp(4), context.dp(10), context.dp(4), context.dp(10))
            question.minHeight = context.dp(48)
            question.imeOptions = question.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            for (button in listOf(add, pen, voice, send)) {
                button.minHeight = context.dp(48)
                button.minimumHeight = context.dp(48)
            }
            voice.text = ""
            voice.setCompoundDrawablesRelativeWithIntrinsicBounds(
                V12IconDrawable(context, V12Icon.MIC, p.muted, context.v12Px(22)), null, null, null)
            voice.background = RippleDrawableCompat.slot(p)
            voice.setPaddingRelative(context.dp(13), 0, context.dp(13), 0)
            voice.visibility = if (actions.voiceAvailable()) VISIBLE else GONE
            pen.text = ""
            pen.setCompoundDrawablesRelativeWithIntrinsicBounds(
                V12IconDrawable(context, V12Icon.EDIT, p.muted, context.v12Px(22)), null, null, null)
            pen.setPaddingRelative(context.dp(13), 0, context.dp(13), 0)
            pen.background = RippleDrawableCompat.slot(p)
            add.text = ""
            add.setCompoundDrawablesRelativeWithIntrinsicBounds(
                V12IconDrawable(context, V12Icon.PLUS, p.text, context.v12Px(18)), null, null, null)
            add.setPaddingRelative(context.dp(13), 0, context.dp(13), 0)
            add.background = v12PillBackground(context, p, V12Fill(p.surface, p.border, p.text), verticalInset = 6)
            send.text = ""
            send.setCompoundDrawablesRelativeWithIntrinsicBounds(
                V12IconDrawable(context, V12Icon.CHECK, p.accentInk, context.v12Px(22)), null, null, null)
            send.setPaddingRelative(context.dp(13), 0, context.dp(13), 0)
            send.background = GradientDrawable().apply { setColor(p.accentSoft); cornerRadius = context.dp(12).toFloat() }
            send.contentDescription = context.getString(sendLabel)
            placeComposer(v12 = true)
        } else {
            state.typeface = Typeface.DEFAULT_BOLD
            state.textSize = 14f
            state.setTextColor(ink())
            lastLine.setTextColor(ink())
            groupLine.visibility = GONE
            stop.minimumHeight = context.dp(44)
            more.minimumHeight = context.dp(44)
            header.removeView(more)
            header.addView(more)
            stop.text = context.getString(R.string.companion_stop)
            more.text = "⋯"
            more.setCompoundDrawables(null, null, null, null)
            status.textSize = 13f
            status.setTextColor(ink())
            emptyTitle.setTextColor(ink())
            emptyDetail.setTextColor(ink())
            emptyIcon.background = null
            emptyIcon.setImageDrawable(null)
            composer.background = null
            composer.setPadding(0, 0, 0, 0)
            question.setHintTextColor(question.hintTextColors)
            voice.visibility = GONE
            question.minHeight = originalQuestionMinHeight
            question.imeOptions = question.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI.inv()
            for (button in listOf(add, pen, send)) {
                button.minHeight = context.dp(44)
                button.minimumHeight = context.dp(44)
            }
            send.setCompoundDrawables(null, null, null, null)
            send.setText(sendLabel)
            send.contentDescription = null
            pen.text = "✎"
            pen.setCompoundDrawables(null, null, null, null)
            add.text = "+"
            add.setCompoundDrawables(null, null, null, null)
            placeComposer(v12 = false)
        }
        reflectVisibility()
    }

    private fun placeComposer(v12: Boolean) {
        if (!v12 && composer.childCount == 4 && composer.getChildAt(0) === add && composer.getChildAt(1) === pen) return
        composer.removeAllViews()
        if (add.parent == null) composer.addView(add)
        if (!v12) composer.addView(pen)
        composer.addView(question, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (v12) {
            composer.addView(pen)
            composer.addView(voice)
        }
        composer.addView(send)
    }

    // Keep one Add context action in the whole panel, including its hidden children.
    // A task can start from a page where the ordinary composer is unavailable.
    private fun placeAdd(taskOnly: Boolean) {
        if (taskOnly && add.parent === composer) {
            composer.removeView(add)
            addView(add, indexOfChild(taskBody), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        } else if (!taskOnly && add.parent === this) {
            removeView(add)
            composer.addView(add, 0)
        }
        add.visibility = if (taskOnly || showComposerAdd) VISIBLE else GONE
    }

    fun taskSurface(available: Boolean, view: View?) {
        taskAvailable = available
        val changed = taskActive != (view != null)
        taskActive = view != null
        if (changed && BrowserChromePreferences(context).lineLook) restyleSurface()
        if (taskBody.getChildAt(0) !== view) {
            taskBody.removeAllViews()
            if (view != null) taskBody.addView(view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        reflectVisibility()
    }

    fun state(
        label: String, listening: Boolean, allowed: Boolean, available: Boolean, contextAllowed: Boolean, reopen: Boolean,
        canKeep: Boolean = true, canStop: Boolean = listening, unavailable: AskUnavailable? = null,
    ) {
        if (state.text.toString() != label) state.text = label
        this.listening = listening
        this.canKeep = canKeep
        this.canStop = canStop
        searchable = allowed
        this.unavailable = unavailable
        modeAvailable = available
        showComposerAdd = contextAllowed || (v12 && allowed)
        pen.visibility = if (contextAllowed) VISIBLE else GONE
        canOpenChat = reopen
        val next = if (listening) R.string.companion_send else R.string.companion_send_claude
        if (sendLabel != next || (!v12 && send.text.toString() != context.getString(next))) {
            sendLabel = next
            if (v12) send.contentDescription = context.getString(next) else send.setText(next)
        }
        if (!allowed) {
            val copy = unavailable.copy()
            emptyTitle.text = context.getString(if (v12) R.string.b45_unavailable_title else copy.title)
            emptyDetail.text = context.getString(copy.detail)
        }
        reflectVisibility()
    }

    fun status(label: String?) {
        statusCode = null
        statusTitle = null
        statusActions.removeAllViews()
        statusActions.visibility = GONE
        status.text = label.orEmpty()
        if (inBubble) {
            status.contentDescription = null
            if (unanswered && label != null) {
                unanswered = false
                showConnection()
            }
        }
        reflectVisibility()
    }

    /** The Keep Claude here code, set apart with a Copy action in the v12 look (the same words in the earlier one). */
    fun attachCode(line: String, code: String) {
        status(line)
        statusCode = code
        val p = palette
        if (p != null) {
            val text = SpannableStringBuilder(context.getString(R.string.b45_attach_steps)).append("\n")
            val start = text.length
            text.append(code)
            text.setSpan(TypefaceSpan("monospace"), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(AbsoluteSizeSpan(26, true), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(ForegroundColorSpan(p.text), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // Keep the full sentence with the code in the content description for TalkBack and the host.
            status.text = text
            status.contentDescription = line
        }
        setStatusActions(listOf(context.getString(R.string.b45_copy) to {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.b45_attach_title), code))
        }))
    }

    /** A failure the owner can act on: the plain line (earlier look) or title and detail (v12), then the actions. */
    fun failure(plain: String, title: String, detail: String, vararg choices: Pair<String, () -> Unit>) {
        status(plain)
        if (v12) {
            statusTitle = title
            val text = SpannableStringBuilder(title).append("\n").append(detail)
            text.setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            status.text = text
            status.contentDescription = "$title $detail"
        }
        setStatusActions(choices.toList())
    }

    private fun setStatusActions(choices: List<Pair<String, () -> Unit>>) {
        statusActions.removeAllViews()
        for ((label, run) in choices) statusActions.addView(action(label) { run() }.apply {
            if (v12) v12Button(palette!!, V12ButtonKind.OUTLINED)
        })
        statusActions.visibility = if (choices.isEmpty()) GONE else VISIBLE
        reflectVisibility()
    }

    fun resize(peek: Boolean) {
        showingPeek = peek
        reflectVisibility()
    }

    fun draft(text: String, sending: Boolean, preserveWhitespace: Boolean = false) {
        if (exactDraft != preserveWhitespace) {
            exactDraft = preserveWhitespace
            // Changing the line mode swaps the transformation method, and TextView then re-sets its current text.
            // That is not an owner edit: echoing it to actions.draft would put the previous text back in the thread
            // (an existing draft over a shared hand-off question, or a discarded question after Discard).
            changingDraft = true
            question.setSingleLine(!preserveWhitespace)
            question.maxLines = if (preserveWhitespace) 4 else 1
            changingDraft = false
        }
        if (question.text.toString() != text) {
            changingDraft = true
            question.setText(text)
            question.setSelection(question.length())
            changingDraft = false
        }
        busy = sending
        live?.draft(text, sending)
        question.isEnabled = !sending
        add.isEnabled = !sending
        pen.isEnabled = !sending
        voice.isEnabled = !sending
        chips.findViewById<DrawingChip>(R.id.b35_drawing_chip)?.setEditable(!sending)
        chips.findViewById<CompanionPhotoChip>(R.id.companion_photo_chip)?.setEditable(!sending)
        for (index in 0 until chips.childCount) {
            (chips.getChildAt(index) as? CompanionImageChip)?.setEditable(!sending)
            (chips.getChildAt(index) as? CompanionPhotoChip)?.setEditable(!sending)
        }
        send.isEnabled = !sending && validQuestion(if (preserveWhitespace) text else text.trim())
        send.alpha = if (v12 && !send.isEnabled) 0.4f else 1f
        reflectVisibility()
    }

    fun chips(selected: Map<CompanionChip, List<CaptureDraft>>, previewPhotos: Boolean = false,
              displayNames: Map<CompanionChip, String> = emptyMap(), videoPictures: Boolean = false) {
        reviewingPictures = videoPictures
        live?.reviewingPictures(videoPictures)
        starters.visibility = if (videoPictures) GONE else VISIBLE
        chips.removeAllViews()
        for ((chip, drafts) in selected) {
            if (videoPictures && chip == CompanionChip.FILE) {
                drafts.forEachIndexed { index, draft ->
                    chips.addView(CompanionPhotoChip(context, checkNotNull(draft.jpeg)) {
                        if (!busy) actions.dismissChip(chip)
                    }.apply {
                        number(index + 1, drafts.size)
                        setEditable(!busy)
                    })
                }
                continue
            }
            val drawing = drafts.singleOrNull()?.drawing
            if (drawing != null) {
                chips.addView(DrawingChip(context, drawing.attachment, drawing.expanded, actions::drawingSize) {
                    actions.dismissChip(chip)
                }.apply { setEditable(!busy) })
                continue
            }
            val photo = drafts.singleOrNull()?.takeIf { previewPhotos && chip == CompanionChip.FILE && it.safeTitle == "Photo" }?.jpeg
            if (photo != null) {
                chips.addView(CompanionPhotoChip(context, photo) { if (!busy) actions.dismissChip(chip) }
                    .apply { setEditable(!busy) })
                continue
            }
            val label = if (v12) composerChipLabel(context, chip, drafts, displayNames[chip])
                else context.getString(if (drafts.any(CaptureDraft::selectionCut)) R.string.companion_cut else chip.label())
            val image = drafts.singleOrNull()?.jpeg?.takeIf { chip == CompanionChip.IMAGE }
            val p = palette
            if (p != null && image != null) {
                chips.addView(CompanionImageChip(context, p, image, label) { if (!busy) actions.dismissChip(chip) }
                    .apply { setEditable(!busy) })
                continue
            }
            chips.addView(action(chip.label()) { if (!busy) actions.dismissChip(chip) }.apply {
                text = "$label  ×"
                contentDescription = context.getString(R.string.companion_remove, label)
                palette?.let {
                    v12Chip(it, on = true)
                    minHeight = context.dp(48)
                    minimumHeight = context.dp(48)
                }
            })
        }
        hasChips = selected.isNotEmpty()
        reflectVisibility()
    }

    fun groupSummary(group: String, count: Int) {
        palette?.let { groupLine.conversationGroup(it, group, count) }
        reflectVisibility()
    }

    fun hasPeekQuestion(): Boolean = v12 && lastAsk?.let { !actions.answered(it) } == true

    private fun askCard(message: CompanionMessage, ask: CompanionAsk, peek: Boolean): CompanionAskCard =
        CompanionAskCard(context, checkNotNull(palette), ask, peek, java.time.Instant::now,
            answered = { actions.answered(message) }, canReply = { actions.canAnswer(message) },
            reply = { actions.answerAsk(message, it) }, expand = actions::expand, useBar = inBubble)

    fun messages(thread: List<CompanionMessage>, makeCard: Boolean, notes: Boolean) {
        makeCardAvailable = makeCard
        notesAvailable = notes
        lastLine.text = thread.lastOrNull { it.answer != null }?.answer?.text?.lineSequence()?.firstOrNull().orEmpty()
        messages.removeAllViews()
        threadEmpty = thread.isEmpty()
        if (inBubble && threadEmpty) messages.addView(starters)
        else if (v12 && threadEmpty) messages.addView(visibilityHint)
        peekAsk.removeAllViews()
        lastAsk = if (v12) thread.lastOrNull { message ->
            message.answer?.ask?.let { !it.expired(java.time.Instant.now()) && !actions.answered(message) } == true
        } ?: thread.lastOrNull { it.answer != null }?.takeIf { it.answer?.ask != null } else null
        lastAsk?.let { message ->
            message.answer?.ask?.let { ask -> peekAsk.addView(askCard(message, ask, peek = true)) }
        }
        thread.forEach { message ->
            val page = message.page ?: return@forEach
            message.question?.let { question ->
                val p = palette
                if (inBubble) {
                    messages.addView(context.lineWords(question, LineTypes.read).apply {
                        setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                        background = context.lineShape(LineFill.tint, 18)
                    })
                    if (p != null && message.chips.isNotEmpty()) messages.addView(ownerAttachmentChips(context, p, message))
                } else if (p == null) {
                    messages.addView(text(15f).apply {
                        text = question
                        typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, context.dp(10), 0, 0)
                    })
                    if (message.chips.isNotEmpty()) messages.addView(text(12f).apply {
                        text = message.chips.joinToString(" · ") { context.getString(it.label()) }
                    })
                } else {
                    messages.addView(text(12f).apply {
                        v12Text(p.muted, 12f, 500)
                        text = context.getString(R.string.b45_you)
                        setPadding(context.dp(4), context.dp(12), 0, context.dp(4))
                    })
                    messages.addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        background = GradientDrawable().apply { setColor(p.sunken); cornerRadius = context.dp(16).toFloat() }
                        setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                        if (message.chips.isNotEmpty()) addView(ownerAttachmentChips(context, p, message))
                        addView(text(15f).apply { v12Text(p.text, 15f); text = question })
                    })
                }
            }
            message.answer?.let { answer ->
                if (!v12 || answer.text.isNotBlank()) answer(page, answer, message.referenceSources, message.pinPage ?: page,
                    message.linkTabs, if (inBubble) actions.study(message) else null, inBubble && message.numbered)
                if (inBubble && message === thread.lastOrNull { it.answer != null }) actions.pen()?.let { open ->
                    messages.addView(LineButtons.button(context, context.getText(R.string.line_pen_open), onTap = open))
                }
                if (inBubble) actions.markState(message)?.let { state ->
                    val label = context.getText(R.string.line_show_where)
                    if (state == MarkQuestion.State.WAITING) {
                        messages.addView(LineStates.waiting(context, label))
                    } else {
                        if (state == MarkQuestion.State.MISSED) {
                            messages.addView(context.lineWords(context.getText(R.string.line_where_none), LineTypes.second))
                        }
                        messages.addView(LineButtons.button(context, label, LineButtons.Style.SECOND) {
                            actions.showWhere(message)
                        })
                    }
                }
                if (inBubble && actions.canRemind(message)) {
                    val today = LocalDate.now()
                    AnswerDate.find(answer.text, today)?.let { date ->
                        messages.addView(LineButtons.button(context,
                            context.getString(R.string.line_reminder_action, date.words(today)), LineButtons.Style.SECOND) {
                            if (actions.canRemind(message) && AnswerDate.find(answer.text) == date)
                                actions.remind(message, date.day, date.sentence)
                        })
                    }
                }
                if (v12) answer.ask?.let { messages.addView(askCard(message, it, peek = false)) }
                message.cancelledAsk?.let { cancelled ->
                    messages.addView(text(13f).apply {
                        text = context.getString(R.string.b49_cancelled_question, cancelled.question)
                        palette?.let { v12Text(it.muted, 13f) }
                    })
                }
            }
        }
        scroll.post { scroll.fullScroll(FOCUS_DOWN) }
        reflectVisibility()
    }

    private fun answer(page: CompanionTab, answer: CompanionSay, sources: Map<String, CompanionTab>, pinPage: CompanionTab,
                       sent: List<CompanionTab>, study: (() -> Unit)?, numbered: Boolean) {
        val p = palette
        if (p != null && !inBubble) messages.addView(text(12f).apply {
            v12Text(p.info, 12f, 600)
            text = context.getString(R.string.b45_claude)
            setPadding(context.dp(4), context.dp(14), 0, context.dp(2))
        })
        val rows = if (numbered) groupSentences(answer, sources, sent) else emptyList()
        if (rows.isNotEmpty()) for ((number, sentence) in rows) {
            val row = LinearLayout(context)
            row.addView(groupNumber(context, number), context.lineDp(34), context.lineDp(34))
            row.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(context.lineDp(14), 0, 0, context.lineDp(16))
                addView(context.lineWords(sentence, LineTypes.row))
                addView(context.lineWords(webUri(sent[number - 1].address)?.host.orEmpty(), LineTypes.second))
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            messages.addView(row)
        } else messages.addView(text(15f).apply {
            setPadding(if (p == null) 0 else context.dp(4), context.dp(10), 0, 0)
            text = answer.text
            setTextIsSelectable(true)
            if (inBubble) lineAppearance(LineTypes.read) else if (p != null) v12Text(p.text, 15f)
        })
        for (ref in answer.references.distinctBy { it.number to it.elementId }.take(50)) {
            if (numbered && ref.elementId !in sources) continue
            messages.addView(text(13f).apply {
                text = if (ref.quote.isNullOrEmpty()) context.getString(R.string.companion_reference_number, ref.number)
                else context.getString(R.string.companion_reference, ref.number, ref.quote)
                if (p != null) { v12Text(p.muted, 13f); setPadding(context.dp(4), context.dp(4), 0, 0) }
            })
            messages.addView(action(R.string.companion_show) { actions.reveal(sources[ref.elementId] ?: page, ref) }.apply {
                if (p != null) {
                    v12Chip(p, on = true, icon = V12Icon.PREVIEW)
                    minimumHeight = context.dp(48)
                }
            })
        }
        if (p != null) {
            for (link in answer.links.distinct().filter { actions.canOpenLink(page, it, sent) }.take(50)) {
                messages.addView(conversationLinkButton(context, p, link) { actions.openLink(page, link, sent) })
            }
        }
        study?.let { open ->
            messages.addView(LineButtons.button(context, context.getText(R.string.line_answer_tutor), onTap = open))
        }
        val row = LinearLayout(context)
        row.addView(action(R.string.ask_copy) { actions.copy(answer) })
        val pin = action(R.string.ask_pin) { }
        pin.setOnClickListener { actions.pin(pinPage, answer, button = pin) }
        row.addView(pin)
        if (makeCardAvailable) row.addView(action(R.string.companion_card) { actions.card(page, answer) })
        if (notesAvailable) row.addView(action(R.string.companion_notes) { actions.notes(page, answer) })
        messages.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        })
        actions.pinState(pinPage, answer, pin)
    }

    private fun reflectVisibility() {
        val p = palette
        val body = searchable && !showingPeek
        visibilityHint.visibility = if (v12 && body && threadEmpty && status.text.isEmpty()) VISIBLE else GONE
        if (visibilityHint.visibility == VISIBLE) {
            val copy = context.getString(conversationVisibilityCopy(listening))
            if (visibilityHint.text.toString() != copy) visibilityHint.text = copy
        }
        val questionPeek = searchable && showingPeek && hasPeekQuestion()
        val waitingForAnswer = v12 && lastAsk?.let { message ->
            message.answer?.ask?.let { !it.expired(java.time.Instant.now()) && !actions.answered(message) } == true
        } == true
        peekAsk.visibility = if (questionPeek) VISIBLE else GONE
        groupLine.visibility = if (p != null && searchable && !showingPeek && groupLine.text.isNotEmpty()) VISIBLE else GONE
        // The v12 head carries Close; an unavailable page keeps it too, so the sheet can always be dismissed.
        head.visibility = if (p != null && !showingPeek) VISIBLE else GONE
        header.visibility = if ((searchable || p == null) && !questionPeek) VISIBLE else GONE
        stop.visibility = if (searchable && canStop) VISIBLE else GONE
        more.visibility = if (!reviewingPictures && (searchable || p == null)) VISIBLE else GONE
        scroll.visibility = if (body) VISIBLE else GONE
        empty.visibility = if (!searchable && !showingPeek) VISIBLE else GONE
        lastLine.visibility = if (searchable && showingPeek && lastLine.text.isNotEmpty()) VISIBLE else GONE
        modeAction.visibility = if (!v12 && body && !waitingForAnswer && !listening && modeAvailable && canKeep) VISIBLE else GONE
        openChat.visibility = if (body && !waitingForAnswer && canOpenChat) VISIBLE else GONE
        chatGpt.visibility = if (v12 && body && !waitingForAnswer && !busy && !exactDraft && !listening &&
            !modeAvailable && send.isEnabled && question.text.isNotBlank() && actions.canAskChatGpt(question.text.toString())
        ) VISIBLE else GONE
        statusCard.visibility = if (!questionPeek && !showingPeek && status.text.isNotEmpty()) VISIBLE else GONE
        status.visibility = if (!showingPeek && status.text.isNotEmpty()) VISIBLE else GONE
        chipsScroll.visibility = if (searchable && !waitingForAnswer && !showingPeek && hasChips) VISIBLE else GONE
        composer.visibility = if (searchable && !questionPeek && !waitingForAnswer) VISIBLE else GONE
        // B45: Send to Claude always reaches Claude; without Lemma's own transport it uses the hand-off link.
        send.visibility = VISIBLE
        // The earlier look keeps its legacy header text; the v12 one shows the state under the avatar.
        if (p != null && !searchable) state.visibility = GONE else state.visibility = VISIBLE
        placeAdd(taskAvailable && !taskActive && !searchable && !showingPeek)
        taskBody.visibility = if (taskActive) VISIBLE else GONE
        live?.let { current ->
            head.visibility = GONE
            avatar.visibility = GONE
            groupLine.visibility = GONE
            visibilityHint.visibility = GONE
            composer.visibility = GONE
            current.replying(waitingForAnswer)
            current.visibility = if (body && listening && !taskActive && !offline &&
                (!waitingForAnswer || lastAsk?.answer?.ask?.allowText == true)) VISIBLE else GONE
            state.lineAppearance(LineTypes.second, LineWords.quiet)
            status.lineAppearance(LineTypes.second, LineWords.quiet)
            stop.minimumHeight = context.dp(48)
            stop.lineAppearance(LineTypes.button, LineWords.alarmWords)
            more.minimumHeight = context.dp(48)
        }
        if (taskActive) {
            for (view in listOf(header, peekAsk, scroll, empty, statusCard, modeAction, openChat, chipsScroll, composer)) view.visibility = GONE
            head.visibility = if (BrowserChromePreferences(context).lineLook) GONE else VISIBLE
        }
    }

    private fun text(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(palette?.text ?: context.getColor(R.color.browser_menu_text))
        gravity = Gravity.CENTER_VERTICAL
    }

    fun input() = live?.bar?.editor ?: question

    private fun action(label: Int, onClick: () -> Unit) = action(context.getString(label), onClick).apply { setText(label) }

    private fun action(label: String, onClick: () -> Unit) = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        setTextColor(palette?.accent ?: context.getColor(R.color.browser_menu_text))
        minHeight = context.dp(44)
        minimumHeight = context.dp(44)
        minWidth = context.dp(48)
        minimumWidth = context.dp(48)
        isAllCaps = false
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
        palette?.let { p -> v12Text(p.accentInk, 14f, 600) }
    }
}

private object RippleDrawableCompat {
    fun slot(palette: V12Palette) = org.lemma.browser.shell.chrome.v12SlotBackground(palette)
}

internal fun AnswerDate.confirmed(context: Context): String =
    context.getString(R.string.line_reminder_saved, words(LocalDate.now()))

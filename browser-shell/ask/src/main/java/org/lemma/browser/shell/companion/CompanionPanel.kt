// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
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

internal class CompanionPanel(
    context: Context,
    private val actions: Actions,
) : LinearLayout(context) {
    /** B43 VP06: the Claude sheet on the v12 tokens while v12 is on (frames v9-c01, v9-c03, v9-c05; read once). */
    private val v12Palette = if (BrowserChromePreferences(context).v12Look) V12Tokens.palette(context) else null
    interface Actions {
        fun resize(distance: Float)
        fun menu(anchor: View)
        fun stop()
        fun keep()
        fun addContext()
        fun draw()
        fun drawingSize(expanded: Boolean)
        fun dismissChip(chip: CompanionChip)
        fun draft(text: String)
        fun send()
        fun expand()
        fun reveal(page: CompanionTab, reference: CompanionReference)
        fun canOpenLink(page: CompanionTab, link: CompanionLink): Boolean = false
        fun openLink(page: CompanionTab, link: CompanionLink) = Unit
        fun copy(answer: CompanionSay)
        fun pin(page: CompanionTab, answer: CompanionSay, auto: Boolean = false, button: Button? = null)
        fun pinState(page: CompanionTab, answer: CompanionSay, button: Button)
        fun card(page: CompanionTab, answer: CompanionSay)
        fun notes(page: CompanionTab, answer: CompanionSay)
        fun reopenChat()
    }

    private val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val state = text(14f).apply {
        id = R.id.companion_state
        typeface = Typeface.DEFAULT_BOLD
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        setPadding(context.dp(12), 0, 0, 0)
        var startX = 0f
        var startY = 0f
        setOnTouchListener { _, event ->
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
                    } else performClick()
                    true
                }
                else -> true
            }
        }
        setOnClickListener { actions.expand() }
    }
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
    private val scroll = ScrollView(context).apply { addView(messages) }
    private val status = text(13f).apply {
        id = R.id.companion_status
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(context.dp(12), context.dp(3), context.dp(12), context.dp(3))
    }
    private val modeAction = LinearLayout(context).apply {
        gravity = Gravity.START
        addView(action(R.string.companion_keep, actions::keep))
    }
    private val openChat = action(R.string.companion_reopen_chat, actions::reopenChat)
    private val chips = LinearLayout(context)
    private val chipsScroll = HorizontalScrollView(context).apply {
        addView(chips)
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
    private val question = EditText(context).apply {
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
        setOnFocusChangeListener { _, focused -> if (focused) actions.expand() }
    }
    private val send = action(R.string.companion_send_claude, actions::send).apply { id = R.id.companion_send }
    private var showingPeek = false
    private var searchable = true
    private var busy = false
    private var hasChips = false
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
        val palette = v12Palette
        if (palette == null) setBackgroundColor(context.getColor(R.color.browser_menu_surface))
        else background = android.graphics.drawable.GradientDrawable().apply {
            // The v12 sheet: surface with its top corners at 24 (spec sheet tier).
            setColor(palette.surface)
            val corner = context.dp(V12Sheet.CORNER).toFloat()
            cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
        }
        elevation = context.dp(10).toFloat()
        isClickable = true
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        header.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(state)
            addView(lastLine)
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(stop)
        header.addView(more)
        addView(header)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(status)
        addView(modeAction)
        addView(openChat)
        addView(chipsScroll)
        composer.addView(add)
        composer.addView(pen)
        composer.addView(question, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        composer.addView(send)
        addView(composer)
    }

    fun state(
        label: String, listening: Boolean, allowed: Boolean, available: Boolean, contextAllowed: Boolean, reopen: Boolean,
        canKeep: Boolean = true, canStop: Boolean = listening,
    ) {
        if (state.text.toString() != label) state.text = label
        this.listening = listening
        this.canKeep = canKeep
        this.canStop = canStop
        searchable = allowed
        modeAvailable = available
        add.visibility = if (contextAllowed) VISIBLE else GONE
        pen.visibility = if (contextAllowed) VISIBLE else GONE
        canOpenChat = reopen
        val sendLabel = if (listening) R.string.companion_send else R.string.companion_send_claude
        if (send.text != context.getString(sendLabel)) send.setText(sendLabel)
        reflectVisibility()
    }

    fun status(label: String?) {
        status.text = label.orEmpty()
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
        question.isEnabled = !sending
        add.isEnabled = !sending
        pen.isEnabled = !sending
        chips.findViewById<DrawingChip>(R.id.b35_drawing_chip)?.setEditable(!sending)
        chips.findViewById<CompanionPhotoChip>(R.id.companion_photo_chip)?.setEditable(!sending)
        send.isEnabled = !sending && validQuestion(if (preserveWhitespace) text else text.trim())
        reflectVisibility()
    }

    fun chips(selected: Map<CompanionChip, List<CaptureDraft>>, previewPhotos: Boolean = false) {
        chips.removeAllViews()
        for ((chip, drafts) in selected) {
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
            val label = context.getString(if (drafts.any(CaptureDraft::selectionCut)) R.string.companion_cut else chip.label())
            chips.addView(action(chip.label()) { if (!busy) actions.dismissChip(chip) }.apply {
                text = "$label  ×"
                contentDescription = context.getString(R.string.companion_remove, label)
            })
        }
        hasChips = selected.isNotEmpty()
        reflectVisibility()
    }

    fun messages(thread: List<CompanionMessage>, makeCard: Boolean, notes: Boolean) {
        makeCardAvailable = makeCard
        notesAvailable = notes
        lastLine.text = thread.lastOrNull { it.answer != null }?.answer?.text?.lineSequence()?.firstOrNull().orEmpty()
        messages.removeAllViews()
        thread.forEach { message ->
            val page = message.page ?: return@forEach
            message.question?.let { question ->
                messages.addView(text(15f).apply {
                    text = question
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, context.dp(10), 0, 0)
                })
                if (message.chips.isNotEmpty()) messages.addView(text(12f).apply {
                    text = message.chips.joinToString(" · ") { context.getString(it.label()) }
                })
            }
            message.answer?.let { answer -> answer(page, answer, message.referenceSources, message.pinPage ?: page) }
        }
        scroll.post { scroll.fullScroll(FOCUS_DOWN) }
        reflectVisibility()
    }

    private fun answer(page: CompanionTab, answer: CompanionSay, sources: Map<String, CompanionTab>, pinPage: CompanionTab) {
        messages.addView(text(15f).apply {
            setPadding(0, context.dp(10), 0, 0)
            text = answer.text
            setTextIsSelectable(true)
        })
        for (ref in answer.references.distinctBy { it.number to it.elementId }.take(50)) {
            messages.addView(text(13f).apply {
                text = if (ref.quote.isNullOrEmpty()) context.getString(R.string.companion_reference_number, ref.number)
                else context.getString(R.string.companion_reference, ref.number, ref.quote)
            })
            messages.addView(action(R.string.companion_show) { actions.reveal(sources[ref.elementId] ?: page, ref) })
        }
        if (v12Palette != null) {
            for (link in answer.links.distinct().filter { actions.canOpenLink(page, it) }.take(50)) {
                messages.addView(action(R.string.companion_show) { actions.openLink(page, link) }.apply {
                    text = link.label
                    contentDescription = link.label
                    minHeight = context.dp(48)
                    minimumHeight = context.dp(48)
                })
            }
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
        stop.visibility = if (searchable && canStop) VISIBLE else GONE
        scroll.visibility = if (searchable && !showingPeek) VISIBLE else GONE
        lastLine.visibility = if (searchable && showingPeek && lastLine.text.isNotEmpty()) VISIBLE else GONE
        modeAction.visibility = if (searchable && !showingPeek && !listening && modeAvailable && canKeep) VISIBLE else GONE
        openChat.visibility = if (searchable && !showingPeek && canOpenChat) VISIBLE else GONE
        status.visibility = if (!showingPeek && status.text.isNotEmpty()) VISIBLE else GONE
        chipsScroll.visibility = if (searchable && hasChips && !showingPeek) VISIBLE else GONE
        composer.visibility = if (searchable) VISIBLE else GONE
        send.visibility = if (modeAvailable) VISIBLE else GONE
    }

    private fun text(size: Float) = TextView(context).apply {
        textSize = size
        setTextColor(v12Palette?.text ?: context.getColor(R.color.browser_menu_text))
        gravity = Gravity.CENTER_VERTICAL
    }

    fun input() = question

    private fun action(label: Int, onClick: () -> Unit) = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        setText(label)
        setTextColor(v12Palette?.accent ?: context.getColor(R.color.browser_menu_text))
        minHeight = context.dp(44)
        minimumHeight = context.dp(44)
        minWidth = context.dp(48)
        minimumWidth = context.dp(48)
        isAllCaps = false
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }
}

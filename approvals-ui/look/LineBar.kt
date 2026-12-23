// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals.look

import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.lemma.browser.core.R

/** One editor and one stable row. The embedding window owns navigation, speech and all page state. */
class LineBar(context: Context) : LinearLayout(context) {
    enum class Mode { ADDRESS, SEARCH, TASK, BUBBLE }

    class Aside(
        val widthDp: Int,
        val taskName: CharSequence? = null,
        val create: (compact: Boolean) -> View,
    )

    data class Ids(
        val logo: Int, val address: Int, val pages: Int, val menu: Int,
        val site: Int, val profile: Int,
    )

    class AddressAction(val label: CharSequence, val icon: Int, val onTap: () -> Unit)

    class Model(
        val mode: Mode = Mode.ADDRESS,
        val ids: Ids? = null,
        val editOutside: (() -> Unit)? = null,
        val siteInfo: (() -> Unit)? = null,
        val popup: Boolean = false,
        val dismissOnSubmit: Boolean = true,
        val label: CharSequence = "",
        val hint: CharSequence? = null,
        val sign: Int? = null,
        val assistant: Assistant? = null,
        val private: Boolean = false,
        val pages: Int = 0,
        val aside: Aside? = null,
        val open: (() -> Unit)? = null,
        val held: (() -> Unit)? = null,
        val assistantTap: (() -> Unit)? = null,
        val assistantHold: (() -> Unit)? = null,
        val microphone: (() -> Unit)? = null,
        val attach: (() -> Unit)? = null,
        val copy: (() -> Unit)? = null,
        val profile: (() -> Unit)? = null,
        val newPrivate: (() -> Unit)? = null,
        val pageList: (() -> Unit)? = null,
        val menu: (() -> Unit)? = null,
        val typed: (String) -> Unit = {},
        val editing: (Boolean) -> Unit = {},
        addressAction: AddressAction? = null,
        val submit: (String) -> Unit,
    ) {
        // Private always keeps its exit control; the first page has its own New Private button.
        internal val addressAction = addressAction?.takeUnless { private || newPrivate != null || mode != Mode.ADDRESS }
    }

    private lateinit var model: Model
    private val clock = LineClock(this)
    private val progressClock = LineClock(this)
    private val row = context.row()
    val assistantAnchor: FrameLayout = AssistantAnchor(context)
    private var loading: LineRoundDrawable? = null
    private var progress: Float? = null
    private var lastRowWidth = 0
    private var binding = false
    private var submitLabel: CharSequence? = null
    private var submitAvailable = true

    fun submission(label: CharSequence?, enabled: Boolean) {
        if (submitLabel == label && submitAvailable == enabled) return
        submitLabel = label
        submitAvailable = enabled
        if (expanded) rebuildRow()
    }

    var expanded = false
        private set
    private val bubble get() = model.mode == Mode.BUBBLE
    private val app get() = if (model.private) null else model.assistant
    private val ink get() = when { model.private -> LineWords.privateWords; bubble -> LineWords.bubbleWords; else -> LineWords.barWords }
    private val mark get() = when { model.private -> LineWords.privateMark; bubble -> app?.mark ?: ink; else -> LineWords.barMark }
    private val disc get() = when { model.private -> LineFill.privateBarDisc; bubble -> LineFill.bubbleDisc; else -> LineFill.barDisc }
    private val surface get() = when { model.private -> LineFill.privateBar; bubble -> LineFill.bubble; else -> LineFill.bar }
    private val edge get() = if (bubble) 8 else 6
    private val retains get() = bubble || model.mode == Mode.TASK
    private val hint get() = model.hint ?: context.getString(when {
        model.private -> R.string.line_private_search
        context.lineLarge -> R.string.line_search_short
        else -> R.string.line_search
    })

    private val editorType = LineType(18f, 28f)

    val editor: EditText = object : EditText(context) {
        override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) closeEditor()
            return super.onKeyPreIme(keyCode, event)
        }
    }.apply {
        background = null
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
        maxLines = 6
        minLines = 1
        setHorizontallyScrolling(false)
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(context.lineDp(22))
        setPadding(context.lineDp(20), context.lineDp(14), context.lineDp(20), context.lineDp(4))
        setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_SEND || enter) {
                submit()
                true
            } else false
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable) {
                if (binding || !::model.isInitialized) return
                model.typed(text.toString())
                rebuildRow()
                requestLayout()
            }
        })
    }

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        addView(editor, full())
        addView(row, full())
    }

    fun bind(value: Model, initial: CharSequence = "") {
        require(value.mode != Mode.BUBBLE || value.assistant != null && !value.private)
        model = value
        binding = true
        editor.lineText(initial, editorType, ink.of(context), context.fonts())
        editor.setTag(R.id.line_type, editorType)
        editor.lineBox(initial.ifEmpty { hint })
        // Android lays out a hint independently. An empty Editable has no glyph run on which
        // to apply its line-height span, so reserve one scaled line and style the actual hint.
        val line = editor.lineHeightPixels(editorType)
        editor.minHeight = editor.paddingTop + line + editor.paddingBottom
        editor.hint = lineContent(hint, line)
        editor.setHintTextColor((when { model.private -> LineWords.privateMark; bubble -> LineWords.bubbleHint
            else -> LineWords.barHint }).of(context))
        editor.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            (if (bubble) EditorInfo.IME_ACTION_SEND else EditorInfo.IME_ACTION_GO)
        if (Build.VERSION.SDK_INT >= 29) editor.textCursorDrawable = context.lineShape(mark, 0).apply {
            setSize(context.lineDp(2.5), context.lineDp(22))
        }
        binding = false
        lineBox(value.label.ifEmpty { hint })
        val r = context.lineDp(30).toFloat()
        background = context.lineShape(surface, 30, if (bubble) app?.colour else null, 3).apply {
            if (bubble) cornerRadii = floatArrayOf(r, r, r, r, context.lineDp(6).toFloat(), context.lineDp(6).toFloat(), r, r)
        }
        render()
    }

    fun openEditor(initial: CharSequence? = null) {
        if (expanded) return
        if (initial != null) {
            binding = true
            editor.lineText(initial, editorType, ink.of(context), context.fonts())
            binding = false
        }
        expanded = true
        model.open?.invoke()
        model.editing(true)
        render()
        editor.requestFocus()
        editor.setSelection(editor.length())
        editor.post {
            if (expanded && editor.isAttachedToWindow) {
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    fun closeEditor() {
        if (!expanded) return
        expanded = false
        if (!retains) {
            binding = true
            editor.text.clear()
            binding = false
        }
        editor.clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        model.editing(false)
        render()
    }

    fun insertSpeech(words: String) {
        if (!expanded || model.private || model.microphone == null || words.isBlank()) return
        val from = minOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(0)
        val to = maxOf(editor.selectionStart, editor.selectionEnd).coerceAtLeast(from)
        val before = if (from > 0 && !editor.text[from - 1].isWhitespace()) " " else ""
        val after = if (to < editor.length() && !editor.text[to].isWhitespace()) " " else ""
        val inserted = before + words.trim() + after
        editor.text.replace(from, to, inserted)
        editor.setSelection(from + inserted.length)
    }

    private fun submit() {
        val value = editor.text.toString()
        if (!submitAvailable || value.isBlank()) return
        model.submit(value)
        if (model.dismissOnSubmit) closeEditor()
    }

    private fun render() {
        editor.visibility = if (expanded) VISIBLE else GONE
        val high = if (context.lineLarge && !expanded) 68 else 60
        val left = if (expanded || bubble) edge else if (context.lineLarge) 8 else 6
        val right = if (expanded || bubble) edge else if (context.lineLarge) 6 else 4
        row.setPadding(context.lineDp(left), 0, context.lineDp(right), if (expanded) context.lineDp(edge) else 0)
        row.layoutParams = full().apply { height = context.lineDp(if (expanded) 48 + edge else high) }
        rebuildRow()
    }

    private fun rebuildRow() {
        row.removeAllViews()
        if (expanded) opened() else closed()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        if (available > 0 && lastRowWidth != available && ::model.isInitialized) {
            lastRowWidth = available
            rebuildRow()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var wasOpen = false
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!::model.isInitialized) return
        createProgress()
        val toggle = wasOpen != expanded
        wasOpen = expanded
        if (oldh == 0 || h == oldh) return
        val y = translationY + h - oldh
        translationY = y
        val name = if (!toggle) "bar.type" else if (expanded) "bar.open" else "bar.close"
        val track = if (toggle) "op" else "ln"
        clock.play(name, track to { p -> translationY = y * (1f - p) },
            (if (toggle) "l.q" else "go") to { p -> if (toggle && expanded) editor.alpha = p else editor.alpha = 1f })
    }

    private fun logo(open: Boolean): View {
        val app = app
        val title = when {
            model.mode == Mode.SEARCH -> context.getString(R.string.line_choose_who)
            app == null -> context.getString(R.string.line_no_app)
            else -> context.getString(R.string.line_ask_app, app.displayName(context, true))
        }
        val accent = when { bubble -> app?.mark; app != null -> app.nearMark; else -> mark } ?: mark
        val fill = when { bubble -> app?.colour; app != null && app != Assistant.OTHER -> app.near; open -> disc; else -> null }
        return assistantAnchor.apply {
            removeAllViews()
            setOnClickListener(null)
            setOnLongClickListener(null)
            isClickable = false
            isLongClickable = false
            contentDescription = null
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            lineBox(title)
            val box = if (open) 48 else 40
            val size = when { open -> 30; app != null -> 24; context.lineLarge -> 34; else -> 29 }
            val sign = context.lineIcon(R.drawable.line_mark, size, accent).lineBox("icon of $title").apply {
                background = context.lineShape(fill, box / 2, if (!open && app == Assistant.OTHER) LineEdge.barEdge else null)
                val padding = context.lineDp((box - size) / 2f)
                setPadding(padding, padding, padding, padding)
            }
            addView(sign, FrameLayout.LayoutParams(context.lineDp(box), context.lineDp(box), Gravity.CENTER))
            if (model.assistantTap != null && !model.private) {
                contentDescription = title
                tap(accent) { model.assistantTap?.invoke() }
                if (model.assistantHold != null) setOnLongClickListener { model.assistantHold?.invoke(); true }
            } else importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun closed() {
        val large = context.lineLarge
        fun add(view: View) = row.addView(view, LayoutParams(context.lineDp(48), context.lineDp(56)))
        add(logo(false).apply { id = model.ids?.logo ?: NO_ID })
        val draft = retains && editor.text.isNotEmpty()
        val text = if (draft) editor.text.toString() else model.label.ifEmpty { hint }
        val label = context.row().apply {
            id = model.ids?.address ?: NO_ID
            lineBox(text)
            if (app != null && model.sign == null) setPadding(context.lineDp(6), 0, 0, 0)
            model.sign?.takeIf { !draft }?.let { resource ->
                val icon = context.lineIcon(resource, if (large) 22 else 17, ink).lineBox("icon of $text")
                (icon.layoutParams as LayoutParams).marginEnd = context.lineDp(7)
                addView(icon)
                if (model.siteInfo != null) {
                    icon.id = model.ids?.site ?: NO_ID
                    icon.contentDescription = text
                    icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
                    icon.tap(ink) { model.siteInfo?.invoke() }
                    post {
                        touchDelegate = android.view.TouchDelegate(android.graphics.Rect(0, 0, context.lineDp(48), height), icon)
                    }
                }
            }
            val type = if (large) LineType(24f, 30f) else LineType(17f, 22f)
            val colour = when {
                model.label.isNotEmpty() || draft -> ink
                model.private -> LineWords.privateMark
                bubble -> LineWords.bubbleHint
                else -> LineWords.barHint
            }
            addView(context.lineWords(text, type, colour).apply {
                isSingleLine = true
                ellipsize = if (!draft && model.label.isNotEmpty()) TextUtils.TruncateAt.START else TextUtils.TruncateAt.END
            }, weight())
            tap(ink) { model.editOutside?.invoke() ?: openEditor() }
            if (model.held != null) setOnLongClickListener { model.held?.invoke(); true }
        }
        row.addView(label, weight().apply { height = context.lineDp(56) })
        if (draft) {
            row.addView(send(false), LayoutParams(WRAP_CONTENT, context.lineDp(48)))
            return
        }
        if (!model.private) model.newPrivate?.let { action ->
            add(context.lineIconButton(context.getString(R.string.line_open_private), R.drawable.line_icon_eyeoff,
                tint = LineWords.onPrivateLight, fill = LineFill.privateLight, onTap = action).apply {
                id = model.ids?.profile ?: NO_ID
            })
        }
        val addressAction = model.addressAction
        if (addressAction != null) {
            row.addView(context.addressButton(addressAction), LayoutParams(context.lineDp(48), context.lineDp(48)))
        } else if (!large) model.profile?.let { profile ->
            val private = model.private
            val sign = if (private) R.drawable.line_icon_eyeoff else R.drawable.line_icon_user
            val colour = if (private) LineWords.onPrivateLight else LineWords.badgeWords
            val title = context.getString(if (private) R.string.line_private else R.string.line_personal)
            add(FrameLayout(context).apply {
                id = model.ids?.profile ?: NO_ID
                contentDescription = title
                lineBox(title)
                val icon = context.lineIcon(sign, 21, colour).apply {
                    background = context.lineShape(if (private) LineFill.privateLight else LineFill.badge, 19)
                    val padding = context.lineDp(8.5f)
                    setPadding(padding, padding, padding, padding)
                }
                addView(icon, FrameLayout.LayoutParams(context.lineDp(38), context.lineDp(38), Gravity.CENTER))
                tap(colour, profile)
            })
        }
        model.pageList?.let { pageList ->
            if (model.popup) {
                add(context.lineIconButton(context.getString(R.string.line_close), R.drawable.line_icon_close,
                    tint = ink, onTap = pageList).apply { id = model.ids?.pages ?: NO_ID })
                return@let
            }
            val title = if (model.pages == 1) context.getString(R.string.line_one_page)
                else context.getString(R.string.line_pages, model.pages)
            add(FrameLayout(context).apply {
                id = model.ids?.pages ?: NO_ID
                lineBox(title)
                contentDescription = title
                val type = if (large) LineType(20f, 24f, 680) else LineType(16f, 20f, 680)
                val number = context.lineWords(model.pages.toString(), type, ink).apply {
                    gravity = Gravity.CENTER
                    background = context.lineShape(null, 8, ink)
                    minimumWidth = context.lineDp(if (large) 34 else 27)
                    minimumHeight = minimumWidth
                }
                addView(number, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                tap(ink, pageList)
            })
        }
        model.menu?.let { add(context.lineIconButton(context.getString(R.string.line_menu), R.drawable.line_icon_more,
            if (large) 28 else 23, ink, onTap = it).apply { id = model.ids?.menu ?: NO_ID }) }
        model.attach?.let { add(context.lineIconButton(context.getString(R.string.line_clip), R.drawable.line_icon_clip,
            tint = ink, onTap = it)) }
    }

    private fun send(round: Boolean): View {
        val label = submitLabel ?: context.getString(when (model.mode) {
            Mode.BUBBLE -> R.string.line_send
            Mode.TASK -> R.string.line_start
            else -> R.string.line_go
        })
        val fill = when { bubble -> app!!.colour; model.private -> LineFill.privateLight; else -> LineFill.marigold }
        val colour = when { bubble -> app!!.arrow; model.private -> LineWords.onPrivateLight; else -> LineWords.onGold }
        return if (round || bubble) context.lineIconButton(label, R.drawable.line_icon_up_24, 24, colour, fill, ::submit)
        else context.lineWords(label, LineTypes.button, colour).apply {
            inset(20, 0)
            gravity = Gravity.CENTER
            background = context.lineShape(fill, 24)
            tap(colour, ::submit)
        }
    }

    private fun opened() {
        val unit = context.lineDp(48)
        val gap = context.lineDp(6)
        val mic = model.microphone.takeUnless { model.private }
        val copy = model.mode == Mode.ADDRESS
        val extra = if (copy) model.copy else model.attach
        val clear = editor.text.isNotEmpty() && (model.mode == Mode.ADDRESS || model.mode == Mode.SEARCH)
        val aside = model.aside
        val submit = if (submitAvailable && (editor.text.isNotEmpty() || bubble)) send(false) else null
        submit?.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.makeMeasureSpec(unit, MeasureSpec.EXACTLY))
        val measured = if (bubble) unit else submit?.measuredWidth ?: 0
        val fit = LineBarLayout.fit(lastRowWidth - context.lineDp(2 * edge), unit, gap, measured,
            mic != null, clear, extra != null, context.lineDp(aside?.widthDp ?: 0))
        fun cell(view: View, width: Int = unit) {
            row.addView(view, LayoutParams(width, unit).apply { if (row.childCount > 0) marginStart = gap })
        }
        cell(logo(true).apply { id = model.ids?.logo ?: NO_ID })
        if (aside != null) {
            val compact = resources.configuration.screenWidthDp == 320 && expanded && editor.text.isNotEmpty() &&
                aside.widthDp == 91 && aside.taskName != null
            val control = aside.create(compact)
            if (compact) control.contentDescription = context.getString(R.string.line_stop_task, aside.taskName)
            cell(control, if (compact) unit else context.lineDp(aside.widthDp))
        }
        row.addView(View(context), weight().apply { height = 0 })
        if (mic != null) cell(context.lineIconButton(context.getString(R.string.line_mic), R.drawable.line_icon_mic,
            24, ink, disc, mic))
        if (fit.extra && extra != null) {
            val text = context.getString(if (copy) R.string.line_copy else R.string.line_clip)
            val icon = if (copy) R.drawable.line_icon_copy else R.drawable.line_icon_clip
            cell(context.lineIconButton(text, icon, 24, ink, disc, extra))
        }
        if (clear) cell(context.lineIconButton(context.getString(R.string.line_clear), R.drawable.line_icon_close,
            24, ink, disc) { editor.text.clear() })
        if (submit != null) cell(if (fit.round) send(true) else submit, if (fit.round) unit else measured)
    }

    fun loading(fraction: Float?) {
        progress = fraction?.coerceIn(0f, 1f)
        progressClock.cancel()
        if (progress == null) { loading = null; invalidate(); return }
        if (loading == null) createProgress()
        val rim = loading ?: return
        val start = rim.part
        val end = progress ?: return
        progressClock.play("load.step", "load" to { t -> rim.part = start + (end - start) * t; invalidate() })
    }

    private fun createProgress() {
        if (width <= 0 || height <= 0 || progress == null) return
        val density = resources.displayMetrics.density
        loading = LineRoundDrawable(LineRound(width / density, height / density), density,
            ink.of(context), mark.of(context)).also {
            it.setBounds(0, 0, width, height)
            it.part = progress ?: 0f
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        loading?.draw(canvas)
    }
}

/** Dispatch through the same actions as TalkBack, without also firing the platform long press. */
private class AssistantAnchor(context: Context) : FrameLayout(context) {
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var x0 = 0f
    private var y0 = 0f
    private val hold = Runnable {
        if (isPressed && isEnabled && isShown && isAttachedToWindow && isLongClickable) {
            isPressed = false
            performLongClick()
        }
    }

    private fun release() {
        removeCallbacks(hold)
        isPressed = false
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!isLongClickable || !isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                release()
                x0 = event.x
                y0 = event.y
                isPressed = true
                postDelayed(hold, 380L)
            }
            android.view.MotionEvent.ACTION_MOVE ->
                if (kotlin.math.abs(event.x - x0) > slop || kotlin.math.abs(event.y - y0) > slop) release()
            android.view.MotionEvent.ACTION_UP -> {
                val click = isPressed
                release()
                if (click) performClick()
            }
            else -> release()
        }
        return true
    }
}

internal fun Context.addressButton(action: LineBar.AddressAction, tablet: Boolean = false): View {
    val tint = if (tablet) LineWords.mintLabelWords else LineWords.badgeWords
    val fill = if (tablet) LineFill.mintLabel else LineFill.badge
    return object : FrameLayout(this) {
        override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
    }.apply {
        contentDescription = action.label
        lineBox(action.label)
        val sign = context.lineIcon(action.icon, 21, tint).apply {
            background = context.lineShape(fill, 19)
            val inset = context.lineDp(8.5f)
            setPadding(inset, inset, inset, inset)
        }
        addView(sign, FrameLayout.LayoutParams(context.lineDp(38), context.lineDp(38), Gravity.CENTER))
        tap(tint, action.onTap)
    }
}

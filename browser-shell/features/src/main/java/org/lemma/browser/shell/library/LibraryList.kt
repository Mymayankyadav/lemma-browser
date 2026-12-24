// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.annotation.SuppressLint
import android.app.Activity
import android.widget.FrameLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12SlotBackground
import org.lemma.browser.shell.chrome.v12Text
import java.net.URI
import java.util.Date
import kotlin.math.abs

internal sealed interface LibraryRow {
    data class Heading(val label: CharSequence) : LibraryRow
    data class Message(val label: CharSequence, val artwork: Boolean = false, val action: LibraryAction? = null) : LibraryRow
    data class Item(
        val title: CharSequence,
        val details: CharSequence,
        val state: CharSequence? = null,
        val checked: Boolean? = null,
        val open: (() -> Unit)? = null,
        val longPress: (() -> Unit)? = null,
        val actions: List<LibraryAction> = emptyList(),
        val quickActions: List<LibraryAction> = emptyList(),
        val swipe: LibraryAction? = null,
        val showProgress: Boolean = false,
        val progress: Int? = null,
        val icon: V12Icon? = null,
        val trailingText: CharSequence? = null,
        val readerAction: LibraryAction? = null,
        val editAction: LibraryAction? = null,
    ) : LibraryRow
}

internal abstract class LibraryListScreen(activity: Activity, title: Int, searchHint: Int) :
    LibraryScreen(activity, title, searchHint) {
    /** B43 VP04: the glyph on each row's 36 tile in the v12 look (read when a row is drawn). */
    protected open val rowIcon: V12Icon? get() = null
    protected open val flatRows: Boolean get() = false
    protected open val inlineActions: Boolean get() = flatRows
    private val rows = LibraryAdapter(ui, v12, line, palette, { rowIcon }, flatRows, inlineActions) { showActions(it) }
    private val list = ListView(ui).apply {
        adapter = rows
        divider = null
        itemsCanFocus = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (line) {
            setPaddingRelative(ui.dp(20), 0, ui.dp(12), ui.dp(20))
            clipToPadding = false
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        } else if (v12) {
            // The rows draw their own cards 16 in from the edges; the press shows on the row, not the list.
            val inset = if (flatRows) 0 else ui.dp(if (org.lemma.browser.shell.chrome.V12Sheet.wide(ui)) 32 else V12Library.CARD_INSET)
            setPaddingRelative(inset, 0, inset, ui.dp(V12Library.CARD_INSET))
            clipToPadding = false
            selector = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        }
    }

    init { body.addView(list, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }

    protected fun listFailed(history: Boolean = false, retry: () -> Unit) {
        if (!line) { failed(); return }
        val title = ui.getString(if (history) R.string.line_list_bad_history else R.string.line_list_bad)
        rows.submit(listOf(LibraryRow.Message(title, action = action(R.string.line_list_retry) {
            if (active) retry()
        })))
        list.setSelection(0)
    }

    protected fun display(rows: List<LibraryRow>, emptyLabel: Int, scrollToTop: Boolean = false, emptyAction: LibraryAction? = null) {
        this.rows.submit(rows.ifEmpty { listOf(LibraryRow.Message(ui.getString(emptyLabel), artwork = v12 && emptyLabel in setOf(
            R.string.library_history_empty, R.string.library_empty_bookmarks, R.string.library_empty_read,
            R.string.library_empty_unread, R.string.library_downloads_empty,
        ), action = emptyAction)) })
        if (scrollToTop) list.setSelection(0)
    }
}

private class LibraryAdapter(
    private val context: Context,
    private val v12: Boolean,
    private val line: Boolean,
    private val palette: V12Palette,
    private val icon: () -> V12Icon?,
    private val flatRows: Boolean,
    private val inlineActions: Boolean,
    private val menu: (List<LibraryAction>) -> Unit,
) : BaseAdapter() {
    private var rows = emptyList<LibraryRow>()

    fun submit(items: List<LibraryRow>) {
        rows = items
        notifyDataSetChanged()
    }

    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun areAllItemsEnabled() = false
    override fun isEnabled(position: Int) = rows[position] is LibraryRow.Item ||
        v12 && (rows[position] as? LibraryRow.Message)?.action != null
    override fun getViewTypeCount() = if (v12) 4 else 3
    override fun getItemViewType(position: Int) = when (val row = rows[position]) {
        is LibraryRow.Heading -> 0
        is LibraryRow.Message -> if (v12 && row.artwork) 3 else 1
        is LibraryRow.Item -> 2
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        if (line) return when (val row = rows[position]) {
            is LibraryRow.Heading -> context.lineWords(row.label, LineTypes.section).apply {
                setPaddingRelative(0, context.dp(16), 0, context.dp(6))
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }
            is LibraryRow.Message -> context.libraryMessage(row)
            is LibraryRow.Item -> (convertView as? LibraryRowView ?:
                LibraryRowView(context, menu, palette, inlineActions, true)).apply {
                bind(row)
                lineStyle(row, row.icon ?: icon())
            }
        }
        return classic(position, convertView)
    }

    private fun classic(position: Int, convertView: View?): View = when (val row = rows[position]) {
        is LibraryRow.Heading -> (convertView as? TextView ?: context.libraryText(14f, secondary = true).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPaddingRelative(context.dp(16), context.dp(16), context.dp(16), context.dp(8))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
            if (v12) v12CardHeading(palette)
        }).apply {
            text = row.label
            if (v12) {
                val gap = context.v12CardGap(position)
                setPaddingRelative(context.dp(16), gap + context.dp(12), context.dp(16), context.dp(4))
                background = context.v12CardRow(palette, first = true, last = V12Library.edges(rows, position).second, topGap = gap)
            }
        }
        is LibraryRow.Message -> if (v12 && row.artwork) {
            (convertView as? LinearLayout ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(if (flatRows) context.dp(16) else 0, context.dp(24), if (flatRows) context.dp(16) else 0, context.dp(16))
                addView(android.widget.ImageView(context).apply {
                    id = R.id.b47h_empty_artwork
                    scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(context.dp(144), context.dp(112)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                addView(LinearLayout(context).apply {
                    id = R.id.b47h_empty_card
                    orientation = LinearLayout.VERTICAL
                    setPaddingRelative(context.dp(16), context.dp(16), context.dp(16), context.dp(16))
                    background = context.v12CardRow(palette, true, true)
                    addView(context.libraryText(18f).apply {
                        v12Text(palette.text, 18f, 600)
                        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                    })
                    addView(context.libraryText(14f, secondary = true).apply {
                        v12Text(palette.muted, 14f)
                        setPadding(0, context.dp(16), 0, 0)
                    })
                    addView(context.libraryButton("") {}.apply {
                        v12Button(palette, V12ButtonKind.PRIMARY)
                        val plus = V12IconDrawable(context, V12Icon.PLUS, palette.onAccent, context.dp(18))
                        plus.setBounds(0, 0, plus.intrinsicWidth, plus.intrinsicHeight)
                        setCompoundDrawablesRelative(plus, null, null, null)
                        compoundDrawablePadding = context.dp(8)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = context.dp(16) })
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(24) })
            }).apply {
                val history = row.label == context.getString(R.string.library_history_empty)
                (getChildAt(0) as android.widget.ImageView).setImageDrawable(
                    if (history) V12HistoryEmptyArtwork(context) else V12IconDrawable(context, icon() ?: V12Icon.GLOBE, palette.accentInk, context.dp(64))
                )
                val card = getChildAt(1) as LinearLayout
                (card.getChildAt(0) as TextView).text = if (history) context.getString(R.string.b47h_history_empty_title) else row.label
                (card.getChildAt(1) as TextView).apply {
                    setText(R.string.b47h_history_empty_detail)
                    visibility = if (history) View.VISIBLE else View.GONE
                }
                (card.getChildAt(2) as android.widget.Button).apply {
                    val action = row.action
                    visibility = if (action == null) View.GONE else View.VISIBLE
                    text = action?.label
                    isEnabled = action?.enabled == true
                    setOnClickListener { if (action?.enabled == true) action.run() }
                }
            }
        } else (convertView as? TextView ?: context.libraryText(16f, secondary = true).apply {
            setPaddingRelative(context.dp(16), context.dp(24), context.dp(16), context.dp(16))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (v12) v12Text(palette.muted, 15f)
        }).apply { text = row.label }
        is LibraryRow.Item -> (convertView as? LibraryRowView ?: LibraryRowView(context, menu, if (v12) palette else null, v12 && inlineActions)).apply {
            bind(row)
            if (v12) {
                val (first, last) = V12Library.edges(rows, position)
                if (flatRows) v12Flat(row.icon ?: icon())
                else v12Card(first, last, if (first) context.v12CardGap(position) else 0, row.icon ?: icon())
            }
        }
    }
}

private class LibraryRowView(
    context: Context,
    showActions: (List<LibraryAction>) -> Unit,
    /** The v12 tokens when the v12 look is on; null keeps the earlier look. */
    private val palette: V12Palette? = null,
    private val inlineActions: Boolean = false,
    private val line: Boolean = false,
) : LinearLayout(context) {
    private val face = if (line) FrameLayout(context) else null
    private var item: LibraryRow.Item? = null
    private val title = context.libraryText(16f)
    private val details = context.libraryText(14f, secondary = true)
    private val state = context.libraryText(14f, secondary = true)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        max = 100
    }
    private val primary = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(56)
        setPaddingRelative(context.dp(16), context.dp(10), context.dp(8), context.dp(10))
        setBackgroundResource(context.libraryAttribute(android.R.attr.selectableItemBackground).resourceId)
        setAccessibilityDelegate(object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                item?.swipe?.let { info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.library_swipe_action, it.label)) }
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                val swipe = item?.swipe
                if (action == R.id.library_swipe_action && swipe != null) {
                    swipe.run()
                    return true
                }
                return super.performAccessibilityAction(host, action, args)
            }
        })
        for (view in listOf(title, details, state, progress)) {
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(view, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    private val tick = CheckBox(context).apply {
        minimumHeight = context.dp(56)
        setPaddingRelative(context.dp(12), context.dp(8), context.dp(8), context.dp(8))
        setOnClickListener { item?.open?.invoke() }
    }
    private val menu = context.libraryIcon(R.drawable.library_more, "") {
        val current = item ?: return@libraryIcon
        val edit = current.editAction
        if (line && edit != null) edit.run() else showActions(current.actions)
    }
    private val quickActions = LinearLayout(context).apply { setPaddingRelative(context.dp(8), 0, context.dp(8), 0) }
    private val quickButtons = List(2) { index ->
        context.libraryButton("") { item?.quickActions?.getOrNull(index)?.run?.invoke() }
    }
    private val trailing = context.libraryText(12f, secondary = true).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        minimumHeight = context.dp(48)
        minimumWidth = context.dp(48)
        setPaddingRelative(context.dp(4), 0, context.dp(12), 0)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        palette?.let { v12Text(it.muted, 12f) }
    }
    private val reader = context.libraryButton("") { item?.readerAction?.run?.invoke() }.apply {
        visibility = GONE
        palette?.let { colors ->
            v12Button(colors, V12ButtonKind.QUIET)
            setTextColor(colors.accentInk)
            val glyph = V12IconDrawable(context, V12Icon.READING, colors.accentInk, context.dp(16))
            glyph.setBounds(0, 0, glyph.intrinsicWidth, glyph.intrinsicHeight)
            setCompoundDrawablesRelative(glyph, null, null, null)
            compoundDrawablePadding = context.dp(6)
        }
    }
    private val swipe = RowSwipe(context) { item?.swipe?.run() }

    init {
        orientation = VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (face != null) addView(face, LayoutParams(context.dp(42), context.dp(42)).apply {
                marginEnd = context.dp(12)
            })
            addView(primary, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(tick, LayoutParams(0, WRAP_CONTENT, 1f))
            if (palette != null) addView(trailing, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            if (inlineActions) addView(quickActions, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(menu)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        quickButtons.forEach {
            quickActions.addView(it, if (inlineActions) LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                else LayoutParams(0, WRAP_CONTENT, 1f))
        }
        if (!inlineActions) addView(quickActions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (inlineActions) addView(reader, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            marginStart = context.dp(60)
            bottomMargin = context.dp(4)
        })
        if (palette == null) addView(context.libraryDivider()) else if (!line) v12Look(palette)
    }

    fun lineStyle(row: LibraryRow.Item, icon: V12Icon?) {
        val holder = face ?: return
        val reading = icon == V12Icon.READING
        val file = icon == V12Icon.DOWNLOAD
        val folder = icon == V12Icon.LAYERS
        holder.removeAllViews()
        holder.visibility = if (reading || row.checked != null) GONE else VISIBLE
        if (holder.visibility == VISIBLE) {
            val mark = when {
                folder -> Signs.drawable.line_icon_folder
                file -> Signs.drawable.line_icon_file
                else -> null
            }
            if (mark == null) holder.addView(LineRows.letter(context, row.details.toString().ifBlank { row.title.toString() }),
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            else holder.addView(context.lineIcon(mark, 24), FrameLayout.LayoutParams(context.dp(24), context.dp(24), Gravity.CENTER))
            holder.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        primary.minimumHeight = context.dp(65)
        primary.setPaddingRelative(0, context.dp(8), context.dp(6), context.dp(8))
        title.lineAppearance(if (reading) LineType(22f, 27f, 620, serif = true) else LineType(18f, 22f, 580))
        title.maxLines = if (context.lineLarge) 6 else 4
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        details.lineAppearance(LineType(14f, 17f, 460), LineWords.quiet)
        details.maxLines = if (file || reading || context.lineLarge) 3 else 1
        details.ellipsize = if (details.maxLines == 1) android.text.TextUtils.TruncateAt.START else android.text.TextUtils.TruncateAt.END
        state.lineAppearance(LineTypes.second, LineWords.quiet)
        tick.lineAppearance(LineTypes.row)
        trailing.lineAppearance(LineTypes.second, LineWords.quiet)
        row.editAction?.let { menu.contentDescription = it.label }
        menu.setImageResource(Signs.drawable.line_icon_more)
        menu.setColorFilter(LineWords.words.of(context))
        menu.layoutParams = LayoutParams(context.dp(48), context.dp(48))
        menu.setPadding(context.dp(12), context.dp(12), context.dp(12), context.dp(12))
        if (row.showProgress) {
            progress.progressTintList = android.content.res.ColorStateList.valueOf(LineFill.neel.of(context))
            progress.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(LineFill.tint.of(context))
        }
        quickButtons.forEachIndexed { index, button ->
            val action = row.quickActions.getOrNull(index) ?: return@forEachIndexed
            button.text = action.label
            button.setCompoundDrawablesRelative(null, null, null, null)
            button.libraryLook()
            button.layoutParams = if (inlineActions) LayoutParams(WRAP_CONTENT, WRAP_CONTENT) else LayoutParams(0, WRAP_CONTENT, 1f)
        }
        reader.libraryLook()
        reader.setCompoundDrawablesRelative(null, null, null, null)
    }

    /** Frame `.br-row`: the title 16/630 over the detail 12 muted, the row's own menu as the v12 More slot. */
    private fun v12Look(palette: V12Palette) {
        title.v12Text(palette.text, V12Library.TITLE_SP, V12Library.TITLE_WEIGHT)
        details.v12Text(palette.muted, V12Library.DETAIL_SP)
        state.v12Text(palette.muted, V12Library.DETAIL_SP)
        tick.v12Text(palette.text, 15f)
        tick.buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
        menu.setImageDrawable(V12IconDrawable(context, V12Icon.MENU_V, palette.muted, context.dp(22)))
        menu.background = v12SlotBackground(palette)
        quickButtons.forEach { it.v12Button(palette, if (inlineActions) V12ButtonKind.OUTLINED else V12ButtonKind.QUIET) }
    }

    /** Draws this row's share of its card, with the gap above a card's first row and the 36 tile at its start. */
    fun v12Card(first: Boolean, last: Boolean, gap: Int, icon: V12Icon?) {
        val palette = palette ?: return
        background = context.v12CardRow(palette, first, last, gap)
        setPadding(0, gap, 0, 0)
        primary.background = context.v12RowPress(palette, icon)
        val start = context.dp(12) + if (icon == null) 0 else context.dp(V12Library.TILE + 12)
        primary.setPaddingRelative(start, context.dp(8), context.dp(8), context.dp(8))
    }

    fun v12Flat(icon: V12Icon?) {
        val colors = palette ?: return
        background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(colors.page),
            android.graphics.drawable.ColorDrawable(colors.border),
        )).apply {
            setLayerHeight(1, maxOf(1, context.dp(1)))
            setLayerGravity(1, Gravity.BOTTOM)
        }
        setPadding(0, 0, 0, 0)
        primary.background = context.v12RowPress(colors, icon)
        val start = context.dp(16) + if (icon == null) 0 else context.dp(V12Library.TILE + 12)
        primary.setPaddingRelative(start, context.dp(8), context.dp(8), context.dp(8))
    }

    // The primary area keeps its native click and exposes the same swipe operation to TalkBack.
    @SuppressLint("ClickableViewAccessibility")
    fun bind(row: LibraryRow.Item) {
        item = row
        val summary = listOfNotNull(row.title, row.details.takeIf { it.isNotBlank() }, row.state, row.trailingText.takeIf { palette != null }).joinToString("\n")
        primary.visibility = if (row.checked == null) VISIBLE else GONE
        tick.visibility = if (row.checked == null) GONE else VISIBLE
        tick.text = summary
        tick.isChecked = row.checked == true
        title.text = row.title
        details.text = row.details
        details.visibility = if (row.details.isEmpty()) GONE else VISIBLE
        state.text = row.state
        state.visibility = if (row.state == null) GONE else VISIBLE
        primary.translationX = 0f
        primary.contentDescription = summary
        primary.setOnClickListener(row.open?.let { open -> OnClickListener { open() } })
        primary.isClickable = row.open != null
        primary.setOnLongClickListener(row.longPress?.let { press -> OnLongClickListener { press(); true } })
        primary.isLongClickable = row.longPress != null
        primary.isFocusable = row.open != null || row.longPress != null
        primary.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        primary.setOnTouchListener(swipe.takeIf { row.swipe != null })
        progress.visibility = if (row.showProgress) VISIBLE else GONE
        if (row.showProgress) {
            if (palette != null && inlineActions) {
                progress.progressTintList = android.content.res.ColorStateList.valueOf(
                    if (row.quickActions.any { it.label == context.getString(R.string.library_resume) }) palette.muted else palette.accent
                )
                progress.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.hairline)
                progress.indeterminateTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            }
            progress.isIndeterminate = row.progress == null
            row.progress?.let { progress.progress = it }
        }
        trailing.text = row.trailingText
        trailing.visibility = if (palette != null && row.trailingText != null) VISIBLE else GONE
        reader.text = row.readerAction?.label
        reader.visibility = if (inlineActions && row.readerAction != null) VISIBLE else GONE
        reader.isEnabled = row.readerAction?.enabled == true
        menu.contentDescription = context.getString(R.string.library_row_options, row.title)
        menu.visibility = if (row.actions.isEmpty()) GONE else VISIBLE
        quickActions.visibility = if (row.quickActions.isEmpty()) GONE else VISIBLE
        quickButtons.forEachIndexed { index, button ->
            val action = row.quickActions.getOrNull(index)
            button.visibility = if (action == null) GONE else VISIBLE
            button.text = action?.label
            button.isEnabled = action?.enabled == true
            if (!line && inlineActions && palette != null) {
                val glyph = when (action?.label) {
                    context.getString(R.string.library_pause) -> V12Icon.PAUSE
                    context.getString(android.R.string.cancel) -> V12Icon.CLOSE
                    else -> null
                }
                button.contentDescription = action?.label
                button.text = if (glyph == null) action?.label else ""
                button.v12Button(palette, if (glyph == null) V12ButtonKind.OUTLINED else V12ButtonKind.QUIET)
                val drawable = glyph?.let { V12IconDrawable(context, it, palette.muted, context.dp(22)).apply {
                    setBounds(0, 0, intrinsicWidth, intrinsicHeight)
                } }
                button.setCompoundDrawablesRelative(drawable, null, null, null)
                if (glyph != null) {
                    button.setPadding(0, 0, 0, 0)
                    button.layoutParams = LayoutParams(context.dp(48), WRAP_CONTENT)
                } else {
                    button.layoutParams = LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                }
            }
        }
    }
}

private class RowSwipe(context: Context, private val activated: () -> Unit) : View.OnTouchListener {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val threshold = context.dp(64)
    private var startX = 0f
    private var startY = 0f
    private var swiping = false

    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.rawX
                startY = event.rawY
                swiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - startX
                if (!swiping && abs(dx) > slop && abs(dx) > abs(event.rawY - startY) * 1.5f) {
                    swiping = true
                    view.cancelLongPress()
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                if (swiping) {
                    view.translationX = dx.coerceIn(-threshold.toFloat(), threshold.toFloat())
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (swiping) {
                swiping = false
                view.translationX = 0f
                view.isPressed = false
                view.parent.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP && abs(event.rawX - startX) >= threshold) activated()
                return true
            }
        }
        return false
    }
}

internal fun libraryHost(address: String): String = runCatching { URI(address).host }.getOrNull() ?: address

internal fun Context.libraryTime(timestamp: Long): String = DateFormat.getTimeFormat(this).format(Date(timestamp))

internal fun Context.libraryDate(timestamp: Long): String = DateFormat.getMediumDateFormat(this).format(Date(timestamp))

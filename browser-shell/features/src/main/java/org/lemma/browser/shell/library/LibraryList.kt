// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.library

import android.annotation.SuppressLint
import android.app.Activity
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
import java.net.URI
import java.util.Date
import kotlin.math.abs

internal sealed interface LibraryRow {
    data class Heading(val label: CharSequence) : LibraryRow
    data class Message(val label: CharSequence) : LibraryRow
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
    ) : LibraryRow
}

internal abstract class LibraryListScreen(activity: Activity, title: Int, searchHint: Int) :
    LibraryScreen(activity, title, searchHint) {
    private val rows = LibraryAdapter(ui) { showActions(it) }
    private val list = ListView(ui).apply {
        adapter = rows
        divider = null
        itemsCanFocus = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    }

    init { body.addView(list, ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }

    protected fun display(rows: List<LibraryRow>, emptyLabel: Int, scrollToTop: Boolean = false) {
        this.rows.submit(rows.ifEmpty { listOf(LibraryRow.Message(ui.getString(emptyLabel))) })
        if (scrollToTop) list.setSelection(0)
    }
}

private class LibraryAdapter(
    private val context: Context,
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
    override fun isEnabled(position: Int) = rows[position] is LibraryRow.Item
    override fun getViewTypeCount() = 3
    override fun getItemViewType(position: Int) = when (rows[position]) {
        is LibraryRow.Heading -> 0
        is LibraryRow.Message -> 1
        is LibraryRow.Item -> 2
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = when (val row = rows[position]) {
        is LibraryRow.Heading -> (convertView as? TextView ?: context.libraryText(14f, secondary = true).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPaddingRelative(context.dp(16), context.dp(16), context.dp(16), context.dp(8))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
        }).apply { text = row.label }
        is LibraryRow.Message -> (convertView as? TextView ?: context.libraryText(16f, secondary = true).apply {
            setPaddingRelative(context.dp(16), context.dp(24), context.dp(16), context.dp(16))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }).apply { text = row.label }
        is LibraryRow.Item -> (convertView as? LibraryRowView ?: LibraryRowView(context, menu)).apply { bind(row) }
    }
}

private class LibraryRowView(context: Context, showActions: (List<LibraryAction>) -> Unit) : LinearLayout(context) {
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
    private val menu = context.libraryIcon(R.drawable.library_more, "") { item?.actions?.let(showActions) }
    private val quickActions = LinearLayout(context).apply { setPaddingRelative(context.dp(8), 0, context.dp(8), 0) }
    private val quickButtons = List(2) { index ->
        context.libraryButton("") { item?.quickActions?.getOrNull(index)?.run?.invoke() }
    }
    private val swipe = RowSwipe(context) { item?.swipe?.run() }

    init {
        orientation = VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(primary, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(tick, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(menu)
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        quickButtons.forEach { quickActions.addView(it, LayoutParams(0, WRAP_CONTENT, 1f)) }
        addView(quickActions, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(context.libraryDivider())
    }

    // The primary area keeps its native click and exposes the same swipe operation to TalkBack.
    @SuppressLint("ClickableViewAccessibility")
    fun bind(row: LibraryRow.Item) {
        item = row
        val summary = listOfNotNull(row.title, row.details.takeIf { it.isNotBlank() }, row.state).joinToString("\n")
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
            progress.isIndeterminate = row.progress == null
            row.progress?.let { progress.progress = it }
        }
        menu.contentDescription = context.getString(R.string.library_row_options, row.title)
        menu.visibility = if (row.actions.isEmpty()) GONE else VISIBLE
        quickActions.visibility = if (row.quickActions.isEmpty()) GONE else VISIBLE
        quickButtons.forEachIndexed { index, button ->
            val action = row.quickActions.getOrNull(index)
            button.visibility = if (action == null) GONE else VISIBLE
            button.text = action?.label
            button.isEnabled = action?.enabled == true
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

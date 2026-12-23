// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.mini

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.V12SheetHead
import org.lemma.browser.shell.chrome.v12SheetWindow
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs

internal data class MiniMenuItem(
    val label: CharSequence,
    val checked: Boolean? = null,
    val icon: V12Icon? = null,
    val action: () -> Unit,
) {
    var key: Int? = null
    var enabled = true
    var segments: List<MiniMenuItem> = emptyList()
    var symbol: MiniSymbol? = null
    var accessibilityLabel: CharSequence? = null
}

/** A35 · the host's rows as menu items, in the host's order; a disabled row stays visible and greyed. */
internal fun miniHostItems(rows: List<MiniHostRow>): List<MiniMenuItem> = rows.map { row ->
    MiniMenuItem(row.label, action = row.run).apply { enabled = row.enabled }
}

/** A35 · reports the kit menu opening once and closing once, however it closes. */
internal class MiniMenuShownReport(private val onShown: (Boolean) -> Unit) {
    private var open = false
    fun opened() { if (!open) { open = true; onShown(true) } }
    fun closed() { if (open) { open = false; onShown(false) } }
}

/** One opening of the main menu. Its action list and its window use the same look. */
internal class MiniMainMenu(val v12: Boolean, val hostItems: List<MiniMenuItem>, onShown: (Boolean) -> Unit) {
    val report = MiniMenuShownReport(onShown)
    var title: CharSequence? = null
    var otherPages: Int? = null
}

/** A35 · a tap on a host row: the menu is reported closed first, then the row runs (only when usable and enabled). */
internal fun chooseHostItem(item: MiniMenuItem, report: MiniMenuShownReport, canUse: () -> Boolean) {
    report.closed()
    if (canUse() && item.enabled) item.action()
}

internal data class MiniAccessibilityAction(val id: Int, val label: Int, val run: () -> Unit)

internal fun View.miniAccessibilityActions(actions: () -> List<MiniAccessibilityAction>) {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            for (action in actions()) {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(action.id, context.getString(action.label)))
            }
        }

        override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean {
            actions().firstOrNull { it.id == action }?.let {
                it.run()
                return true
            }
            return super.performAccessibilityAction(host, action, arguments)
        }
    }
}

/** An activity-owned popover clipped to its window. */
internal class MiniMenus(private val context: Context, private val colors: MiniColors) {
    private var popup: PopupWindow? = null
    private var sheet: Dialog? = null

    fun show(anchor: View, width: Int, items: List<MiniMenuItem>, reducedMotion: Boolean, canUse: () -> Boolean,
        mainMenu: MiniMainMenu? = null) {
        dismiss()
        if (items.isEmpty() || !anchor.isAttachedToWindow || !canUse()) return
        val activity = context as? Activity
        if (colors.line && activity != null) {
            showLine(activity, anchor, items, canUse, mainMenu)
            return
        }
        if (mainMenu?.v12 == true && activity != null) {
            val palette = V12Tokens.palette(activity)
            val secure = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            val dialog = Dialog(activity)
            dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            val content = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, context.miniPx(8))
            }
            val head = V12SheetHead(activity, palette, activity.getString(R.string.mini_browser),
                activity.getString(R.string.b43_close), grabber = false, onClose = dialog::dismiss)
            // m05: inset panel, no grabber or divider below its title.
            head.getChildAt(1).visibility = View.GONE
            head.close.layoutParams = head.close.layoutParams.apply {
                this.width = context.miniPx(48)
                this.height = context.miniPx(48)
            }
            val maxScroll = (activity.resources.displayMetrics.heightPixels * 55 / 100 -
                context.miniPx(V12Sheet.HEAD)).coerceAtLeast(context.miniPx(48))
            val scroll = object : ScrollView(activity) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) maxScroll
                        else minOf(maxScroll, MeasureSpec.getSize(heightMeasureSpec))
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
                }
            }.apply { addView(content) }
            dialog.setContentView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                background = context.miniBackground(palette.surface, 12, palette.border)
                clipToOutline = true
                addView(head)
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT))
            })
            for (item in items) {
                val view = if (item.segments.isEmpty()) row(item, mainMenu.v12) {
                    dialog.dismiss()
                    if (canUse() && item.enabled) item.action()
                } else segment(item.segments) { choice ->
                    dialog.dismiss()
                    if (canUse()) choice.action()
                }
                content.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (item.segments.isNotEmpty()) {
                        marginStart = context.miniPx(12)
                        marginEnd = context.miniPx(12)
                        topMargin = context.miniPx(4)
                        bottomMargin = context.miniPx(4)
                    }
                })
            }
            content.addHostRows(mainMenu, palette.border, dialog::dismiss, canUse)
            dialog.v12SheetWindow(activity, V12Sheet.wide(activity), secure)
            dialog.setCanceledOnTouchOutside(true)
            if (reducedMotion) dialog.window?.setWindowAnimations(0)
            sheet = dialog
            dialog.setOnDismissListener {
                if (sheet === dialog) sheet = null
                mainMenu.report.closed()
            }
            dialog.show()
            mainMenu.report.opened()
            dialog.window?.apply {
                val wide = V12Sheet.wide(activity)
                val available = activity.window.decorView.width.takeIf { it > 0 }
                    ?: activity.resources.displayMetrics.widthPixels
                val panelWidth = minOf(context.miniPx(if (wide) V12Sheet.MENU_WIDTH else 348),
                    (available - context.miniPx(if (wide) 32 else 42)).coerceAtLeast(1))
                setGravity(Gravity.BOTTOM or Gravity.END)
                attributes = attributes.apply {
                    x = context.miniPx(if (wide) 16 else 12)
                    y = 0
                }
                setLayout(panelWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            return
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.miniPx(4), 0, context.miniPx(4))
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(list)
        }
        val window = PopupWindow(scroll, width, LinearLayout.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setBackgroundDrawable(context.miniBackground(colors.surface, 12, colors.border))
            elevation = context.miniPx(8).toFloat()
            if (reducedMotion) animationStyle = 0
        }
        val v12 = mainMenu?.v12 ?: BrowserChromePreferences(context).v12Look
        for (item in items) {
            list.addView(row(item, v12) {
                window.dismiss()
                if (canUse()) item.action()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        if (mainMenu != null) list.addHostRows(mainMenu, colors.border, window::dismiss, canUse)
        popup = window
        window.setOnDismissListener {
            if (popup === window) popup = null
            mainMenu?.report?.closed()
        }
        window.showAsDropDown(anchor, 0, 0, Gravity.END)
        mainMenu?.report?.opened()
    }

    private fun showLine(activity: Activity, anchor: View, items: List<MiniMenuItem>, canUse: () -> Boolean,
                         main: MiniMainMenu?) {
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val dialog = LineSheet(activity, main?.title?.takeIf { it.isNotBlank() }
            ?: activity.getString(R.string.mini_browser), column, opener = anchor)
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        var chosen = false
        fun choose(item: MiniMenuItem) {
            if (chosen || !item.enabled || !dialog.acceptingInput) return
            chosen = true
            dialog.dismissImmediately()
            main?.report?.closed()
            if (canUse()) item.action()
        }
        fun label(item: MiniMenuItem): CharSequence = when (item.key) {
            R.string.reload_page -> activity.getString(R.string.line_menu_reload)
            R.string.find_in_page -> activity.getString(R.string.line_mini_find)
            R.string.share_page -> activity.getString(R.string.line_menu_share_page)
            R.string.mini_dock, R.string.mini_dock_to_bottom, R.string.mini_dock_to_side -> activity.getString(R.string.line_mini_dock)
            R.string.mini_float -> activity.getString(R.string.line_mini_float)
            R.string.mini_full_browser -> activity.getString(R.string.mini_full_screen)
            R.string.mini_minimise, R.string.mini_minimise_to_bubble -> activity.getString(R.string.line_mini_beside)
            else -> item.label
        }
        fun sign(item: MiniMenuItem): Int = when (item.key) {
            R.string.reload_page -> Signs.drawable.line_icon_reload
            R.string.find_in_page -> Signs.drawable.line_icon_search
            R.string.share_page -> Signs.drawable.line_icon_share
            R.string.mini_full_browser -> Signs.drawable.line_icon_expand
            R.string.mini_dock, R.string.mini_dock_to_bottom, R.string.mini_dock_to_side, R.string.mini_float -> Signs.drawable.line_icon_split
            R.string.mini_minimise, R.string.mini_minimise_to_bubble -> Signs.drawable.line_icon_down2
            R.string.line_mini_keep -> Signs.drawable.line_icon_phone
            R.string.line_mini_another -> Signs.drawable.line_icon_swap
            R.string.mini_close -> Signs.drawable.line_icon_close
            R.string.mini_back -> Signs.drawable.line_icon_back
            else -> Signs.drawable.line_icon_more
        }
        val tiles = if (main == null) emptyList() else listOfNotNull(
            items.firstOrNull { it.key == R.string.reload_page },
            items.firstOrNull { it.key == R.string.find_in_page },
            items.firstOrNull { it.key == R.string.share_page },
            items.firstOrNull { it.key in setOf(R.string.mini_dock, R.string.mini_dock_to_bottom, R.string.mini_dock_to_side, R.string.mini_float) },
        )
        tiles.chunked(if (activity.lineLarge) 2 else 4).forEach { group ->
            val row = LinearLayout(activity).apply { isBaselineAligned = false }
            group.forEachIndexed { index, item ->
                row.addView(LineButtons.tile(activity, label(item), sign(item)) { choose(item) }.apply {
                    isEnabled = item.enabled
                    alpha = if (item.enabled) 1f else .45f
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (index != group.lastIndex) marginEnd = activity.lineDp(8)
                })
            }
            column.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = activity.lineDp(8)
            })
        }
        val remaining = items.filter { it !in tiles }
        val preferred = listOf(R.string.mini_full_browser, R.string.line_mini_another,
            R.string.mini_minimise_to_bubble, R.string.mini_minimise, R.string.line_mini_keep)
        val first = preferred.mapNotNull { key -> remaining.firstOrNull { it.key == key } }
        val rows = (first + remaining.filter { it !in first } + main?.hostItems.orEmpty()).map { item ->
            val words = label(item)
            val tail = item.checked?.let { checked -> LineButtons.toggle(activity, words, checked) { choose(item) } }
                ?: main?.otherPages?.takeIf { item.key == R.string.line_mini_another }?.let {
                    activity.lineWords(it.toString(), LineTypes.second, LineWords.quiet)
                }
            tail?.isEnabled = item.enabled
            LineRows.row(activity, words,
                detail = if (item.key == R.string.line_mini_keep) activity.getString(R.string.line_mini_keep_note) else null,
                icon = sign(item), end = tail) { choose(item) }.apply {
                isEnabled = item.enabled
                alpha = if (item.enabled) 1f else .45f
            }
        }.toMutableList<View>()
        if (main != null) rows += LineRows.row(activity, activity.getString(R.string.line_mini_private),
            activity.getString(R.string.line_mini_private_note), Signs.drawable.line_icon_eyeoff,
            fill = LineFill.violetPale)
        column.addView(LineRows.list(activity, rows))
        sheet = dialog
        dialog.setOnDismissListener {
            if (sheet === dialog) sheet = null
            main?.report?.closed()
        }
        dialog.show()
        main?.report?.opened()
    }

    private fun LinearLayout.addHostRows(menu: MiniMainMenu, border: Int, dismiss: () -> Unit, canUse: () -> Boolean) {
        if (menu.hostItems.isEmpty()) return
        addView(View(context).apply {
            setBackgroundColor(border)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1.coerceAtLeast(context.miniPx(1) / 2)).apply {
            topMargin = context.miniPx(4)
            bottomMargin = context.miniPx(4)
        })
        for (item in menu.hostItems) {
            addView(row(item, menu.v12) {
                dismiss()
                chooseHostItem(item, menu.report, canUse)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun segment(items: List<MiniMenuItem>, choose: (MiniMenuItem) -> Unit): RadioGroup {
        val palette = V12Tokens.palette(context)
        return RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            background = context.miniBackground(palette.sunken, 8)
            for (item in items) {
                addView(RadioButton(context).apply {
                    id = View.generateViewId()
                    buttonDrawable = null
                    text = item.label
                    contentDescription = item.accessibilityLabel
                    gravity = Gravity.CENTER
                    minimumHeight = context.miniPx(48)
                    setPadding(0, 0, 0, 0)
                    v12Text(if (item.checked == true) palette.accentInk else palette.text, 15f)
                    background = colors.ripple(context,
                        if (item.checked == true) palette.accentSoft else Color.TRANSPARENT, 8)
                    isChecked = item.checked == true
                    setOnClickListener { choose(item) }
                }, RadioGroup.LayoutParams(0, context.miniPx(48), 1f))
            }
        }
    }

    private fun row(item: MiniMenuItem, v12: Boolean, run: () -> Unit): TextView {
        val checked = item.checked
        val view = if (checked == null) TextView(context) else CheckedTextView(context).apply {
            val mark = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.listChoiceIndicatorMultiple, mark, true)) {
                setCheckMarkDrawable(mark.resourceId)
            }
            isChecked = checked
        }
        return view.apply {
            text = item.label
            setTextColor(if (item.enabled) colors.ink else colors.secondary)
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.miniPx(48)
            setPadding(context.miniPx(16), context.miniPx(4), context.miniPx(16), context.miniPx(4))
            background = colors.ripple(context, Color.TRANSPARENT, 0)
            if (v12) {
                val palette = V12Tokens.palette(context)
                v12Text(if (item.enabled) palette.text else palette.tertiary, 15f)
                background = v12RowBackground(palette)
                val ink = if (item.enabled) palette.text else palette.tertiary
                val drawable = item.symbol?.let { MiniIcon(context, it, ink) }
                    ?: item.icon?.let { context.getDrawable(it.resource)?.mutate()?.apply { setTint(ink) } }
                drawable?.let {
                    it.setBounds(0, 0, context.miniPx(22), context.miniPx(22))
                    setCompoundDrawablesRelative(it, null, null, null)
                    compoundDrawablePadding = context.miniPx(12)
                }
                contentDescription = item.accessibilityLabel
            }
            isEnabled = item.enabled
            isFocusable = true
            setOnClickListener { if (item.enabled) run() }
        }
    }

    fun dismiss() {
        val shown = popup
        popup = null
        shown?.dismiss()
        val dialog = sheet
        sheet = null
        if (dialog is LineSheet) dialog.dismissImmediately() else dialog?.dismiss()
    }
}

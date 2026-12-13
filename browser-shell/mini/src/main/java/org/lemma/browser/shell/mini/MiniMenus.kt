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
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

internal data class MiniMenuItem(
    val label: CharSequence,
    val checked: Boolean? = null,
    val icon: V12Icon? = null,
    val action: () -> Unit,
)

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
        mainMenu: Boolean = false) {
        dismiss()
        if (items.isEmpty() || !anchor.isAttachedToWindow || !canUse()) return
        val activity = context as? Activity
        if (mainMenu && activity != null && BrowserChromePreferences(activity).v12Look) {
            val palette = V12Tokens.palette(activity)
            val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            val secure = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            val dialog = v12SheetDialog(activity, palette, activity.getString(R.string.mini_browser),
                activity.getString(R.string.b43_close), content, secure = secure, panel = V12Sheet.MENU_WIDTH)
            for (item in items) content.addView(row(item) {
                dialog.dismiss()
                if (canUse()) item.action()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (reducedMotion) dialog.window?.setWindowAnimations(0)
            sheet = dialog
            dialog.setOnDismissListener { if (sheet === dialog) sheet = null }
            dialog.show()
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
        for (item in items) {
            list.addView(row(item) {
                window.dismiss()
                if (canUse()) item.action()
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        popup = window
        window.setOnDismissListener { if (popup === window) popup = null }
        window.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun row(item: MiniMenuItem, run: () -> Unit): TextView {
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
            setTextColor(colors.ink)
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.miniPx(48)
            setPadding(context.miniPx(16), context.miniPx(4), context.miniPx(16), context.miniPx(4))
            background = colors.ripple(context, Color.TRANSPARENT, 0)
            if (BrowserChromePreferences(context).v12Look) {
                val palette = V12Tokens.palette(context)
                v12Text(palette.text, 15f)
                background = v12RowBackground(palette)
                item.icon?.let { icon ->
                    val drawable = context.getDrawable(icon.resource)?.mutate()
                    drawable?.setTint(palette.text)
                    drawable?.setBounds(0, 0, context.miniPx(22), context.miniPx(22))
                    setCompoundDrawablesRelative(drawable, null, null, null)
                    compoundDrawablePadding = context.miniPx(12)
                }
            }
            isFocusable = true
            setOnClickListener { run() }
        }
    }

    fun dismiss() {
        val shown = popup
        popup = null
        shown?.dismiss()
        val dialog = sheet
        sheet = null
        dialog?.dismiss()
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.ContextThemeWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.CompoundButton
import android.widget.DatePicker
import android.widget.EditText
import android.widget.NumberPicker
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TimePicker
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/**
 * B46: the browser's page and confirmation dialogs (alert, confirm, prompt, permission, download, history, shortcut and
 * settings editors) drawn as v12: a 20 dp card in the surface token with the border line, the title in the text ink,
 * the message muted, filled / outlined / quiet 48 dp frame buttons and v12 fields. With `v12Look` off the builder is the
 * platform's, unchanged. Titles, messages, button order, ids and listeners are the platform dialog's own.
 */
internal class V12AlertBuilder(context: Context) : AlertDialog.Builder(context, themeFor(context)) {
    private val v12 = v12DialogsOn(context)

    override fun create(): AlertDialog = super.create().also { if (v12) it.v12Skin() }

    private companion object {
        fun themeFor(context: Context): Int =
            if (!v12DialogsOn(context)) 0
            else R.style.B46V12Alert
    }
}

internal fun v12DialogsOn(context: Context): Boolean = BrowserChromePreferences(context).v12Look

/** Custom native controls must also be constructed with the v12 dialog theme, not the activity's default accent. */
internal fun v12DialogContext(context: Context): Context =
    if (v12DialogsOn(context)) ContextThemeWrapper(context, R.style.B46V12Alert) else context

internal fun AlertDialog.v12Skin() {
    val context = context
    val palette = V12Tokens.palette(context)
    val card = GradientDrawable().apply {
        setColor(palette.surface)
        cornerRadius = context.v12Px(V12Sheet.DIALOG_CORNER).toFloat()
        setStroke(context.v12Px(1), palette.border)
    }
    window?.apply {
        setBackgroundDrawable(InsetDrawable(card, context.v12Px(8)))
        addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        setDimAmount(V12Sheet.dim(V12Sheet.night(context)))
    }
    val decor = window?.decorView ?: return
    decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            v.removeOnAttachStateChangeListener(this)
            restyle(palette)
        }

        override fun onViewDetachedFromWindow(v: View) = Unit
    })
}

private fun AlertDialog.restyle(palette: V12Palette) {
    val context = context
    val title = findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))
    title?.v12Text(palette.text, 18f, 600)
    findViewById<TextView>(android.R.id.message)?.v12Text(palette.muted, 15f, 400)
    getButton(AlertDialog.BUTTON_POSITIVE)?.v12RoundedButton(palette, V12ButtonKind.PRIMARY)
    getButton(AlertDialog.BUTTON_NEGATIVE)?.v12RoundedButton(palette, V12ButtonKind.OUTLINED)
    getButton(AlertDialog.BUTTON_NEUTRAL)?.v12RoundedButton(palette, V12ButtonKind.QUIET)
    findViewById<View>(android.R.id.content)?.let { tint(it, palette) }
}

private fun tint(view: View, palette: V12Palette) {
    val context = view.context
    when (view) {
        // Leave the platform-drawn picker internals alone: changing their nested editor padding breaks wheel layout.
        is NumberPicker, is TimePicker, is DatePicker -> return
        is Switch -> view.v12Switch(palette)
        is CompoundButton -> {
            view.v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
            view.buttonTintList = v12ChoiceTint(palette)
            view.minimumHeight = maxOf(view.minimumHeight, context.v12Px(V12Sheet.ROW))
        }
        is CheckedTextView -> {
            view.v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
            view.checkMarkTintList = v12ChoiceTint(palette)
            view.minimumHeight = maxOf(view.minimumHeight, context.v12Px(V12Sheet.ROW))
        }
        is Button -> Unit
        is SeekBar -> {
            view.progressTintList = ColorStateList.valueOf(palette.accent)
            view.progressBackgroundTintList = ColorStateList.valueOf(palette.border)
            view.thumbTintList = ColorStateList.valueOf(palette.accent)
        }
        is EditText -> {
            view.setTextColor(palette.text)
            view.setHintTextColor(palette.tertiary)
            view.background = GradientDrawable().apply {
                setColor(palette.sunken)
                cornerRadius = context.v12Px(12).toFloat()
                setStroke(context.v12Px(1), palette.border)
            }
            view.setPadding(context.v12Px(14), context.v12Px(10), context.v12Px(14), context.v12Px(10))
            view.minimumHeight = maxOf(view.minimumHeight, context.v12Px(V12Sheet.BUTTON))
        }
        is TextView -> if (view.labelFor != View.NO_ID) view.v12Text(palette.muted, V12Sheet.ROW_DETAIL_SP)
        else -> Unit
    }
    if (view is ViewGroup) for (i in 0 until view.childCount) tint(view.getChildAt(i), palette)
}

private fun v12ChoiceTint(palette: V12Palette): ColorStateList = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf()),
    intArrayOf(palette.tertiary, palette.accent, palette.muted),
)

/** B46: the context a popup menu is built on: the v12 popup theme with `v12Look` on, the caller's own otherwise. */
internal fun v12PopupContext(context: Context): Context =
    if (v12DialogsOn(context)) android.view.ContextThemeWrapper(context, R.style.B46V12Popup) else context

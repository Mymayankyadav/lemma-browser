// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import org.lemma.browser.shell.chrome.V12AlertBuilder
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12ButtonKind
import org.lemma.browser.shell.chrome.V12Palette
import org.lemma.browser.shell.chrome.V12Sheet
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Button
import org.lemma.browser.shell.chrome.v12Px
import org.lemma.browser.shell.chrome.v12RowBackground
import org.lemma.browser.shell.chrome.v12SheetDialog
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.roundToInt

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

/** B43 VP03: the page tools draw the v12 look while it is on; each tool reads it when it opens. */
internal fun Context.toolV12(): Boolean = BrowserChromePreferences(this).v12Look

internal fun Context.toolButton(label: Int, action: () -> Unit) = Button(this).apply {
    setText(label)
    isAllCaps = false
    minHeight = dp(48)
    minWidth = dp(48)
    setOnClickListener { action() }
    if (toolV12()) v12ToolRow(V12Tokens.palette(context))
}

/** B43: a tool's choice as a v12 row: 48 high, the 16 inset, 15 sp in the text ink, the row press ink. */
internal fun TextView.v12ToolRow(palette: V12Palette) {
    background = v12RowBackground(palette)
    stateListAnimator = null
    elevation = 0f
    v12Text(palette.text, V12Sheet.ROW_TITLE_SP)
    setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(palette.tertiary, palette.text)))
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    minHeight = context.v12Px(V12Sheet.ROW)
    minimumHeight = context.v12Px(V12Sheet.ROW)
    setPaddingRelative(context.v12Px(V12Sheet.INSET), 0, context.v12Px(V12Sheet.INSET), 0)
}

internal fun Context.toolColumn() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val padding = dp(12)
    if (toolV12()) setPadding(0, dp(4), 0, dp(8)) else setPadding(padding, padding, padding, padding)
}

/** A tool's choices: the platform dialog, or with the v12 look the v12 sheet (its head's Close replaces Cancel). */
internal fun Activity.toolDialog(privateMode: Boolean, title: Int, actions: LinearLayout): Dialog =
    if (toolV12()) {
        v12SheetDialog(this, V12Tokens.palette(this), getString(title), getString(R.string.b43_close), actions, privateMode)
    } else V12AlertBuilder(this).setTitle(title)
        .setView(ScrollView(this).apply { addView(actions) })
        .setNegativeButton(android.R.string.cancel, null)
        .create().apply {
            if (privateMode) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

internal fun Activity.toolScreen(privateMode: Boolean, content: View): Dialog =
    Dialog(this, if (toolV12() && V12Sheet.night(this)) android.R.style.Theme_Material_NoActionBar
        else android.R.style.Theme_Material_Light_NoActionBar).apply {
        if (toolV12()) content.setBackgroundColor(V12Tokens.palette(this@toolScreen).page)
        if (privateMode) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            content.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        setContentView(content)
        window?.setLayout(MATCH_PARENT, MATCH_PARENT)
        content.requestApplyInsets()
    }

internal fun pageQrBitmap(url: String): Bitmap? {
    val matrix = runCatching { pageQr(url) }.getOrNull() ?: return null
    val pixels = IntArray(matrix.width * matrix.height) { index ->
        if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

internal fun Activity.qrScreen(privateMode: Boolean, url: String): Dialog? {
    val bitmap = pageQrBitmap(url) ?: return null
    val v12 = toolV12()
    val palette = V12Tokens.palette(this)
    val heading = TextView(this).apply {
        setText(R.string.page_qr)
        textSize = 22f
        gravity = Gravity.CENTER
        if (v12) v12Text(palette.text, V12Sheet.TITLE_SP, 600)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }
    val image = ImageView(this).apply {
        contentDescription = getString(R.string.page_qr_image)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageDrawable(BitmapDrawable(resources, bitmap).apply { isFilterBitmap = false })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    val column = toolColumn().apply {
        addView(heading)
        addView(image, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    val dialog = toolScreen(privateMode, LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(column, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    })
    column.addView(toolButton(R.string.page_close_qr, dialog::dismiss).apply {
        if (v12) v12Button(palette, V12ButtonKind.OUTLINED)
    }, MATCH_PARENT, WRAP_CONTENT)
    return dialog
}

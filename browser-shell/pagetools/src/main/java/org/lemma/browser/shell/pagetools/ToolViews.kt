// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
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
import kotlin.math.roundToInt

internal fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal fun Context.toolButton(label: Int, action: () -> Unit) = Button(this).apply {
    setText(label)
    isAllCaps = false
    minHeight = dp(48)
    minWidth = dp(48)
    setOnClickListener { action() }
}

internal fun Context.toolColumn() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    val padding = dp(12)
    setPadding(padding, padding, padding, padding)
}

internal fun Activity.toolDialog(privateMode: Boolean, title: Int, actions: LinearLayout): AlertDialog =
    AlertDialog.Builder(this).setTitle(title)
        .setView(ScrollView(this).apply { addView(actions) })
        .setNegativeButton(android.R.string.cancel, null)
        .create().apply {
            if (privateMode) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

internal fun Activity.toolScreen(privateMode: Boolean, content: View): Dialog =
    Dialog(this, android.R.style.Theme_Material_Light_NoActionBar).apply {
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

internal fun Activity.qrScreen(privateMode: Boolean, url: String): Dialog? {
    val matrix = runCatching { pageQr(url) }.getOrNull() ?: return null
    val pixels = IntArray(matrix.width * matrix.height) { index ->
        if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
    }
    val bitmap = Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
    val heading = TextView(this).apply {
        setText(R.string.page_qr)
        textSize = 22f
        gravity = Gravity.CENTER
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
    column.addView(toolButton(R.string.page_close_qr, dialog::dismiss), MATCH_PARENT, WRAP_CONTENT)
    return dialog
}

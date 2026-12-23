// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import org.lemma.browser.approvals.look.LineNote
import org.lemma.browser.approvals.look.lineHost
import org.lemma.browser.shell.library.OverlayNotes
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.shell.R
import kotlin.math.roundToInt

/** One pending undo action within a native browser surface. */
internal class BrowserUndoSnackbar(private val activity: Activity) {
    private class Entry(val view: View, val onDismiss: () -> Unit) {
        lateinit var timeout: Runnable
    }

    private val handler = Handler(Looper.getMainLooper())
    private var current: Entry? = null

    fun show(
        anchor: FrameLayout,
        colors: LemmaColors,
        message: CharSequence,
        onUndo: (() -> Unit)? = null,
        onDismiss: () -> Unit = {},
    ) {
        dismiss()
        val line = BrowserChromePreferences(activity).lineLook
        val row = if (line) LineNote(activity) else LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(8), dp(4))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(colors.surfaceOverlay.toInt())
                setStroke(dp(1), colors.borderSubtle.toInt())
                cornerRadius = dp(12).toFloat()
            }
        }
        if (!line) row.addView(TextView(activity).apply {
            text = message
            textSize = 14f
            setTextColor(colors.textPrimary.toInt())
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val entry = Entry(row, onDismiss)
        current = entry
        if (row is LineNote) {
            val label = onUndo?.let { activity.getText(R.string.browser_snackbar_undo) }
            val undo: (() -> Unit)? = onUndo?.let { restore ->
                {
                    if (current === entry) {
                        remove(entry)
                        restore()
                    }
                }
            }
            val owner = anchor.lineHost()
            if (owner != null) OverlayNotes(owner, row).note(message, label, undo)
            else row.show(message, label, undo)
        } else if (onUndo != null) {
            row.addView(Button(activity).apply {
                setText(R.string.browser_snackbar_undo)
                isAllCaps = false
                minimumHeight = dp(48)
                textSize = 14f
                setTextColor(colors.linkFg.toInt())
                stateListAnimator = null
                background = RippleDrawable(ColorStateList.valueOf(colors.selectionSubtle.toInt()), null,
                    GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = dp(8).toFloat() })
                setOnClickListener {
                    if (current === entry) {
                        remove(entry)
                        onUndo()
                    }
                }
            })
        }
        val params = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
            bottomMargin = dp(16)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            row.setOnApplyWindowInsetsListener { view, insets ->
                val bottom = dp(16) + insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime()).bottom
                if (params.bottomMargin != bottom) {
                    params.bottomMargin = bottom
                    view.layoutParams = params
                }
                insets
            }
        }
        anchor.addView(row, params)
        row.requestApplyInsets()
        entry.timeout = Runnable { if (current === entry) dismiss() }
        val timeout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(
                6_000, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        } else 6_000
        handler.postDelayed(entry.timeout, timeout.toLong())
    }

    fun dismiss() {
        val entry = current ?: return
        remove(entry)
        entry.onDismiss()
    }

    private fun remove(entry: Entry) {
        current = null
        handler.removeCallbacks(entry.timeout)
        (entry.view.parent as? FrameLayout)?.removeView(entry.view)
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
}

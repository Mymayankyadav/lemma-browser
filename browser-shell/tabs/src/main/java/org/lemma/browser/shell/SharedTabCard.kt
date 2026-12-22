// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.window.SharedTabKey

/** B60: what a tile of the other window is. A title is not part of it: see [SharedTabCard.showTitle]. */
internal data class SharedTile(val key: SharedTabKey, val kind: TabProfileKind, val number: Int, val locked: Boolean)

/**
 * B60: draws a tile of the other window in this window's list, in the same shape as this window's own tiles. It has
 * no menu, no picture and no site icon. Only the three labels below ever hold a title, and it can be taken away from
 * the live view at any time.
 */
@SuppressLint("ViewConstructor")
internal class SharedTabCard(
    context: Context,
    private val style: TabSwitcherStyle,
    private val tile: SharedTile,
    title: String?,
    compact: Boolean,
    previewHeight: Int,
    open: () -> Unit,
    close: () -> Unit,
) : FrameLayout(context) {
    val key: SharedTabKey get() = tile.key
    private val private = tile.kind == TabProfileKind.PRIVATE
    private val profile = context.getString(if (private) R.string.switcher_private else R.string.switcher_personal)
    private val numbered = context.getString(
        if (private) R.string.b60_private_tile_number else R.string.b60_personal_tile_number, tile.number)
    private val heading = style.text("", 14f).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        maxLines = if (compact) 1 else 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val detail = style.text(profile, 12f, style.secondary).apply { maxLines = 1 }
    private val body = LinearLayout(context)
    private val closeButton = style.iconButton(TabSwitcherIcon.CLOSE, "") { close() }

    init {
        tag = tile.key.ref
        isSaveFromParentEnabled = false
        // Password managers and Android's text services read a whole screen when a field in it is used.
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        background = style.surface(style.card, line = style.border)
        clipToOutline = true
        minimumHeight = style.dp(48)
        body.apply {
            id = R.id.b60_shared_tab
            tag = tile.key.ref
            orientation = LinearLayout.VERTICAL
            minimumHeight = style.dp(48)
            background = style.ripple()
            isFocusable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            if (!compact) addView(cover(), LinearLayout.LayoutParams(MATCH_PARENT, previewHeight))
            addView(metadata(compact), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            setOnClickListener { open() }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            }
        }
        addView(body, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        closeButton.id = R.id.b60_shared_tab_close
        closeButton.tag = tile.key.ref
        if (!compact) closeButton.background = style.ripple(null, radius = 24)
        addView(closeButton, LayoutParams(style.dp(48), style.dp(48),
            Gravity.END or if (compact) Gravity.CENTER_VERTICAL else Gravity.BOTTOM))
        showTitle(title)
    }

    /** Null takes the title out of the text and of both spoken labels in this same call. */
    fun showTitle(title: String?) {
        val shown = title?.takeUnless { tile.locked } ?: numbered
        heading.text = shown
        detail.visibility = if (shown === numbered) View.GONE else View.VISIBLE
        body.contentDescription = listOfNotNull(shown, profile.takeUnless { shown === numbered },
            context.getString(R.string.b60_preview_hidden).takeIf { private && !tile.locked }).joinToString(", ")
        closeButton.contentDescription = context.getString(R.string.close_tab, shown)
    }

    private fun icon(color: Int, size: Int) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        setImageDrawable(style.drawIcon(if (private) TabSwitcherIcon.EYE_OFF else TabSwitcherIcon.GLOBE, color, size))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun cover() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(style.sunk)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(icon(style.secondary, 24), LinearLayout.LayoutParams(style.dp(28), style.dp(28)))
        if (private && !tile.locked) addView(TextView(context).apply {
            setText(R.string.b60_preview_hidden)
            setTextColor(style.secondary)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(style.dp(8), style.dp(4), style.dp(8), 0)
        })
    }

    private fun metadata(compact: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = style.dp(if (compact) 48 else 60)
        setPaddingRelative(style.dp(8), style.dp(5), style.dp(48), style.dp(5))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(icon(if (private) style.purple else style.secondary, 18),
            LinearLayout.LayoutParams(style.dp(22), style.dp(22)).apply { marginEnd = style.dp(7) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(detail, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }
}

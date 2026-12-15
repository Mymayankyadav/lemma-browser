// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.LemmaColors
import org.lemma.browser.shell.R
import org.lemma.browser.shell.chrome.V12Icon
import org.lemma.browser.shell.chrome.V12IconDrawable
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12Text
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import kotlin.math.roundToInt

/** The media retains its own player; v12 gives its surrounding focus bar the active browser palette. */
internal class BrowserFullscreenControls(
    context: Context,
    private val colors: LemmaColors,
    title: CharSequence?,
    onExit: () -> Unit,
    onPip: (() -> Unit)?,
    onRotate: () -> Unit,
    origin: CharSequence? = null,
) : FrameLayout(context) {
    private val v12 = BrowserChromePreferences(context).v12Look
    private val palette = V12Tokens.palette(context)
    private val topHeight = if (v12 && resources.configuration.smallestScreenWidthDp < 600) 56 else 64
    private val bottomHeight = if (v12) 56 else 64
    private var mediaLayout: Pair<View, LayoutParams>? = null
    val exit = icon(android.R.drawable.ic_menu_close_clear_cancel, R.string.browser_exit_fullscreen, onExit)
    val rotate = icon(R.drawable.browser_rotation_lock, R.string.browser_lock_rotation, onRotate).apply {
        id = R.id.browser_fullscreen_rotate_lock
    }
    val pictureInPicture: Button? = onPip?.let { action ->
        Button(context).apply {
            setText(R.string.browser_picture_in_picture)
            contentDescription = text
            isAllCaps = false
            textSize = 14f
            setTextColor(INK)
            minimumWidth = 0
            minWidth = 0
            minimumHeight = dp(48)
            minHeight = dp(48)
            backgroundTintList = null
            background = face()
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { action() }
            if (v12) {
                val glyph = V12IconDrawable(context, V12Icon.MINI, INK, dp(20))
                glyph.setBounds(0, 0, dp(20), dp(20))
                setCompoundDrawablesRelative(glyph, null, null, null)
                compoundDrawablePadding = dp(8)
                stateListAnimator = null
            }
        }
    }

    init {
        if (v12) {
            exit.setImageDrawable(V12IconDrawable(context, V12Icon.CLOSE, palette.text, dp(22)))
            exit.clearColorFilter()
            exit.background = face(android.graphics.Color.TRANSPARENT)
        }
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val inset = if (v12) (topHeight - 48) / 2 else 8
            setPadding(dp(16), dp(inset), dp(16), dp(inset))
            setBackgroundColor(if (v12) palette.page else BACKGROUND)
            if (v12) addView(exit, LinearLayout.LayoutParams(dp(48), dp(48)))
            if (v12) {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    addView(TextView(context).apply {
                        text = title
                        v12Text(palette.text, if (topHeight == 56) 15f else 17f, 650)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    if (!origin.isNullOrBlank()) addView(TextView(context).apply {
                        text = origin
                        v12Text(palette.muted, 12f)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            } else addView(TextView(context).apply {
                text = title
                setTextColor(INK)
                textSize = 16f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            if (v12) addView(View(context), LinearLayout.LayoutParams(dp(48), dp(48)))
            else addView(exit, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        val bottom = LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(BACKGROUND)
            if (v12) {
                setPadding(dp(16), 0, dp(16), 0)
                pictureInPicture?.let { addView(it, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48))) }
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            } else pictureInPicture?.let { addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(16) }) }
            addView(rotate, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, dp(topHeight), Gravity.TOP))
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, dp(bottomHeight), Gravity.BOTTOM))
        setRotationLocked(false)
    }

    fun setRotationLocked(locked: Boolean) {
        rotate.isSelected = locked
        rotate.contentDescription = context.getText(if (locked) R.string.browser_unlock_rotation else R.string.browser_lock_rotation)
        rotate.background = face(if (locked) colors.actionBg.toInt() else CONTROL)
    }

    fun attachTo(viewport: FrameLayout, media: View) {
        check(mediaLayout == null && media.parent === viewport)
        val previous = media.layoutParams as LayoutParams
        mediaLayout = media to previous
        setPictureInPicture(false)
        viewport.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun setPictureInPicture(active: Boolean) {
        mediaLayout?.let { (media, previous) ->
            media.layoutParams = LayoutParams(previous).apply {
                if (!active) {
                    topMargin += dp(topHeight)
                    bottomMargin += dp(bottomHeight)
                }
            }
        }
        visibility = if (active) GONE else VISIBLE
    }

    fun detach() {
        mediaLayout?.let { (media, previous) -> media.layoutParams = previous }
        mediaLayout = null
        (parent as? FrameLayout)?.removeView(this)
    }

    private fun icon(drawable: Int, label: Int, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(drawable)
        setColorFilter(INK)
        contentDescription = context.getText(label)
        background = face()
        setOnClickListener { action() }
    }

    private fun face(fill: Int = CONTROL) = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF),
        GradientDrawable().apply { setColor(fill); cornerRadius = dp(12).toFloat() }, null)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val BACKGROUND = 0xFF151B17.toInt()
        const val CONTROL = 0xFF303630.toInt()
        const val INK = 0xFFF9F9F5.toInt()
    }
}

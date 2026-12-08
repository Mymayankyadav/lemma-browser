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
import kotlin.math.roundToInt

/** The v8 media surround is dark in both themes; the page retains its own media controls. */
internal class BrowserFullscreenControls(
    context: Context,
    private val colors: LemmaColors,
    title: CharSequence?,
    onExit: () -> Unit,
    onPip: (() -> Unit)?,
    onRotate: () -> Unit,
) : FrameLayout(context) {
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
        }
    }

    init {
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(BACKGROUND)
            addView(TextView(context).apply {
                text = title
                setTextColor(INK)
                textSize = 16f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(exit, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        val bottom = LinearLayout(context).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(BACKGROUND)
            pictureInPicture?.let { addView(it, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(16) }) }
            addView(rotate, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, dp(64), Gravity.TOP))
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, dp(64), Gravity.BOTTOM))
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
                    topMargin += dp(64)
                    bottomMargin += dp(64)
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

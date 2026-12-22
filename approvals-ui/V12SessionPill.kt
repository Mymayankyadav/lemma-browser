// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import org.lemma.browser.core.R
import kotlin.math.roundToInt

/** Presentation supplied by the host's existing Watch runtime; never starts or authorizes Watch. */
data class WatchSessionPresentation(
    val client: String,
    val expiresAt: Long,
    val takeOver: () -> Unit,
    val stop: () -> Unit,
)

internal fun sessionPillMinutes(remainingMillis: Long): Long =
    if (remainingMillis <= 0) 0 else 1 + (remainingMillis - 1) / 60_000L

internal fun sessionPillNextUpdate(remainingMillis: Long): Long? =
    if (remainingMillis <= 0) null else (remainingMillis - 1) % 60_000L + 1

internal class V12SessionPill(context: Context, open: (V12SessionPill) -> Unit) : Button(context) {
    init {
        id = R.id.b47c_session_pill
        val target = dp(48)
        minimumHeight = target
        minHeight = target
        minimumWidth = target
        minWidth = target
        gravity = Gravity.CENTER
        isAllCaps = false
        isFocusable = true
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        textSize = LemmaTokens.Type.caption
        typeface = resources.getFont(R.font.lemma_drive_body_semibold)
        setPadding(dp(10), 0, dp(10), 0)
        setOnClickListener { open(this) }
    }

    fun applyPalette(palette: LemmaColors) {
        setTextColor(palette.textOnAction.toInt())
        background = RippleDrawable(
            ColorStateList.valueOf(palette.statePressed.toInt()),
            // The frames' pill is 42 high; the touch target around it stays 48.
            InsetDrawable(GradientDrawable().apply {
                setColor(palette.actionBg.toInt())
                cornerRadius = dp(24).toFloat()
            }, 0, dp(3), 0, dp(3)),
            null,
        )
        // Never wider than before: beside it the address needs the room.
        setPadding(dp(9), 0, dp(10), 0)
    }

    fun update(client: String, watching: Boolean, remainingMillis: Long) {
        val minutes = sessionPillMinutes(remainingMillis).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val time = if (minutes == 0) context.getString(R.string.b47c_ending)
            else context.getString(R.string.b47c_minutes, minutes)
        val caption = if (watching) context.getString(R.string.b47c_watching, time) else time
        val shown = context.getString(R.string.b47c_pill_label, caption)
        val left = resources.getQuantityString(R.plurals.b47c_minutes_left, minutes, minutes)
        val description = context.getString(
            if (watching) R.string.b47c_watching_description else R.string.b47c_driving_description,
            client, left,
        )
        if (text.toString() != shown) text = shown
        if (contentDescription != description) contentDescription = description
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}

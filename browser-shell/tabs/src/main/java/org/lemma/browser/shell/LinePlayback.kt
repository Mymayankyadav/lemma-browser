// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.core.R as Signs
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** A window-local view of an existing media session. No playback state crosses profile boundaries. */
internal class LinePlayback(
    val title: String, val host: String, val playing: () -> Boolean?, val playPause: () -> Unit,
    val seek: ((Double) -> Unit)?, val background: Boolean, val setBackground: (Boolean) -> Unit,
    val open: () -> Unit, val blockAutoplay: (() -> Unit)?,
) {
    fun sheet(activity: Activity): LineSheet = with(activity) {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sheet = LineSheet(this, getString(R.string.line_playing_now), column)
        column.addView(LineRows.row(this, title, host, icon = Signs.drawable.line_icon_sound))
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            if (lineLarge || resources.configuration.screenWidthDp < 360) orientation = LinearLayout.VERTICAL
        }
        fun seconds(label: Int, delta: Double) {
            if (seek != null) row.addView(LineButtons.button(this, getString(label), LineButtons.Style.SECOND) {
                if (playing() == null) sheet.dismiss() else seek.invoke(delta)
            })
        }
        seconds(R.string.line_back_ten, -10.0)
        val toggle = lineIconButton(getString(R.string.browser_play), Signs.drawable.line_icon_play, 24,
            LineWords.onGold, LineFill.marigold) {
            if (playing() == null) sheet.dismiss() else playPause()
        }
        row.addView(toggle, LinearLayout.LayoutParams(lineDp(52), lineDp(52)).apply {
            val inset = lineDp(8)
            setMargins(inset, inset, inset, inset)
        })
        seconds(R.string.line_forward_ten, 10.0)
        column.addView(row)
        val prefs = BrowserChromePreferences(this)
        val quiet = getString(R.string.line_quiet_study)
        if (prefs.lineLook) {
            val switch = LineButtons.toggle(this, quiet, prefs.quietWhenStudying) { value ->
                if (playing() == null || !prefs.lineLook) sheet.dismiss() else prefs.quietWhenStudying = value
            }
            column.addView(LineRows.row(this, quiet, end = switch, style = LineRows.Style.SECOND))
        }
        val label = getString(R.string.line_keep_playing)
        val mode = LineButtons.toggle(this, label, background) { value ->
            if (playing() == null) sheet.dismiss() else setBackground(value)
        }
        column.addView(LineRows.row(this, label, end = mode, style = LineRows.Style.SECOND))
        if (blockAutoplay != null) column.addView(LineRows.row(this, getString(R.string.line_no_autoplay),
            icon = Signs.drawable.line_icon_mute) {
            sheet.dismiss()
            if (playing() != null) blockAutoplay.invoke()
        })
        column.addView(LineRows.row(this, getString(R.string.line_go_page), icon = Signs.drawable.line_icon_globe) {
            sheet.dismiss()
            if (playing() != null) open()
        })
        val update = object : Runnable {
            override fun run() {
                if (!sheet.isShowing || !toggle.isAttachedToWindow) return
                val on = playing() ?: return sheet.dismiss()
                toggle.setImageResource(if (on) Signs.drawable.line_icon_pause else Signs.drawable.line_icon_play)
                toggle.contentDescription = getString(if (on) R.string.browser_pause else R.string.browser_play)
                toggle.postDelayed(this, 500L)
            }
        }
        toggle.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post(update) }
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(update) }
        })
        sheet
    }
}

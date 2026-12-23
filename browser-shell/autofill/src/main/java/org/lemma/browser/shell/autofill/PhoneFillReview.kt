// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.autofill

import android.app.Activity
import android.app.KeyguardManager
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineFill
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.LineTypes
import org.lemma.browser.approvals.look.LineWords
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.shell.R
import org.lemma.browser.shell.pagetools.ReaderSource
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** Local review belongs to one foreground page. Let Android present actual data sets. */
internal class PhoneFillReview(
    private val host: Activity,
    private val view: GeckoView,
    private val session: GeckoSession,
    private val source: ReaderSource,
    private val url: () -> String?,
    private val active: () -> Boolean,
) : AutoCloseable {
    private var peer: Any? = null
    private var address: String? = null
    private var boxes = PhoneBoxes()
    private var sheet: LineSheet? = null

    fun refresh() {
        val current = if (active()) source.partPort else null
        if (current == null || session.settings.usePrivateMode || !view.autofillEnabled) {
            if (peer != null) close()
            return
        }
        if (current === peer && address == url()) return
        close()
        val colour = "#" + (LineFill.marigold.of(host) and 0xFFFFFF).toString(16).padStart(6, '0')
        if (source.watchPhoneFields(current, colour, ::received)) {
            peer = current
            address = url()
        }
    }

    private fun valid() = peer != null && source.partPort === peer && address == url() &&
        active() && view.session === session && view.isAttachedToWindow && view.isShown &&
        !session.settings.usePrivateMode && !host.isInPictureInPictureMode &&
        host.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

    private fun received(message: JSONObject) {
        if (!valid()) return
        fun integer(key: String) = (message.opt(key) as? Number)?.let { value ->
            value.toInt().takeIf { it.toDouble() == value.toDouble() }
        }
        val version = integer("revision") ?: return
        val count = integer("count") ?: return
        val change = boxes.receive(version, count, message.optString("state")) ?: return
        dismiss()
        if (change == PhoneBoxes.Change.DISMISS) return
        onPage(version) {
            if (change == PhoneBoxes.Change.SHOW) show(version, count)
            else if (!runCatching { AndroidPasswordFilling.another(view) }.getOrDefault(false)) {
                val enabled = host.getSystemService(android.view.autofill.AutofillManager::class.java)?.isEnabled
                val notice = if (enabled == true) R.string.browser_try_again else R.string.b32_settings_autofill_off
                Toast.makeText(host, notice, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Wait only for focus to return from this sheet. Never repeat a command.
    private fun onPage(version: Int, send: () -> Unit) {
        val owner = boxes
        view.postOnAnimation(object : Runnable {
            private var frames = 0
            override fun run() {
                if (!valid() || owner !== boxes || version != boxes.revision) return
                if (view.hasWindowFocus()) send()
                else if (++frames < 12) view.postOnAnimation(this)
            }
        })
    }

    private fun show(version: Int, count: Int) {
        val current = peer ?: return
        lateinit var next: LineSheet
        fun action(command: String) {
            if (!valid() || next !== sheet || !next.acceptingInput || next.window?.decorView?.hasWindowFocus() != true ||
                !boxes.choose(version, command)) return
            dismiss()
            if (command != "good") onPage(version) { source.phoneAction(current, command, version) }
        }
        val title = when (count) {
            1 -> host.getString(R.string.line_filled_one)
            2 -> host.getString(R.string.line_filled_two)
            3 -> host.getString(R.string.line_filled_three)
            4 -> host.getString(R.string.line_filled_four)
            else -> host.getString(R.string.line_filled_many, count)
        }
        val body = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            addView(host.lineWords(host.getText(R.string.line_filled_look), LineTypes.read))
            addView(LineButtons.button(host, host.getText(R.string.line_filled_another), LineButtons.Style.CHIP) {
                action("another")
            })
        }
        val footer = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            val keep = LineButtons.button(host, host.getText(R.string.line_filled_good)) { action("good") }
            val clear = LineButtons.button(host, host.getText(R.string.line_filled_clear),
                LineButtons.Style.SECOND) { action("clear") }
            addView(LineButtons.pair(host, clear, keep))
            addView(LineButtons.button(host, host.getText(R.string.line_filled_next),
                LineButtons.Style.NOTE) { action("next") })
            addView(host.lineWords(host.getText(R.string.line_filled_no_cards), LineTypes.second, LineWords.quiet))
        }
        next = LineSheet(host, title, body, footer = footer)
        next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        next.setOnDismissListener { if (sheet === next) sheet = null }
        sheet = next
        next.show()
    }

    private fun dismiss() {
        val current = sheet
        sheet = null
        current?.dismissImmediately()
    }

    override fun close() {
        dismiss()
        val old = peer
        peer = null
        address = null
        boxes = PhoneBoxes()
        if (old != null) source.phoneAction(old, "retire", 0)
    }
}

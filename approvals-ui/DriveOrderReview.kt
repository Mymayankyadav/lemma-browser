// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.widget.LinearLayout
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.payment.PaymentPrompt
import org.lemma.browser.approvals.look.Reminder
import org.lemma.browser.approvals.look.Undo
import org.lemma.browser.core.R

/** An Owner-local review. No order evidence or payment status is inferred from the merchant page. */
internal class DriveOrderReview(val payment: PaymentPrompt, val page: GeckoDriveBrowser.OrderPage?) {
    private enum class Stage { CONFIRM, READING, REVIEW }
    private var stage = Stage.CONFIRM
    private var rows: Map<String, String> = emptyMap()
    private var asked = false
    private var acknowledged = false
    private var undone = false
    private var undo: Undo? = null

    fun content(
        chrome: DriveChrome, current: () -> Boolean, refresh: () -> Unit,
        create: ((Reminder, () -> Boolean, (Undo?) -> Unit) -> Unit)?,
        finish: (resume: Boolean) -> Unit,
    ): LinearLayout = with(chrome) {
        val body = sheetBody()
        fun action(label: String, primary: Boolean = false, run: () -> Unit) {
            body.addView(button(label, label, primary) {
                if (body.isAttachedToWindow && current()) run()
            }, LinearLayout.LayoutParams(DriveChrome.MATCH, DriveChrome.WRAP).apply { topMargin = dp(8) })
        }
        fun showReview(result: Map<String, String>?) {
            if (!current() || stage != Stage.READING) return
            rows = result.orEmpty()
            stage = Stage.REVIEW
            refresh()
        }
        when (stage) {
            Stage.CONFIRM -> {
                action(context.getString(R.string.line_order_paid), true) {
                    if (stage == Stage.CONFIRM) {
                        stage = Stage.READING
                        refresh()
                        val read = if (current()) runCatching { this@DriveOrderReview.page?.read?.invoke() }.getOrNull() else null
                        if (read == null) showReview(null)
                        else read.whenComplete { result, failure ->
                            post { showReview(if (failure == null) result else null) }
                        }
                    }
                }
                action(context.getString(R.string.line_order_not_yet)) { finish(false) }
            }
            Stage.READING -> body.addView(sheetNotice(context.getString(R.string.line_order_reading)))
            Stage.REVIEW -> {
                body.addView(sheetNotice(context.getString(if (rows.isEmpty())
                    R.string.line_order_empty else R.string.line_order_check)))
                rows["order"]?.let { fieldRow(body, context.getString(R.string.line_order_number), it) }
                rows["shop"]?.let { fieldRow(body, context.getString(R.string.line_order_shop), it) }
                rows["arrival"]?.let { fieldRow(body, context.getString(R.string.line_order_arrival), it) }
                val day = DriveOrderConfirmation.arrivalDate(rows["arrival"])
                val origin = this@DriveOrderReview.page?.origin
                if (create != null && origin != null && day != null && day >= LocalDate.now()) {
                    val label = context.getString(R.string.line_order_remind,
                        day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()))
                    val saved = undo
                    when {
                        !asked -> action(label) {
                            if (!asked) {
                                asked = true
                                refresh()
                                create(Reminder(day, label, origin), current) { result ->
                                    post {
                                        if (current() && !acknowledged) {
                                            acknowledged = true
                                            undo = result
                                            refresh()
                                        }
                                    }
                                }
                            }
                        }
                        saved != null -> action(context.getString(R.string.line_order_undo)) {
                            if (undo === saved) {
                                undo = null
                                undone = true
                                saved.undo()
                                refresh()
                            }
                        }
                        acknowledged && !undone -> body.addView(sheetNotice(context.getString(R.string.line_order_unknown)))
                    }
                }
                action(context.getString(R.string.line_order_give_back)) { finish(true) }
                action(context.getString(R.string.line_order_done), true) { finish(false) }
            }
        }
        body
    }
}

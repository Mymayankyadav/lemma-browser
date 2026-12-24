// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import java.util.concurrent.CompletableFuture
import org.lemma.browser.agent.DriveAudit
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.GeckoDriveBrowser
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.payment.PaymentPrompt
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.BrowserSurfaceTheme
import org.lemma.browser.approvals.DriveActivityLog
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.look.Undo

/** Mounted production controls. Only the document, reminder service and clock are stand-ins. */
class B69DriveOwnerFixture(context: Context) {
    private val options = BrowserSurfaceOptions(enabled = true, theme = BrowserSurfaceTheme.DAY, v12 = true, line = true)
    private val clock = object : DriveScheduler {
        override fun nowMillis() = 1_000L
        override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable { }
        override fun dispatch(action: () -> Unit) = action()
    }
    private var returns = 0
    private var reads = 0
    private var reminders = 0
    private var undos = 0
    private var opened = 0
    val chrome = DriveChrome(context, options.palette(context), clock, {}, { returns++ }, {},
        { _, _ -> false }, { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) })
        .apply { setBrowserSurfaceOptions(options) }

    private fun button(words: String): Button {
        fun find(view: View): Button? {
            if (!view.isShown) return null
            if (view is Button && view.text.startsWith(words)) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return checkNotNull(find(chrome)) { "Missing control $words" }.also { check(it.isEnabled) }
    }

    fun exercisePicturesAndReopen() {
        val log = DriveActivityLog(DriveAudit {})
        chrome.setDriveActivityLog(log)
        chrome.update(DriveState(DriveMode.DRIVING), "Claude", "Task", 181_000L)
        log.record(DriveAuditEvent(StepKind.READ_MAP, "t1", "https://shop.invalid", StepOutcome.APPLIED))
        val pixels = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        chrome.rememberPicture(0, pixels)
        val entry = log.timeline().single()
        check(chrome.stepPicture(entry) != null)
        for (index in 1..60) {
            log.record(DriveAuditEvent(StepKind.READ_MAP, "t1", "https://shop.invalid", StepOutcome.APPLIED))
            chrome.rememberPicture(index, pixels)
        }
        check(log.timeline().size == 61 && chrome.stepPicture(log.timeline().last()) != null)
        check(chrome.stepPicture(entry) != null)
        chrome.update(DriveState(DriveMode.YOU_ARE_DRIVING), "Claude", "Task", 181_000L)
        chrome.pageEnded(true) { opened++; true }
        val old = button("Open it again")
        check(opened == 0 && old.performClick() && opened == 1)
        old.performClick()
        check(opened == 1 && returns == 0)
        chrome.pageEnded(false) { opened++; true }
        val stale = button("Open it again")
        chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Task", 0L)
        stale.performClick()
        check(opened == 1 && returns == 0)
        check(chrome.stepPicture(entry) == null && log.retainedPictures.isEmpty() && !pixels.isRecycled)
        pixels.recycle()
    }

    fun confirmPayment() {
        var document = 0
        chrome.orderPage = {
            val bound = document
            GeckoDriveBrowser.OrderPage("https://shop.invalid", { document == bound }) {
                reads++
                CompletableFuture.completedFuture(mapOf("arrival" to "2099-12-26", "order" to "ORDER-8"))
            }
        }
        chrome.setOrderReminder { reminder, current, done ->
            check(current() && reminder.address == "https://shop.invalid" && reminder.day.toString() == "2099-12-26")
            check(reminder.sentence.startsWith("Remind me on ") && !reminder.sentence.contains("ORDER-8"))
            reminders++
            done(Undo { undos++ })
        }
        chrome.update(DriveState(DriveMode.YOUR_TURN), "Claude", "Task", 181_000L,
            payment = PaymentPrompt("shop.invalid", "₹50"))
        check(reads == 0 && returns == 0 && reminders == 0)
        check(button("Give back").performClick())
        val stale = button("I’ve paid")
        document++
        stale.performClick()
        check(reads == 0 && returns == 0 && reminders == 0)
        check(chrome.dismissSheet())
        check(button("Give back").performClick() && button("Not yet").performClick())
        check(reads == 0 && returns == 0 && reminders == 0)
        check(button("Give back").performClick() && button("I’ve paid").performClick())
        check(reads == 1 && returns == 0 && reminders == 0)
    }

    fun requestReminder() {
        val old = button("Remind me on ")
        check(old.performClick())
        old.performClick()
        check(reminders == 1 && returns == 0)
    }

    fun finishReview() {
        check(button("Undo reminder").performClick() && undos == 1)
        check(button("Done").performClick() && returns == 0)
        check(button("Give back").performClick() && button("I’ve paid").performClick())
    }

    fun returnAfterReview() {
        check(reads == 2 && returns == 0 && reminders == 1)
        check(button("Give it back").performClick() && returns == 1)
    }
}

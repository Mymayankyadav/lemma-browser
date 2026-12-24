// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.LineButtons
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.approvals.look.LineType
import org.lemma.browser.approvals.look.lineDp
import org.lemma.browser.approvals.look.lineWords
import org.lemma.browser.shell.omnibox.BrowserChromePreferences

/** Multiple delegates can ask on behalf of the same page. Serialize across their dialog windows. */
internal object LineQuestions {
    private class Question(
        val owner: OwnerInteraction, val cancel: () -> Unit, val build: (OwnerInteraction.Request) -> Dialog?,
    )
    private class Queue {
        val waiting = ArrayDeque<Question>()
        var busy = false
    }
    private val queues = mutableMapOf<Activity, Queue>()

    fun cancel(owner: OwnerInteraction) {
        val stale = queues.values.flatMap { it.waiting.filter { q -> q.owner === owner } }
        queues.values.forEach { queue -> queue.waiting.removeAll { it.owner === owner } }
        stale.forEach { it.cancel() }
    }

    fun ask(
        activity: Activity, owner: OwnerInteraction, cancel: () -> Unit,
        build: (OwnerInteraction.Request) -> Dialog?,
    ) {
        val queue = queues.getOrPut(activity) { Queue() }
        if (queue.waiting.size >= 8) return cancel()
        queue.waiting.addLast(Question(owner, cancel, build))
        advance(activity, queue)
    }

    private fun advance(activity: Activity, queue: Queue) {
        if (queue.busy) return
        if (queue.waiting.isEmpty()) { queues.remove(activity); return }
        val next = queue.waiting.removeFirst()
        queue.busy = true
        var settled = false
        fun done(shown: Boolean = false) {
            if (settled) return
            settled = true
            // A dismissed sheet can still own focus when its listener runs. Keep the next
            // question cancellable in the queue until the Activity receives focus again.
            Handler(Looper.getMainLooper()).post {
                fun resume(visible: Boolean) {
                    if (!visible) {
                        queues.remove(activity)
                        while (queue.waiting.isNotEmpty()) queue.waiting.removeFirst().cancel()
                        return
                    }
                    queue.busy = false
                    advance(activity, queue)
                }
                if (shown) BrowserSystemActivity.afterWindowFocus(activity, ::resume) else resume(true)
            }
        }
        val request = if (activity.isFinishing || activity.isDestroyed || !BrowserChromePreferences(activity).lineLook) {
            next.cancel()
            null
        } else next.owner.begin(next.cancel)
        if (request == null) return done()
        val dialog = next.build(request)
        if (dialog == null) {
            request.cancel()
            return done()
        }
        // A refused or bad-token show finishes synchronously. It never took window focus.
        var shown = false
        request.show(dialog) { done(shown) }
        shown = dialog.isShowing
    }

    fun sheet(
        activity: Activity, request: OwnerInteraction.Request, title: String, message: String,
        primary: Int, onPrimary: () -> Unit, secondary: Int? = null, onSecondary: (() -> Unit)? = null,
    ): Dialog {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(activity.lineWords(message, LineType(19f, 25f, 460)))
            val approve = LineButtons.button(activity, activity.getText(primary)) { request.finish(onPrimary) }
            val other = secondary?.let {
                LineButtons.button(activity, activity.getText(it), LineButtons.Style.SECOND) {
                    if (onSecondary != null) request.finish(onSecondary) else request.cancel()
                }
            }
            val buttons = if (other == null) approve else LineButtons.pair(activity, other, approve)
            addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = activity.lineDp(18) })
        }
        return LineSheet(activity, title, content)
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** One focused task sheet owns one outstanding answer and its temporary local data. */
internal class TaskFilePage(val context: Context, title: String, private val bound: () -> Boolean) {
    val body = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isSaveFromParentEnabled = false
        addView(LineStates.waiting(context, context.getString(R.string.line_task_files_opening)))
    }
    val dialog = context.taskSheet(title, body)
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var answered = false
    private var retired = false
    var cleanup: () -> Unit = {}

    fun current(): Boolean = !retired && dialog.acceptingInput && body.hasWindowFocus() &&
        body.isAttachedToWindow && bound()

    fun receive(): Boolean {
        if (answered || !current()) return false
        answered = true
        return true
    }

    fun failed() {
        if (!current()) return
        cleanup()
        cleanup = {}
        body.removeAllViews()
        body.addView(context.lineWords(context.getText(R.string.line_task_files_unavailable), LineTypes.read))
    }

    fun show(load: () -> Unit) {
        val poll = object : Runnable {
            override fun run() {
                if (!current()) dialog.dismissImmediately() else main.postDelayed(this, 500)
            }
        }
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) {
                if (started) dialog.dismissImmediately()
            } else if (!started && current()) {
                started = true
                main.postDelayed(poll, 500)
                runCatching(load).onFailure { answered = true; failed() }
            } else if (!current()) dialog.dismissImmediately()
        }
        body.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        dialog.setOnDismissListener {
            retired = true
            main.removeCallbacks(poll)
            if (body.viewTreeObserver.isAlive) body.viewTreeObserver.removeOnWindowFocusChangeListener(focus)
            worker.shutdownNow()
            cleanup()
            body.removeAllViews()
        }
        dialog.show()
    }

    /** Render away from the owner thread, then verify the sheet again before painting. */
    fun <T> prepare(make: () -> T, discard: (T) -> Unit = {}, display: (T) -> Unit) {
        if (!current()) return
        worker.execute {
            val result = runCatching(make)
            main.post {
                result.fold({ value -> if (current()) display(value) else discard(value) }, { failed() })
            }
        }
    }

    /** Used by the background PDF writer before publication. Never wait on the UI thread. */
    fun requireOwner() {
        check(Looper.myLooper() != Looper.getMainLooper())
        val test = FutureTask { current() }
        check(main.post(test) && test.get(1, TimeUnit.SECONDS))
    }
}

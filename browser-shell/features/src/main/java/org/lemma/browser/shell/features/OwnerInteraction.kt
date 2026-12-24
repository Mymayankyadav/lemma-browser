// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.features

import android.app.Dialog
import android.view.WindowManager

/** A manual page can have one foreground interaction. Switching pages resolves it as cancelled. */
internal class OwnerInteraction(private val secureDialogs: Boolean, private val canPresent: () -> Boolean) {
    private var current: Request? = null

    fun begin(cancelled: () -> Unit): Request? {
        if (current != null || !canPresent()) {
            cancelled()
            return null
        }
        return Request(cancelled).also { current = it }
    }

    fun cancel() {
        LineQuestions.cancel(this)
        current?.cancel()
    }

    inner class Request(private val cancelled: () -> Unit) {
        private var dialog: Dialog? = null
        var whenFinished: (() -> Unit)? = null
        val pending: Boolean get() = current === this

        fun show(next: Dialog, dismissed: (() -> Unit)? = null) {
            if (!pending) { dismissed?.invoke(); return }
            hide()
            dialog = next
            next.setOnDismissListener {
                if (dialog === next) cancel()
                dismissed?.invoke()
            }
            // Dialogs have separate windows with their own screen-capture flags.
            if (secureDialogs) next.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            try {
                next.show()
            } catch (_: WindowManager.BadTokenException) {
                cancel()
                dismissed?.invoke()
            }
        }

        fun hide() {
            val before = dialog
            dialog = null
            before?.dismiss()
        }

        fun finish(complete: () -> Unit) {
            if (!pending) return
            current = null
            hide()
            val release = whenFinished
            whenFinished = null
            try { complete() } finally { release?.invoke() }
        }

        fun cancel() = finish(cancelled)
    }
}

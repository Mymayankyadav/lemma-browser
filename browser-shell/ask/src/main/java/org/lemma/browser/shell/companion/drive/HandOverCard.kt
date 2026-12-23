// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout

object HandOverCard {
    fun view(context: Context, event: DriveTaskEvent.HandOver, current: () -> Boolean, stop: () -> Unit,
             takeOver: (() -> Unit)?): LinearLayout = content(context, event, current, stop, takeOver)

    /** When embedded, the fixed task header already owns the same Stop. */
    internal fun content(context: Context, event: DriveTaskEvent.HandOver, current: () -> Boolean,
                         stop: (() -> Unit)?, takeOver: (() -> Unit)?): LinearLayout = driveCard(context).apply {
        line("Draft saved", true)
        line("Ready for you", true)
        event.checklist.forEach { line(it) }
        line(event.detail)
        line("Your turn to check the declaration, submit and handle any fee.")
        if (stop != null) control("Stop") { if (current()) stop() }
        if (takeOver != null) control("Take over") { if (current()) takeOver() }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.Context
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.driveCardShape
import org.lemma.browser.approvals.driveHeading

object HandOverCard {
    fun view(context: Context, event: DriveTaskEvent.HandOver, current: () -> Boolean, stop: () -> Unit,
             takeOver: (() -> Unit)?): LinearLayout = taskCard(context, cardTones(context)).apply {
        val tones = cardTones(context)
        driveCardShape(tones.card, tones.hairline)
        badge("Draft saved", tones.good)
        words("Ready for you", tones.text, 27f, DriveFace.DISPLAY, 10).driveHeading()
        words(event.detail, tones.muted, 15.5f, top = 4)
        event.checklist.forEach { item ->
            boxed(DriveIcon.CHECK, tones.good) { words(item, tones.text, 16f, DriveFace.BOLD, 0) }
        }
        note("Your turn to check the declaration, submit and handle any fee.", tones.warn, DriveIcon.LOCK)
        val row = actionRow()
        row.press("Stop", tones, DriveButtonKind.DANGER) { if (current()) stop() }
        if (takeOver != null) row.press("Take over", tones, DriveButtonKind.PRIMARY) { if (current()) takeOver() }
    }
}

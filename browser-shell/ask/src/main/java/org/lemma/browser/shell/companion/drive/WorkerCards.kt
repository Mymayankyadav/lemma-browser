// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.driveBelow
import java.time.Instant

object WorkerCards {
    fun invitation(context: Context, invitation: WorkerInvitation, now: () -> Instant, available: () -> Boolean): LinearLayout =
        taskCard(context, cardTones(context)).apply {
            val tones = cardTones(context)
            boxed(DriveIcon.PERSONAL, tones.info, top = 0) { heading("Add ${invitation.role} worker", tones, 18.5f, 0) }
            addView(View(context), context.driveBelow(6, 0))
            fact("Role · ${invitation.role}", tones)
            fact("Input · ${invitation.input}", tones)
            fact("Output · ${invitation.output}", tones)
            fact("Access · No browser control", tones)
            fact("Ends · ${timeLeft(now(), invitation.endsAt)}", tones)
            if (now() < invitation.endsAt && available()) press("Copy invitation prompt", tones, DriveButtonKind.SOFT, DriveIcon.COPY) {
                if (now() < invitation.endsAt && available()) context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Worker invitation", invitation.prompt))
            }.retireWhen { now() >= invitation.endsAt || !available() }
        }

    fun join(context: Context, join: ParticipantJoin, now: () -> Instant, available: () -> Boolean,
             decide: (Boolean, (DecisionOutcome) -> Unit) -> Unit): LinearLayout = taskCard(context, cardTones(context)).apply {
        val tones = cardTones(context)
        badge("Connection found", tones.good)
        addView(View(context), context.driveBelow(8, 0))
        fact("Role · ${join.role}", tones)
        fact("Reports to · ${join.reportsTo}", tones)
        fact("Can read · ${join.canRead.joinToString().ifBlank { "None" }}", tones)
        fact("Can offer · ${join.canOffer.joinToString().ifBlank { "None" }}", tones)
        fact("Ends · ${timeLeft(now(), join.endsAt)}", tones)
        if (join.waiting && now() < join.endsAt && available()) {
            val actions = actionList()
            var sent = false
            fun press(allow: Boolean) {
                if (sent || !available() || now() >= join.endsAt) return
                sent = true
                actions.removeAllViews()
                val status = words("Waiting for host", tones.berry.ink, 16f, DriveFace.BOLD, 12)
                decide(allow) { outcome -> Handler(Looper.getMainLooper()).post { status.text = outcome.name } }
            }
            val row = actions.actionRow()
            row.press("Decline", tones, DriveButtonKind.OUTLINED) { press(false) }
            row.press("Unlock to add", tones, DriveButtonKind.PRIMARY, DriveIcon.LOCK) { press(true) }
            actions.retireWhen { sent || now() >= join.endsAt || !available() }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import java.time.Instant

object WorkerCards {
    fun invitation(context: Context, invitation: WorkerInvitation, now: () -> Instant, available: () -> Boolean): LinearLayout =
        driveCard(context).apply {
            line("Add ${invitation.role} worker", true)
            line("Role · ${invitation.role}")
            line("Input · ${invitation.input}")
            line("Output · ${invitation.output}")
            line("Access · No browser control")
            line("Ends · ${timeLeft(now(), invitation.endsAt)}")
            if (now() < invitation.endsAt && available()) control("Copy invitation prompt") {
                if (now() < invitation.endsAt && available()) context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Worker invitation", invitation.prompt))
            }.retireWhen { now() >= invitation.endsAt || !available() }
        }

    fun join(context: Context, join: ParticipantJoin, now: () -> Instant, available: () -> Boolean,
             decide: (Boolean, (DecisionOutcome) -> Unit) -> Unit): LinearLayout = driveCard(context).apply {
        line("Connection found", true)
        line("Role · ${join.role}")
        line("Reports to · ${join.reportsTo}")
        line("Can read · ${join.canRead.joinToString().ifBlank { "None" }}")
        line("Can offer · ${join.canOffer.joinToString().ifBlank { "None" }}")
        line("Ends · ${timeLeft(now(), join.endsAt)}")
        if (join.waiting && now() < join.endsAt && available()) {
            val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            addView(actions)
            var sent = false
            fun press(allow: Boolean) {
                if (sent || !available() || now() >= join.endsAt) return
                sent = true
                actions.removeAllViews()
                val status = line("Waiting for host")
                decide(allow) { outcome -> Handler(Looper.getMainLooper()).post { status.text = outcome.name } }
            }
            actions.control("Decline") { press(false) }
            actions.control("Unlock to add") { press(true) }
            actions.retireWhen { sent || now() >= join.endsAt || !available() }
        }
    }
}

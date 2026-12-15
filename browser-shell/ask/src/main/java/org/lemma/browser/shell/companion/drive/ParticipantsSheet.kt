// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.Activity
import android.app.Dialog
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import java.time.Instant

object ParticipantsSheet {
    fun show(activity: Activity, participants: List<DriveParticipant>, now: () -> Instant,
             current: (DriveParticipant) -> Boolean, revoke: (ParticipantRef) -> Unit,
             replaceSecurity: ((ParticipantRef) -> Unit)?): Dialog {
        val body = driveCard(activity)
        RolePicker.eligible(participants, now()).forEach { participant ->
            body.line(RolePicker.label(participant), true)
            body.line(participant.scope.joinToString().ifBlank { "No access" })
            body.line(participant.endsAt?.let { timeLeft(now(), it) } ?: "Until Stop")
            body.control("Revoke") { if (current(participant)) revoke(participant.ref) }
            if (participant.role == ParticipantRole.SECURITY && replaceSecurity != null)
                body.control("Replace") { if (current(participant)) replaceSecurity(participant.ref) }
        }
        return v12SheetDialog(activity, V12Tokens.palette(activity), "Participants", "Close", body, secure = true).also { it.show() }
    }
}

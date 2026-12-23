// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.Activity
import android.app.Dialog
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.approvals.look.LineSheet
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.chrome.V12Tokens
import org.lemma.browser.shell.chrome.v12SheetDialog
import java.time.Instant

object ParticipantsSheet {
    @JvmOverloads
    fun show(activity: Activity, participants: List<DriveParticipant>, now: () -> Instant,
             current: (DriveParticipant) -> Boolean, revoke: (ParticipantRef) -> Unit,
             replaceSecurity: ((ParticipantRef) -> Unit)?, assistant: Assistant = Assistant.OTHER): Dialog {
        val body = driveCard(activity)
        lateinit var sheet: Dialog
        // The host's action needs the browser window, so the sheet closes before the action starts.
        fun act(participant: DriveParticipant, action: (ParticipantRef) -> Unit) {
            if (!sheet.isShowing || (sheet as? LineSheet)?.acceptingInput == false || !current(participant)) return
            sheet.dismissTaskSheet()
            action(participant.ref)
        }
        RolePicker.eligible(participants, now()).forEach { participant ->
            body.line(participant.roleTitle(activity, assistant), true)
            body.line(participant.scope.joinToString().ifBlank { "No access" })
            body.line(participant.endsAt?.let { timeLeft(now(), it) } ?: "Until Stop")
            body.control("Revoke") { act(participant, revoke) }
            if (participant.role == ParticipantRole.SECURITY && replaceSecurity != null)
                body.control("Replace") { act(participant, replaceSecurity) }
        }
        sheet = if (BrowserChromePreferences(activity).lineLook) activity.taskSheet("Participants", body)
        else v12SheetDialog(activity, V12Tokens.palette(activity), "Participants", "Close", body, secure = true)
        return sheet.also { it.show() }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.AlertDialog
import android.content.Context
import java.time.Instant

internal object RolePicker {
    fun questionAuthor(from: ParticipantRef, participants: List<DriveParticipant>, now: Instant): DriveParticipant? =
        participants.singleOrNull { it.ref == from }?.takeIf {
            it.live(now) && (it.role == ParticipantRole.MAIN || it.role == ParticipantRole.WORKER)
        }

    fun eligible(participants: List<DriveParticipant>, now: Instant): List<DriveParticipant> =
        participants.filter { it.live(now) }.groupBy { it.ref }.values.mapNotNull { it.singleOrNull() }

    fun resolve(query: String, participants: List<DriveParticipant>, now: Instant): List<DriveParticipant> {
        val value = query.trim().removePrefix("@")
        if (value.isBlank()) return emptyList()
        val live = eligible(participants, now)
        val name = live.filter { it.name.equals(value, ignoreCase = true) }
        return if (name.isNotEmpty()) name else live.filter {
            it.role.label.equals(value, ignoreCase = true) || it.role.name.equals(value, ignoreCase = true)
        }
    }

    fun label(participant: DriveParticipant): String = when (participant.role) {
        ParticipantRole.MAIN -> "Main Claude"
        ParticipantRole.REVIEWER -> "Reviewer · ${participant.name}"
        ParticipantRole.WORKSPACE -> "Workspace · File manager"
        ParticipantRole.SECURITY -> "Security · Review status"
        ParticipantRole.WORKER -> "${participant.name} · Worker"
    }

    fun show(context: Context, participants: List<DriveParticipant>, now: Instant, chosen: (DriveParticipant) -> Unit): AlertDialog? {
        val live = eligible(participants, now)
        if (live.isEmpty()) return null
        return AlertDialog.Builder(context).setTitle("Who should receive this?")
            .setItems(live.map(::label).toTypedArray()) { _, index -> chosen(live[index]) }
            .setNegativeButton("Cancel", null).create().apply {
                window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                show()
            }
    }
}

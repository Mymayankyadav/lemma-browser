// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveSentenceLook
import org.lemma.browser.approvals.DriveSentenceView
import org.lemma.browser.approvals.driveHeading
import org.lemma.browser.approvals.drivePx
import org.lemma.browser.approvals.driveShape
import org.lemma.browser.approvals.driveText
import java.time.Instant

internal object RolePicker {
    private fun liveAuthor(from: ParticipantRef, participants: List<DriveParticipant>, now: Instant) =
        participants.singleOrNull { it.ref == from }?.takeIf { it.ref.value.isNotBlank() && it.live(now) }

    /** Without the authenticated task snapshot only the original two roles are available. */
    fun questionAuthor(from: ParticipantRef, participants: List<DriveParticipant>, now: Instant): DriveParticipant? =
        liveAuthor(from, participants, now)?.takeIf {
            it.role == ParticipantRole.MAIN || it.role == ParticipantRole.WORKER
        }

    /** Compare this exact authority again on selection and send. A Security
     * reply belongs to the question alone and has no chat destinations. */
    data class QuestionRoute(
        val author: DriveParticipant,
        val session: String?,
        val tab: DriveLiveTab?,
        val security: DriveTaskEvent.SecurityStatus? = null,
    ) {
        val recipients get() = if (security == null) listOf(author.ref) else emptyList()
    }

    fun questionRoute(
        question: DriveTaskEvent.Question,
        snapshot: DriveTaskSnapshot,
        state: DriveTaskState,
        now: Instant,
    ): QuestionRoute? {
        val scope = question.scope
        if (!state.currentEvent(question, snapshot, now) || question.ref.isBlank() || question.endsAt <= now ||
            scope.sessionRef != snapshot.sessionRef || (scope.profile == null) != (scope.tabRef == null)) return null
        // Render and press both come through here. Never acquire an old question's
        // version from the latest live tab, including when the pane is rebuilt.
        val tab = if (scope.sessionRef == null) {
            if (scope.tabRef != null || scope.tabVersion != null || scope.generation != null) return null
            null
        } else {
            if (scope.sessionRef.isBlank() || scope.tabRef.isNullOrBlank() ||
                scope.generation == null || scope.generation <= 0 || scope.generation != snapshot.generation) return null
            snapshot.liveTabs.singleOrNull { it.ref == scope.tabRef }?.takeIf {
                it.profile == scope.profile && it.version > 0 && it.version == scope.tabVersion
            } ?: return null
        }
        val author = liveAuthor(question.from, snapshot.participants, now) ?: return null
        when (author.role) {
            ParticipantRole.MAIN, ParticipantRole.WORKER, ParticipantRole.WORKSPACE, ParticipantRole.REVIEWER -> {
                if (question.securityNomination != null) return null
                return QuestionRoute(author, snapshot.sessionRef, tab)
            }
            ParticipantRole.SECURITY -> Unit
        }
        val nomination = question.securityNomination ?: return null
        if (nomination.value.isBlank() || !question.clarification || tab == null || question.allowText ||
            question.choices != listOf("Yes", "No")) return null
        val status = snapshot.events.filterIsInstance<DriveTaskEvent.SecurityStatus>().singleOrNull {
            state.currentEvent(it, snapshot, now)
        } ?: return null
        val appointment = status.appointment ?: return null
        if (status.participant != author || status.invitation != null || appointment.ref != nomination ||
            appointment.waiting || now >= appointment.endsAt || status.scope.sessionRef != scope.sessionRef ||
            status.scope.tabRef != scope.tabRef || status.scope.profile != scope.profile ||
            status.scope.generation != scope.generation || status.scope.tabVersion != scope.tabVersion) return null
        return QuestionRoute(author, snapshot.sessionRef, tab, status)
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
        val tones = cardTones(context)
        val rows = object : ArrayAdapter<String>(context, 0, live.map(::label)) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = live[position].let { person ->
                DriveSentenceView(context, DriveSentenceLook(tones.text, tones.muted, box = tones.role(person.role),
                    boxIcon = roleIcon(person.role))).apply {
                    text = getItem(position)
                    minimumHeight = context.drivePx(56)
                    setPadding(context.drivePx(22), context.drivePx(9), context.drivePx(22), context.drivePx(9))
                }
            }
        }
        return AlertDialog.Builder(context).setCustomTitle(TextView(context).apply {
            text = "Who should receive this?"
            driveText(tones.text, 20f, DriveFace.BOLD)
            driveHeading()
            setPadding(context.drivePx(22), context.drivePx(20), context.drivePx(22), context.drivePx(8))
        }).setAdapter(rows) { _, index -> chosen(live[index]) }
            .setNegativeButton("Cancel", null).create().apply {
                window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                window?.setBackgroundDrawable(InsetDrawable(context.driveShape(tones.card, 24, tones.hairline), context.drivePx(20)))
                listView?.divider = null
                show()
                getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                    isAllCaps = false
                    driveText(tones.berry.ink, 16f, DriveFace.BOLD)
                }
            }
    }
}

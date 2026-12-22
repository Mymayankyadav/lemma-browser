// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.lemma.browser.approvals.DriveButtonKind
import org.lemma.browser.approvals.DriveFace
import org.lemma.browser.approvals.DriveIcon
import org.lemma.browser.approvals.DriveRow
import java.time.Instant

object SecurityCards {
    fun assessment(event: DriveTaskEvent.Assessment): AssessmentKind {
        val received = event.receivedAt
        if (!event.verified || received == null || received >= event.endsAt) return AssessmentKind.MISSING
        if (event.kind == AssessmentKind.NEED_FACT && event.fact == null) return AssessmentKind.MISSING
        if (event.kind == AssessmentKind.CONCERN && event.reason == null) return AssessmentKind.MISSING
        return when (event.kind) {
            AssessmentKind.LATE, AssessmentKind.UNVERIFIED -> AssessmentKind.MISSING
            else -> event.kind
        }
    }

    fun assessmentText(event: DriveTaskEvent.Assessment): String = when (assessment(event)) {
        AssessmentKind.NO_OBJECTION -> "No objection. The step still needs its own decision."
        AssessmentKind.NEED_FACT -> checkNotNull(event.fact).question
        AssessmentKind.CONCERN -> "Concern · ${checkNotNull(event.reason).label}"
        AssessmentKind.OWNER_ONLY -> "Your turn. Nothing ran."
        else -> "No answer from Security. Nothing ran."
    }

    fun view(context: Context, event: DriveTaskEvent, host: DriveTaskHost,
             now: () -> Instant = Instant::now, current: () -> Boolean = { false },
             claim: () -> Boolean = { false }, takeOver: (() -> Unit)? = null,
             cancel: (() -> Unit)? = null, keepLocal: (() -> Unit)? = null): LinearLayout {
        val tones = cardTones(context)
        val body = taskCard(context, tones)
        when (event) {
            is DriveTaskEvent.SecurityStatus -> {
                body.words("Security · Review status", tones.info.ink, top = 0).caption(DriveIcon.SHIELD, tones.info.ink)
                event.participant?.let { participant ->
                    body.timedLine(now, participant.endsAt?.takeIf { participant.active }, { words(it, tones.text, 16f, DriveFace.BOLD) }) { instant ->
                        when {
                            !participant.live(instant) -> "Not active"
                            participant.endsAt == null -> "Active · Until Stop"
                            else -> "Active · ${remaining(instant, participant.endsAt)}"
                        }
                    }
                    body.words("Manage in Participants", tones.muted, 14.5f, top = 2)
                }
                event.invitation?.let { invite ->
                    body.heading("Add Security", tones)
                    body.words("Optional · Assessment only", tones.muted, 14.5f, top = 2)
                    body.fact("Receives · Redacted cases only", tones)
                    body.fact("Browser access · None", tones)
                    body.fact("File access · None", tones)
                    body.fact("Can approve · No", tones).valueColor = tones.berry.ink
                    if (now() < invite.endsAt && current()) body.press("Copy invitation prompt", tones, DriveButtonKind.SOFT, DriveIcon.COPY) {
                        if (current() && now() < invite.endsAt)
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Security invitation", invite.prompt))
                    }.retireWhen { now() >= invite.endsAt || !current() }
                    body.words("Paste in a separate chat. You'll confirm the connected account and limits before sharing.", tones.muted, 14.5f, top = 12)
                }
                event.appointment?.let { appointment ->
                    body.heading("Confirm Security appointment", tones)
                    body.fact("Provider · ${appointment.provider}", tones)
                    body.fact("Connection · ${appointment.connection}", tones)
                    body.fact("Reason · ${appointment.reason}", tones)
                    body.fact("Scope · ${appointment.scope.joinToString()}", tones)
                    body.fact("Evidence allowed · ${appointment.evidence.joinToString()}", tones)
                    body.timedLine(now, appointment.endsAt, { fact(it, tones) }) { "Ends · ${remaining(it, appointment.endsAt)}" }
                    body.words("At most 15 minutes; assessment only.", tones.muted, 14.5f)
                    if (appointment.waiting && now() < appointment.endsAt && current()) {
                        val actions = body.actionList()
                        var sent = false
                        fun press(allow: Boolean) {
                            if (sent || !current() || now() >= appointment.endsAt || !claim()) return
                            sent = true
                            actions.removeAllViews()
                            val status = body.words("Waiting for host", tones.berry.ink, 16f, DriveFace.BOLD, 12)
                            host.confirmAppointment(appointment.ref, allow) { outcome ->
                                Handler(Looper.getMainLooper()).post {
                                    if (body.isAttachedToWindow) status.text =
                                        if (outcome == DecisionOutcome.ACCEPTED) "Host confirmed" else "Appointment not confirmed"
                                }
                            }
                        }
                        val row = actions.actionRow()
                        row.press("Decline", tones, DriveButtonKind.OUTLINED) { press(false) }
                        row.press("Unlock to appoint", tones, DriveButtonKind.PRIMARY, DriveIcon.LOCK) { press(true) }
                        retireControls(actions, now, appointment.endsAt, current)
                    }
                }
            }
            is DriveTaskEvent.SecurityCase -> return SecurityPreview.view(context, event.preview, host, now, current, claim, keepLocal)
            is DriveTaskEvent.Assessment -> {
                body.words("Security assessment", tones.info.ink, top = 0).caption(DriveIcon.SHIELD, tones.info.ink)
                body.words(assessmentText(event), tones.text, 16f, DriveFace.BOLD, 8)
                when (assessment(event)) {
                    AssessmentKind.CONCERN -> {
                        event.narrowerProposal?.let { body.fact("Narrower proposal · ${it.label}", tones) }
                        val row = if (takeOver != null || cancel != null) body.actionRow(DriveRow.Kind.EQUAL) else null
                        if (takeOver != null) row?.press("Take over", tones, DriveButtonKind.SOFT) { if (current()) takeOver() }
                        if (cancel != null) row?.press("Cancel", tones, DriveButtonKind.OUTLINED) { if (current()) cancel() }
                    }
                    AssessmentKind.OWNER_ONLY -> if (takeOver != null)
                        body.press("Take over", tones, DriveButtonKind.SOFT) { if (current()) takeOver() }
                    else -> Unit
                }
            }
            else -> Unit
        }
        return body
    }

    private fun remaining(now: Instant, endsAt: Instant): String =
        if (now < endsAt && now.plusSeconds(1) > endsAt) "Less than a second left" else timeLeft(now, endsAt)

    // The host can keep exactly the same snapshot for the entire appointment.
    // Update only the attached label, preserving the composer, sheets and controls.
    private fun LinearLayout.timedLine(now: () -> Instant, endsAt: Instant?, add: LinearLayout.(String) -> TextView,
                                       label: (Instant) -> String) {
        val initial = now()
        val status = add(label(initial))
        if (endsAt == null || initial >= endsAt) return
        whileAttached(status) {
            val instant = now()
            val text = label(instant)
            if (status.text.toString() != text) status.text = text
            instant < endsAt
        }
    }

    private fun retireControls(actions: LinearLayout, now: () -> Instant, endsAt: Instant, current: () -> Boolean) {
        whileAttached(actions) {
            val live = now() < endsAt && current()
            if (!live) actions.removeAllViews()
            live
        }
    }

    private fun whileAttached(view: View, refresh: () -> Boolean) {
        val tick = object : Runnable {
            override fun run() {
                if (view.isAttachedToWindow && refresh()) view.postDelayed(this, 1000)
            }
        }
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { view.post(tick) }
            override fun onViewDetachedFromWindow(v: View) { view.removeCallbacks(tick) }
        })
    }
}

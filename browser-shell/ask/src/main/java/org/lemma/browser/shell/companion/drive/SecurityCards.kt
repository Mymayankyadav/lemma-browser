// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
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
        val body = driveCard(context)
        when (event) {
            is DriveTaskEvent.SecurityStatus -> {
                body.line("Security · Review status", true)
                event.participant?.let { participant ->
                    body.timedLine(now, participant.endsAt?.takeIf { participant.active }) { instant ->
                        when {
                            !participant.live(instant) -> "Not active"
                            participant.endsAt == null -> "Active · Until Stop"
                            else -> "Active · ${remaining(instant, participant.endsAt)}"
                        }
                    }
                    body.line("Manage in Participants")
                }
                event.invitation?.let { invite ->
                    body.line("Add Security", true)
                    body.line("Optional · Assessment only")
                    body.line("Receives · Redacted cases only")
                    body.line("Browser access · None")
                    body.line("File access · None")
                    body.line("Can approve · No")
                    body.line("Paste in a separate chat. You'll confirm the connected account and limits before sharing.")
                    if (now() < invite.endsAt && current()) body.control("Copy invitation prompt") {
                        if (current() && now() < invite.endsAt)
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("Security invitation", invite.prompt))
                    }.retireWhen { now() >= invite.endsAt || !current() }
                }
                event.appointment?.let { appointment ->
                    body.line("Confirm Security appointment", true)
                    body.line("Provider · ${appointment.provider}")
                    body.line("Connection · ${appointment.connection}")
                    body.line("Reason · ${appointment.reason}")
                    body.line("Scope · ${appointment.scope.joinToString()}")
                    body.line("Evidence allowed · ${appointment.evidence.joinToString()}")
                    body.timedLine(now, appointment.endsAt) { "Ends · ${remaining(it, appointment.endsAt)}" }
                    body.line("At most 15 minutes; assessment only.")
                    if (appointment.waiting && now() < appointment.endsAt && current()) {
                        val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        body.addView(actions)
                        var sent = false
                        fun press(allow: Boolean) {
                            if (sent || !current() || now() >= appointment.endsAt || !claim()) return
                            sent = true
                            actions.removeAllViews()
                            val status = body.line("Waiting for host")
                            host.confirmAppointment(appointment.ref, allow) { outcome ->
                                Handler(Looper.getMainLooper()).post {
                                    if (body.isAttachedToWindow) status.text =
                                        if (outcome == DecisionOutcome.ACCEPTED) "Host confirmed" else "Appointment not confirmed"
                                }
                            }
                        }
                        actions.control("Decline") { press(false) }
                        actions.control("Unlock to appoint") { press(true) }
                        retireControls(actions, now, appointment.endsAt, current)
                    }
                }
            }
            is DriveTaskEvent.SecurityCase -> return SecurityPreview.view(context, event.preview, host, now, current, claim,
                keepLocal, takeOver, cancel)
            is DriveTaskEvent.Assessment -> {
                body.line("Security assessment", true)
                body.line(assessmentText(event))
                when (assessment(event)) {
                    AssessmentKind.CONCERN -> {
                        event.narrowerProposal?.let { body.line("Narrower proposal · ${it.label}") }
                        if (takeOver != null) body.control("Take over") { if (current()) takeOver() }
                        if (cancel != null) body.control("Cancel") { if (current()) cancel() }
                    }
                    AssessmentKind.OWNER_ONLY -> if (takeOver != null) body.control("Take over") { if (current()) takeOver() }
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
    private fun LinearLayout.timedLine(now: () -> Instant, endsAt: Instant?, label: (Instant) -> String) {
        val initial = now()
        val status = line(label(initial))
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

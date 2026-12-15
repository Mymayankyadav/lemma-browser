// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import org.lemma.browser.shell.companion.validQuestion
import java.time.Instant

/** A task thread is independent of ordinary Ask. All routing uses host participant IDs. */
internal class DriveThread(
    private val context: Context,
    private val binding: DriveTaskCompanionHost,
    private val available: () -> Boolean,
    private val stop: (DriveTaskRef) -> Unit,
) {
    private val state = DriveTaskState()
    private var task: DriveTaskRef? = null
    private var previousEvents: List<DriveTaskEvent> = emptyList()
    private var previousParticipants: List<DriveParticipant> = emptyList()
    private val answered = mutableSetOf<String>()
    private val joins = mutableSetOf<JoinRef>()
    private val recipients = linkedSetOf<ParticipantRef>()
    private var explicitRecipients = false
    private var picking = false
    private var sheet: Dialog? = null
    val cards = driveCard(context)
    val composer = driveCard(context)
    private val destinations = composer.line("")
    private val input = EditText(context).apply {
        hint = "Message task"
        isSaveEnabled = false
        composer.addView(this)
    }
    private val mention = composer.control("@") { pickRole() }
    private val send = composer.control("Send") { send() }

    init {
        composer.control("Participants") { participants() }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s?.endsWith("@") == true && count > 0 && !picking) pickRole()
                refreshRecipients()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun current(): DriveTaskSnapshot? =
        if (!available()) null else runCatching { binding.snapshot() }.getOrNull()?.takeIf { it.task == task }

    private fun currentEvent(event: DriveTaskEvent): Boolean {
        val live = current() ?: return false
        return live.events.count { it.scope.sequence == event.scope.sequence } == 1 &&
            event in live.events && state.accepts(event, live, Instant.now())
    }

    private fun currentParticipants(): List<DriveParticipant> =
        current()?.let { RolePicker.eligible(it.participants, Instant.now()) }.orEmpty()

    private fun routed(): List<DriveParticipant> {
        val live = currentParticipants().filter { it.role != ParticipantRole.SECURITY }
        return if (explicitRecipients) live.filter { it.ref in recipients }
        else live.filter { it.role == ParticipantRole.MAIN }.let { if (it.size == 1) it else emptyList() }
    }

    private fun refreshRecipients() {
        val to = routed()
        destinations.text = if (to.isEmpty()) "Choose who receives your reply."
            else "Your reply goes to ${to.joinToString(" and ") { if (it.role == ParticipantRole.MAIN) "Main" else it.name }}."
        mention.isEnabled = currentParticipants().isNotEmpty()
        val value = input.text.toString()
        send.isEnabled = to.isNotEmpty() && validQuestion(value) && '@' !in value
    }

    private fun pickRole() {
        val list = currentParticipants()
        if (list.isEmpty() || picking) return
        picking = true
        try {
            RolePicker.show(context, list, Instant.now()) { participant ->
                if (participant !in currentParticipants()) return@show
                if (participant.role == ParticipantRole.SECURITY) {
                    // This opens the Security status/case, not a message or grant.
                    showSecurity()
                } else {
                    explicitRecipients = true
                    recipients.add(participant.ref)
                }
                if (input.text.endsWith("@")) input.text.delete(input.length() - 1, input.length())
                refreshRecipients()
            }
        } finally { picking = false }
    }

    private fun showSecurity() {
        val activity = context as? Activity ?: return
        val live = current() ?: return
        val latest = live.events.lastOrNull { (it is DriveTaskEvent.SecurityCase || it is DriveTaskEvent.SecurityStatus) && currentEvent(it) }
        val content = driveCard(context)
        content.line("Security · Review status", true)
        if (latest == null) content.line("No active Security review.")
        else content.line("Security review available in the task thread.")
        sheet?.dismiss()
        sheet = org.lemma.browser.shell.chrome.v12SheetDialog(activity, org.lemma.browser.shell.chrome.V12Tokens.palette(activity),
            "Security", "Close", content, secure = true).also { it.show() }
    }

    private fun send() {
        val live = current() ?: return
        val value = input.text.toString()
        if (!validQuestion(value) || '@' in value) return
        val ids = routed().map { it.ref }
        if (ids.isEmpty()) return
        binding.operations.send(live.task, value, ids, null)
        input.setText("")
        recipients.clear()
        explicitRecipients = false
        refreshRecipients()
    }

    private fun participants() {
        val activity = context as? Activity ?: return
        sheet?.dismiss()
        sheet = ParticipantsSheet.show(activity, currentParticipants(), Instant::now,
            current = { it in currentParticipants() }, revoke = binding.operations::revokeParticipant,
            replaceSecurity = binding.replaceSecurity)
    }

    fun render(snapshot: DriveTaskSnapshot, now: Instant) {
        if (task != snapshot.task) {
            clear()
            task = snapshot.task
        }
        val visible = state.update(snapshot, now)
        val participants = RolePicker.eligible(snapshot.participants, now)
        if (visible != previousEvents || participants != previousParticipants) {
            sheet?.dismiss()
            cards.removeAllViews()
            visible.forEach { event ->
                when (event) {
                    is DriveTaskEvent.Message -> {
                        val author = snapshot.participants.singleOrNull { it.ref == event.from }?.name ?: "You"
                        cards.line(author, true)
                        cards.line(event.text)
                    }
                    is DriveTaskEvent.Report -> cards.addView(ResearchReportCard.view(context, event.report))
                    is DriveTaskEvent.Question -> {
                        val author = snapshot.participants.singleOrNull { it.ref == event.from }
                        if (author != null) cards.addView(QuestionCard.view(context, event, author.name, Instant::now,
                            available = { event.ref !in answered && currentEvent(event) && author in currentParticipants() },
                            answer = { value ->
                                if (currentEvent(event) && author in currentParticipants() && answered.add(event.ref))
                                    binding.operations.send(snapshot.task, value, listOf(author.ref), event.ref)
                            }))
                    }
                    is DriveTaskEvent.Participant -> {
                        event.invitation?.let { cards.addView(WorkerCards.invitation(context, it, Instant::now) { currentEvent(event) }) }
                        event.join?.let { join -> cards.addView(WorkerCards.join(context, join, Instant::now,
                            available = { join.ref !in joins && currentEvent(event) },
                            decide = { allow, done ->
                                if (currentEvent(event) && joins.add(join.ref)) binding.operations.confirmParticipant(join.ref, allow, done)
                                else done(DecisionOutcome.CHANGED)
                            })) }
                    }
                    is DriveTaskEvent.HandOver -> cards.addView(HandOverCard.view(context, event,
                        current = { currentEvent(event) }, stop = { stop(snapshot.task) },
                        takeOver = binding.takeOver?.let { action -> { action(snapshot.task) } }))
                    is DriveTaskEvent.Decision, is DriveTaskEvent.Receipt, is DriveTaskEvent.SecurityStatus,
                    is DriveTaskEvent.SecurityCase, is DriveTaskEvent.Assessment -> Unit
                }
            }
        }
        previousEvents = visible
        previousParticipants = participants
        refreshRecipients()
    }

    fun clear() {
        task = null
        state.clear()
        previousEvents = emptyList()
        previousParticipants = emptyList()
        answered.clear()
        joins.clear()
        recipients.clear()
        explicitRecipients = false
        sheet?.dismiss()
        sheet = null
        cards.removeAllViews()
        input.setText("")
    }
}

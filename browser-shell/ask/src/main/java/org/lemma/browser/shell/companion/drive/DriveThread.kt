// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import org.lemma.browser.approvals.look.*
import org.lemma.browser.shell.R
import org.lemma.browser.shell.omnibox.BrowserChromePreferences
import org.lemma.browser.shell.companion.validQuestion
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** A task thread is independent of ordinary Ask. All routing uses host participant IDs. */
internal class DriveThread(
    private val context: Context,
    private val binding: DriveTaskCompanionHost,
    private val available: () -> Boolean,
    private val stop: (DriveTaskRef) -> Unit,
) {
    private val state = DriveTaskState()
    private val modern = BrowserChromePreferences(context).lineLook
    private var assistant = Assistant.OTHER
    private var task: DriveTaskRef? = null
    private var session: String? = null
    private var previousPart: Int? = null
    private var previousEvents: List<DriveTaskEvent> = emptyList()
    private var previousParticipants: List<DriveParticipant> = emptyList()
    private var previousBindings: List<DriveLiveTab> = emptyList()
    private val decisionPresses = DecisionPresses()
    private val answered = mutableSetOf<String>()
    private val joins = mutableSetOf<JoinRef>()
    private val appointments = mutableSetOf<NominationRef>()
    private val cases = mutableSetOf<CaseRef>()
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
        val people = composer.control("Participants") { participants() }
        if (modern) composer.organizeReply(destinations, input, mention, send, people)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s?.endsWith("@") == true && count > 0 && !picking) pickRole()
                refreshRecipients()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    /** The thread's own sheet takes the window focus that [available] can ask for. */
    private fun present() = available() || sheet?.window?.decorView?.hasWindowFocus() == true

    private fun current(): DriveTaskSnapshot? =
        if (!present()) null else runCatching { binding.snapshot() }.getOrNull()
            ?.takeIf { it.task == task && it.sessionRef == session }

    private fun currentEvent(event: DriveTaskEvent): Boolean =
        current()?.let { state.currentEvent(event, it, Instant.now()) } == true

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
            else "Your reply goes to ${to.joinToString(" and ") { if (modern) it.speaker(context, assistant) else if (it.role == ParticipantRole.MAIN) "Main" else it.name }}."
        mention.isEnabled = currentParticipants().isNotEmpty()
        val value = input.text.toString()
        send.isEnabled = to.isNotEmpty() && validQuestion(value) && '@' !in value
        if (modern) {
            send.alpha = if (send.isEnabled) 1f else .45f
            destinations.lineAppearance(LineTypes.second, LineWords.quiet)
        }
    }

    private fun pickRole() {
        val list = currentParticipants()
        if (list.isEmpty() || picking) return
        picking = true
        sheet?.dismissTaskSheet()
        val picker = chooseRecipient(context, list, Instant.now(), assistant) { participant ->
                if (participant !in currentParticipants()) return@chooseRecipient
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
        sheet = picker
        picker?.setOnDismissListener { picking = false; if (sheet === picker) sheet = null }
        if (picker == null) picking = false
    }

    private fun showSecurity() {
        val activity = context as? Activity ?: return
        val live = current() ?: return
        val latest = live.events.lastOrNull { (it is DriveTaskEvent.SecurityCase || it is DriveTaskEvent.SecurityStatus) && currentEvent(it) }
        val content = if (latest == null) driveCard(context).apply { line("No active Security review.") }
            else securityCard(latest) { sheet?.dismissTaskSheet() }
        sheet?.dismissTaskSheet()
        sheet = (if (modern) activity.taskSheet("Security", content)
            else org.lemma.browser.shell.chrome.v12SheetDialog(activity, org.lemma.browser.shell.chrome.V12Tokens.palette(activity),
                "Security", "Close", content, secure = true)).also { it.show() }
    }

    /** [claimed] closes the sheet that holds the card before the claimed action starts. */
    private fun securityCard(event: DriveTaskEvent, claimed: () -> Unit = {}): LinearLayout {
        fun canAct(): Boolean = currentEvent(event) && when (event) {
            is DriveTaskEvent.SecurityCase -> event.preview.ref !in cases
            is DriveTaskEvent.SecurityStatus -> event.appointment?.ref !in appointments
            else -> true
        }
        fun claim(): Boolean = (canAct() && when (event) {
            is DriveTaskEvent.SecurityCase -> cases.add(event.preview.ref)
            is DriveTaskEvent.SecurityStatus -> event.appointment?.let { appointments.add(it.ref) } ?: false
            else -> false
        }).also { if (it) claimed() }
        val taskRef = event.scope.task
        val caseRef = when (event) {
            is DriveTaskEvent.SecurityCase -> event.preview.ref
            is DriveTaskEvent.Assessment -> event.caseRef
            else -> null
        }
        return SecurityCards.view(context, event, binding.operations, current = ::canAct, claim = ::claim,
            // The preview already claimed the live case before dismissing its own window.
            takeOver = binding.takeOver?.let { run -> {
                if (event is DriveTaskEvent.SecurityCase || currentEvent(event)) run(taskRef)
            } },
            cancel = caseRef?.let { ref -> binding.cancelCase?.let { run -> {
                if (event is DriveTaskEvent.SecurityCase || currentEvent(event)) run(ref)
            } } },
            // The claim has checked the event, and its sheet is closed now.
            keepLocal = caseRef?.let { ref -> binding.keepReviewOnDevice?.let { run -> { run(ref) } } })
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
        sheet?.dismissTaskSheet()
        sheet = ParticipantsSheet.show(activity, currentParticipants(), Instant::now,
            current = { it in currentParticipants() }, revoke = binding.operations::revokeParticipant,
            replaceSecurity = binding.replaceSecurity, assistant = assistant)
    }

    private fun filePage(title: Int, opened: DriveTaskSnapshot,
                         valid: (DriveTaskSnapshot) -> Boolean): TaskFilePage? {
        if (!modern || !binding.enabled || !available() || !cards.isAttachedToWindow ||
            !cards.hasWindowFocus() || opened.liveTabs.lastOrNull()?.profile == TabProfileKind.PRIVATE) return null
        sheet?.dismissTaskSheet()
        lateinit var page: TaskFilePage
        page = TaskFilePage(context, context.getString(title)) {
            sheet === page.dialog && available() && cards.isAttachedToWindow && current()?.let { live ->
                live.task == opened.task && live.sessionRef == opened.sessionRef &&
                    live.generation == opened.generation && live.liveTabs == opened.liveTabs && valid(live)
            } == true
        }
        sheet = page.dialog
        return page
    }

    fun sources() {
        val load = binding.sourceList ?: return
        val opened = current() ?: return
        val page = filePage(R.string.line_task_files_sources, opened) { it.files == opened.files } ?: return
        page.show {
            load(opened, page::current) { lines ->
                if (page.receive()) {
                    if (lines == null) page.failed() else SourceListPage.show(page, lines)
                }
            }
        }
    }

    private fun compare(event: DriveTaskEvent.Decision) {
        val load = binding.versionPair ?: return
        val prior = event.request
        fun verified() = current()?.let { state.decisionSnapshot(event, it, Instant.now()) }
        val opened = verified() ?: return
        val next = TaskFileInputs.replacement(prior, opened, Instant.now()) ?: return
        fun matches() = currentEvent(event) && !decisionPresses.pressed(next) &&
            TaskFileInputs.replacement(prior, verified(), Instant.now()) == next
        if (!matches()) return
        val page = filePage(R.string.line_task_compare_versions, opened) { matches() } ?: return
        val save: (() -> Unit)? = if (next.tier == DecisionTier.SCREEN_LOCK &&
            next.effect in setOf(DecisionEffect.SAVE, DecisionEffect.EXPORT)) {
            {
                if (page.current() && decisionPresses.claim(next, verified(), Instant.now())) {
                    page.dialog.dismissImmediately()
                    binding.operations.decide(next.ref, next.revision, true) { result ->
                        cards.post {
                            if (result != DecisionOutcome.ACCEPTED && cards.isAttachedToWindow &&
                                currentEvent(event) && DecisionBinding.current(next, current() ?: return@post)) {
                                android.widget.Toast.makeText(context, R.string.line_task_files_not_confirmed,
                                    android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        } else null
        page.show {
            load(prior, next, page::current) { pair ->
                if (!page.receive()) pair?.close()
                else if (pair == null || !TaskFileInputs.matches(pair, prior, next)) {
                    pair?.close()
                    page.failed()
                } else VersionCompare.show(page, pair, save)
            }
        }
    }

    fun render(snapshot: DriveTaskSnapshot, now: Instant) {
        if (task != snapshot.task) {
            clear()
            task = snapshot.task
        } else if (session != snapshot.sessionRef || previousBindings.any { old ->
                old.profile == TabProfileKind.PRIVATE &&
                    snapshot.liveTabs.singleOrNull { it.ref == old.ref }?.profile != TabProfileKind.PRIVATE
            }) {
            // A draft or open sheet can still contain text from a retired Private tab.
            clear(retire = false)
        }
        session = snapshot.sessionRef
        val events = state.update(snapshot, now)
        val routes = events.filterIsInstance<DriveTaskEvent.Question>().associateWith {
            RolePicker.questionRoute(it, snapshot, state, now)
        }
        // Only an absent sender ref denotes the Owner. A retired or ambiguous
        // Security ref must never turn into an Owner message on the next render.
        val speakers = snapshot.participants.groupBy { it.ref }.mapValues { (_, matches) ->
            matches.singleOrNull()?.takeUnless { it.role == ParticipantRole.SECURITY }
        }
        val visible = events.filter { event ->
            when (event) {
                is DriveTaskEvent.Question -> routes[event] != null
                is DriveTaskEvent.Message -> event.from == null || speakers[event.from] != null
                else -> true
            }
        }
        val participants = RolePicker.eligible(snapshot.participants, now)
        val finalEvent = visible.lastOrNull() as? DriveTaskEvent.HandOver
        val lastPart = if (modern && finalEvent != null && binding.takeOver != null)
            HandOverCard.lastPart(snapshot, finalEvent, binding.handOverProgress?.invoke(snapshot)) else null
        if (lastPart != previousPart || visible != previousEvents || participants != previousParticipants || snapshot.liveTabs != previousBindings ||
            modern && assistant != snapshot.assistant) {
            assistant = snapshot.assistant
            sheet?.dismissTaskSheet()
            cards.removeAllViews()
            visible.forEach { event ->
                when (event) {
                    is DriveTaskEvent.Message -> {
                        val author = if (event.from == null) "You" else speakers[event.from]?.let {
                            if (modern) it.speaker(context, assistant) else it.name
                        } ?: return@forEach
                        cards.line(author, true)
                        cards.line(event.text).apply {
                            if (modern && event.from == null) {
                                background = context.lineShape(LineFill.tint, 20)
                                val pad = context.lineDp(14)
                                setPadding(pad, pad, pad, pad)
                            }
                        }
                    }
                    is DriveTaskEvent.Report -> cards.addView(ResearchReportCard.view(context, event.report))
                    is DriveTaskEvent.Question -> {
                        val route = routes[event] ?: return@forEach
                        fun canAnswer(): Boolean {
                            val live = current() ?: return false
                            return event.ref !in answered &&
                                RolePicker.questionRoute(event, live, state, Instant.now()) == route
                        }
                        cards.addView(QuestionCard.view(context, event, if (modern) route.author.speaker(context, assistant) else route.author.name, Instant::now,
                            available = ::canAnswer, answer = { value ->
                                if (canAnswer() && answered.add(event.ref)) {
                                    binding.operations.send(event.scope.task, value, route.recipients, event.ref)
                                }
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
                    is DriveTaskEvent.HandOver -> cards.addView(HandOverCard.content(context, event,
                        current = {
                            currentEvent(event) && (event != finalEvent || lastPart == null || current()?.let { live ->
                                HandOverCard.lastPart(live, event, binding.handOverProgress?.invoke(live)) == lastPart
                            } == true)
                        }, stop = if (modern) null else snapshot.taskAction(stop),
                        takeOver = binding.takeOver?.let { snapshot.taskAction(it) },
                        lastPart = lastPart.takeIf { event == finalEvent }))
                    is DriveTaskEvent.Decision -> {
                        val request = event.request
                        val receipt = visible.filterIsInstance<DriveTaskEvent.Receipt>()
                            .filter { it.ref == request.ref && it.revision == request.revision }.singleOrNull()
                        cards.addView(DecisionCard.view(context, request, binding.operations,
                            snapshot = { current()?.let { state.decisionSnapshot(event, it, Instant.now()) } },
                            presses = decisionPresses, receipt = receipt,
                            reviewVersion = {
                                val live = current()
                                if (live != null && currentEvent(event)) {
                                    val latest = live.events.filterIsInstance<DriveTaskEvent.Decision>()
                                        .filter { it.request.ref == request.ref && it.request.revision > request.revision }
                                        .maxByOrNull { it.request.revision }
                                    if (latest != null && currentEvent(latest)) binding.operations.openInInbox(latest.request.ref)
                                }
                            },
                            compareVersions = if (!modern) binding.compareVersions?.let { run ->
                                { if (currentEvent(event)) run(request) }
                            } else if (binding.versionPair != null &&
                                TaskFileInputs.replacement(request, snapshot, now) != null) {
                                { compare(event) }
                            } else null,
                            viewReceipt = if (receipt != null) binding.viewReceipt?.let { run -> { if (currentEvent(receipt)) run(receipt) } } else null,
                            useHere = binding.useHere?.let { run -> { if (currentEvent(event)) run(request) } }))
                    }
                    is DriveTaskEvent.Receipt -> Unit
                    is DriveTaskEvent.SecurityStatus, is DriveTaskEvent.SecurityCase,
                    is DriveTaskEvent.Assessment -> cards.addView(securityCard(event))
                }
            }
        }
        previousPart = lastPart
        previousEvents = visible
        previousParticipants = participants
        previousBindings = snapshot.liveTabs
        refreshRecipients()
    }

    fun clear(retire: Boolean = true) {
        if (retire) {
            task = null
            session = null
            state.clear()
        } else state.discardEvents()
        previousPart = null
        previousEvents = emptyList()
        previousParticipants = emptyList()
        previousBindings = emptyList()
        if (retire) {
            decisionPresses.clear()
            answered.clear()
            joins.clear()
            appointments.clear()
            cases.clear()
        }
        recipients.clear()
        explicitRecipients = false
        sheet?.dismissTaskSheet()
        sheet = null
        cards.removeAllViews()
        input.setText("")
    }
}

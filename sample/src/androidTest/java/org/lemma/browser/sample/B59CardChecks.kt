// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import org.lemma.browser.agent.DriveApproval
import org.lemma.browser.agent.DriveAuditEvent
import org.lemma.browser.agent.DriveMode
import org.lemma.browser.agent.DriveScheduler
import org.lemma.browser.agent.DriveState
import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.StepKind
import org.lemma.browser.agent.StepOutcome
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.approvals.look.displayName
import org.lemma.browser.approvals.BrowserSurfaceOptions
import org.lemma.browser.approvals.BrowserSurfaceTheme
import org.lemma.browser.approvals.DriveActivityLog
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.DriveEndFile
import org.lemma.browser.approvals.DriveGroupPresentation
import org.lemma.browser.approvals.DriveGroupView
import org.lemma.browser.approvals.PersonalDriveNotice
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.driveTaskHeader
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant
import java.util.concurrent.CompletableFuture

/**
 * B59: a restyled card may move and colour its facts, never drop, add or reword one. For each card: the exact lines and
 * the exact buttons, every line drawn and not cut at each width, every button a 48 dp target, and what each press does.
 */
internal object B59CardChecks {
    private val now = Instant.parse("2026-12-14T00:00:00Z")

    fun run(base: Context) {
        for ((width, font) in listOf(320 to 1f, 412 to 1f, 800 to 1f, 320 to 2f)) {
            val context = b50Context(base, width, font)
            for (profile in TabProfileKind.entries) decisions(context, width, profile)
            questions(context, width)
            people(context, width)
            security(context, width)
            personalNotices(context, width)
            setup(context, width)
            tabGroup(context, width)
            stopInTheTabGroup(context, width)
            questionStop(context, width)
        }
        titlesStayInTheTabGroup(base)
    }

    /** The sheet needs a window of its own, so this part takes the activity. */
    fun participants(activity: Activity) {
        val people = listOf(DriveParticipant(ParticipantRef("main"), "Claude", ParticipantRole.MAIN, listOf("Task brief", "Shared tabs"), null),
            DriveParticipant(ParticipantRef("sam"), "Sam", ParticipantRole.SECURITY, emptyList(), now.plusSeconds(900)))
        fun press(label: String, index: Int): List<String> {
            val calls = mutableListOf<String>()
            val sheet = ParticipantsSheet.show(activity, people, { now }, { true }, { calls += "revoke ${it.value}" }, { calls += "replace ${it.value}" }, Assistant.CLAUDE)
            try {
                val root = checkNotNull(sheet.window).decorView
                check(b50Labels(root).containsAll(listOf("Main Claude", "Task brief, Shared tabs", "Until Stop",
                    "Security · Review status", "No access", "15 minutes left"))) { "The sheet shows ${b50Labels(root)}" }
                val controls = b50Views(root).filterIsInstance<Button>().filter { it.text.toString() in listOf("Revoke", "Replace") }.toList()
                check(controls.map { it.text.toString() } == listOf("Revoke", "Revoke", "Replace"))
                controls.filter { it.text.toString() == label }[index].performClick()
            } finally { if (sheet.isShowing) sheet.dismiss() }
            return calls
        }
        check(press("Revoke", 0) == listOf("revoke main"))
        check(press("Revoke", 1) == listOf("revoke sam"))
        check(press("Replace", 0) == listOf("replace sam"))
        val other = ParticipantsSheet.show(activity, people, { now }, { false }, { error("Stale revoke") }, null)
        try {
            val window = checkNotNull(other.window).decorView
            check(Assistant.OTHER.displayName(activity) in b50Labels(window))
            check(b50Labels(window).none { it.contains("Claude") })
            b50Views(window).filterIsInstance<Button>().first { it.text.toString() == "Revoke" }.performClick()
            check(other.isShowing)
        } finally {
            other.dismiss()
        }
    }

    private fun shown(view: View): List<View> = if (view.visibility != View.VISIBLE) emptyList()
        else listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { shown(view.getChildAt(it)) } else emptyList()

    /** [lines] are all texts that are not buttons, in any order; [buttons] are in the order they are reached. */
    private fun exactly(name: String, view: View, width: Int, lines: List<String>, buttons: List<String>) {
        val density = view.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((density * width).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val texts = shown(view).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
        val found = texts.filter { it !is Button && it !is EditText }.map { it.text.toString() }
        check(found.sorted() == lines.sorted()) { "$name shows $found instead of $lines" }
        val controls = texts.filterIsInstance<Button>()
        check(controls.map { it.text.toString() } == buttons) { "$name offers ${controls.map { it.text }} instead of $buttons" }
        for (text in texts) {
            check(text.width > 0 && text.height > 0) { "$name: \"${text.text}\" has no size" }
            val spoken = text.contentDescription?.toString()
            check(spoken == null || text is EditText || text.text.toString() in spoken) { "$name: \"${text.text}\" is spoken as \"$spoken\"" }
            val layout = text.layout
            if (layout != null) check((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 }) { "$name: \"${text.text}\" is cut" }
            layout?.let { listOf(it) }?.let { parts ->
                // What is drawn says the same words. Only a card's time left stands without its "Ends".
                fun words(value: String) = value.split(' ', '·', '\n').filter(String::isNotEmpty)
                val drawn = parts.flatMap { words(it.text.toString()) }
                check(drawn == words(text.text.toString()) || drawn == words(text.text.toString().removePrefix("Ends · "))) {
                    "$name: \"${text.text}\" is drawn as $drawn" }
                check(parts.all { part -> (0 until part.lineCount).all { part.getEllipsisCount(it) == 0 } }) { "$name: \"${text.text}\" is drawn cut" }
                check(parts.all { it.width <= text.width && it.height <= text.height }) { "$name: \"${text.text}\" is drawn outside itself" }
            }
            var parent = text.parent
            var left = text.left
            while (parent is ViewGroup && parent !== view) { left += parent.left; parent = parent.parent }
            check(left >= 0 && left + text.width <= view.width) { "$name: \"${text.text}\" leaves the card" }
        }
        for (button in controls) check(button.height >= (48 * density).toInt() && button.width >= (48 * density).toInt() && button.isEnabled) {
            "$name: ${button.text} is ${button.width} by ${button.height}" }
    }

    private fun decisions(context: Context, width: Int, profile: TabProfileKind) {
        val host = B50FixtureHost()
        val transient = profile == TabProfileKind.PRIVATE
        val scope = DriveEventScope(host.task, 1, transient, "t7", profile, "session")
        fun request(effect: DecisionEffect, tier: DecisionTier) = DecisionRequest(host.task, DecisionRef("d-$effect-$tier"), 1,
            "a".repeat(64), tier, "Send transcript?", "t7", profile, 3, "https://fixture.invalid", "Upload", "transcript.pdf",
            2, "Read once", now.plusSeconds(1500), "Sends this file to the site", transient, effect = effect, fileRef = "file",
            sessionRef = "session")
        val top = "${profile.name} / TAB 7"
        val left = "Ends · 25 minutes left"
        fun snapshot(request: DecisionRequest, vararg more: DriveTaskEvent) = DriveTaskSnapshot(host.task, "Application",
            DriveTaskHeaderState.PausedDecisions(1), sessionRef = "session",
            liveTabs = listOf(DriveLiveTab("t7", profile, 3, request.site, "Upload", mapOf("file" to 2))),
            events = listOf<DriveTaskEvent>(DriveTaskEvent.Decision(scope, request)) + more)
        for (tier in DecisionTier.entries) {
            val request = request(DecisionEffect.SEND, tier)
            val facts = listOf(top, left, "Send transcript?", "To · https://fixture.invalid", "File · transcript.pdf · version 2",
                "Field · Upload", "Access · Read once", "Sends this file to the site")
            val allow = if (tier == DecisionTier.TAP_ONCE) "Allow" else "Unlock to send"
            fun card() = DecisionCard.view(context, request, host, { snapshot(request) }, { now })
            card().let { card ->
                exactly("$profile $tier request", card, width, facts + "Waiting", listOf("Deny", allow, "Open in Inbox"))
                b50Button(card, "Open in Inbox").performClick()
                check(host.inbox.last() == request.ref)
                b50Button(card, "Deny").performClick()
                check(host.decisions.last() == Triple(request.ref, 1, false))
                check(b50Views(card).none { it is Button })
            }
            card().let { card ->
                b50Button(card, allow).performClick()
                check(host.decisions.last() == Triple(request.ref, 1, true))
                exactly("$profile $tier answered request", card, width, facts + "Waiting for host", emptyList())
            }
            val receipt = DriveTaskEvent.Receipt(scope.copy(sequence = 2), request.ref, 1, request.digest, ReceiptState.CONFIRMED,
                request.file, 2, request.site, "receipt")
            var opened = 0
            val confirmed = DecisionCard.view(context, request, host, { snapshot(request, receipt) }, { now }, viewReceipt = { opened++ })
            exactly("$profile $tier receipt", confirmed, width, facts + listOf("Upload confirmed", "transcript.pdf · version 2",
                "https://fixture.invalid", "Approved by you"), listOf("View receipt"))
            b50Button(confirmed, "View receipt").performClick()
            check(opened == 1)
            val gone = DecisionCard.view(context, request, host, { snapshot(request).copy(liveTabs = emptyList()) }, { now })
            check(b50Labels(gone).containsAll(facts) && b50Views(gone).none { it is Button })
        }
        val export = request(DecisionEffect.EXPORT, DecisionTier.SCREEN_LOCK)
        var here = 0
        val exportCard = ExportCard.view(context, export, host, { snapshot(export) }, { now }, DecisionPresses()) { here++ }
        exactly("$profile export", exportCard, width, listOf(top, left, "Keep this file?", "File · transcript.pdf · version 2",
            "Destination · Task workspace", "Expires · In 24 hours", "Chat access · None granted",
            "This copy survives closing tab 7. The page and private chat will not be saved.", "Waiting"),
            listOf("Cancel", "Unlock to save", "Use here", "Open in Inbox"))
        b50Button(exportCard, "Use here").performClick()
        check(here == 1 && host.decisions.none { it.first == export.ref })
        // Only a Personal tab is ever asked about reading.
        if (profile != TabProfileKind.PERSONAL) return
        val read = request(DecisionEffect.READ_ACCESS, DecisionTier.SCREEN_LOCK)
        exactly("$profile read access", ReadAccessCard.view(context, read, host, { snapshot(read) }, { now }, DecisionPresses()), width,
            listOf(top, left, "Read your application?", "Site · https://fixture.invalid", "Access · Read only",
                "Ends · After 15 minutes or Stop", "Uses your Personal profile. Editing, uploads and submission are excluded.", "Waiting"),
            listOf("Deny", "Unlock to allow", "Open in Inbox"))
    }

    private fun questions(context: Context, width: Int) {
        val question = DriveTaskEvent.Question(DriveEventScope(B50FixtureHost().task, 1), "q1", ParticipantRef("main"),
            "Which month should I use for the degree award?", listOf("June", "July"), true, true, now.plusSeconds(180))
        val answers = mutableListOf<String>()
        fun card(event: DriveTaskEvent.Question) = QuestionCard.view(context, event, "Main", { now }, { true }) { answers += it }
        val lines = listOf("Clarification · Main", "3 minutes left", question.question, "No reply leaves this field open.")
        card(question).let { card ->
            exactly("clarification", card, width, lines, listOf("June", "July", "Send answer"))
            check(b50Views(card).filterIsInstance<EditText>().single().hint == "Type another answer")
            b50Button(card, "June").performClick()
            b50Button(card, "July").performClick()
            exactly("chosen clarification", card, width, lines + "Selected: July", listOf("June", "July", "Send answer"))
            check(answers.isEmpty())
            b50Button(card, "Send answer").performClick()
            check(answers == listOf("July"))
            exactly("answered clarification", card, width, lines - "3 minutes left" + "Answer sent", emptyList())
        }
        val choice = question.copy(clarification = false, allowText = false)
        card(choice).let { card ->
            exactly("question", card, width, listOf("Question · Main", "3 minutes left", question.question), listOf("June", "July"))
            b50Button(card, "June").performClick()
            check(answers == listOf("July", "June"))
        }
        exactly("replaced question", card(question.copy(state = QuestionState.REPLACED)), width,
            lines - "3 minutes left" + "Replaced", emptyList())
    }

    private fun people(context: Context, width: Int) {
        val ends = now.plusSeconds(900)
        exactly("worker invitation", WorkerCards.invitation(context, WorkerInvitation("photo", "Portrait.jpg", "One JPEG under 200 KB",
            ends, "Synthetic prompt"), { now }, { true }), width, listOf("Add photo worker", "Role · photo", "Input · Portrait.jpg",
            "Output · One JPEG under 200 KB", "Access · No browser control", "Ends · 15 minutes left"), listOf("Copy invitation prompt"))
        val joins = mutableListOf<Boolean>()
        val join = ParticipantJoin(JoinRef("join"), "Photo worker", "Main", listOf("Portrait.jpg only"), listOf("One cropped image"), ends, true)
        for (allow in listOf(false, true)) {
            val card = WorkerCards.join(context, join, { now }, { true }) { answer, _ -> joins += answer }
            exactly("join", card, width, listOf("Connection found", "Role · Photo worker", "Reports to · Main",
                "Can read · Portrait.jpg only", "Can offer · One cropped image", "Ends · 15 minutes left"), listOf("Decline", "Unlock to add"))
            b50Button(card, if (allow) "Unlock to add" else "Decline").performClick()
        }
        check(joins == listOf(false, true))
        val presses = mutableListOf<String>()
        val event = DriveTaskEvent.HandOver(DriveEventScope(B50FixtureHost().task, 1), listOf("Personal details filled", "Transcript uploaded"),
            "No application has been submitted.")
        val lines = listOf("Draft saved", "Ready for you", "Personal details filled", "Transcript uploaded", "No application has been submitted.",
            "Your turn to check the declaration, submit and handle any fee.")
        val card = HandOverCard.view(context, event, { true }, { presses += "stop" }, { presses += "take" })
        exactly("hand over", card, width, lines, listOf("Stop", "Take over"))
        b50Button(card, "Stop").performClick()
        b50Button(card, "Take over").performClick()
        check(presses == listOf("stop", "take"))
        exactly("hand over without a page", HandOverCard.view(context, event, { true }, {}, null), width, lines, listOf("Stop"))
        exactly("research report", ResearchReportCard.view(context, ResearchReport("Reader", "Compare three programmes", 14, 6)), width,
            listOf("Research report · Reader", "Compare three programmes", "Reported sources 14 pages, 6 sites", "Drive tabs opened 0",
                "Files sent to researcher None", "Source counts come from the chat. Lemma has not opened those pages."), emptyList())
    }

    private fun security(context: Context, width: Int) {
        val host = B50FixtureHost()
        val scope = DriveEventScope(host.task, 1)
        val ends = now.plusSeconds(900)
        fun card(event: DriveTaskEvent, takeOver: (() -> Unit)? = null, cancel: (() -> Unit)? = null, keep: (() -> Unit)? = null) =
            SecurityCards.view(context, event, host, { now }, { true }, { true }, takeOver, cancel, keep)
        exactly("Security invitation", card(DriveTaskEvent.SecurityStatus(scope, invitation = SecurityInvitation("Synthetic prompt", ends))),
            width, listOf("Security · Review status", "Add Security", "Optional · Assessment only", "Receives · Redacted cases only",
                "Browser access · None", "File access · None", "Can approve · No",
                "Paste in a separate chat. You'll confirm the connected account and limits before sharing."), listOf("Copy invitation prompt"))
        val appointment = SecurityAppointment(NominationRef("n"), "Provider A", "Review chat 02", "Check uploads", listOf("Redacted case"),
            listOf("Listed facts"), ends, true)
        for (allow in listOf(false, true)) {
            val view = card(DriveTaskEvent.SecurityStatus(scope, appointment = appointment))
            exactly("appointment", view, width, listOf("Security · Review status", "Confirm Security appointment", "Provider · Provider A",
                "Connection · Review chat 02", "Reason · Check uploads", "Scope · Redacted case", "Evidence allowed · Listed facts",
                "Ends · 15 minutes left", "At most 15 minutes; assessment only."), listOf("Decline", "Unlock to appoint"))
            b50Button(view, if (allow) "Unlock to appoint" else "Decline").performClick()
        }
        check(host.appointments == listOf(NominationRef("n") to false, NominationRef("n") to true))
        val preview = SecurityCasePreview(CaseRef("case"), SecurityGoal.APPLICATION, SecurityOperation.UPLOAD,
            listOf(SecurityObservation.SCOPE_UNCLEAR), SecurityDestination.EXPECTED_SITE, ends, true)
        var kept = 0
        for (label in listOf("I'll review", "Send this case", "Keep review on this device")) {
            val view = card(DriveTaskEvent.SecurityCase(scope, preview), keep = { kept++ })
            exactly("case", view, width, SecurityPreview.fields(preview).map { (name, value) -> "$name · $value" } + listOf("Ask Security?",
                "No names, files or screenshots included.", "Ends · 15 minutes left", "Screen lock required to send this case."),
                listOf("I'll review", "Send this case", "Keep review on this device"))
            b50Button(view, label).performClick()
        }
        check(host.local == listOf(preview.ref) && host.cases == listOf(preview.ref) && kept == 1)
        for (choice in listOf("Take over", "Drop this step")) {
            val called = mutableListOf<String>()
            val offer = card(DriveTaskEvent.SecurityCase(scope, preview),
                takeOver = { called += "Take over" }, cancel = { called += "Drop this step" })
            val take = b50Button(offer, "Take over")
            val drop = b50Button(offer, "Drop this step")
            (if (choice == "Take over") take else drop).performClick()
            take.performClick()
            drop.performClick()
            check(called == listOf(choice))
        }
        check(host.local == listOf(preview.ref) && host.cases == listOf(preview.ref) && kept == 1)
        val presses = mutableListOf<String>()
        val concern = card(DriveTaskEvent.Assessment(scope, AssessmentKind.CONCERN, true, ends, reason = AssessmentReason.EXCESSIVE_DISCLOSURE,
            receivedAt = now, narrowerProposal = SecurityOperation.SAVE), { presses += "take" }, { presses += "cancel" })
        exactly("concern", concern, width, listOf("Security assessment", "Concern · ${AssessmentReason.EXCESSIVE_DISCLOSURE.label}",
            "Narrower proposal · ${SecurityOperation.SAVE.label}"), listOf("Take over", "Cancel"))
        b50Button(concern, "Take over").performClick()
        b50Button(concern, "Cancel").performClick()
        check(presses == listOf("take", "cancel"))
    }

    private fun personalNotices(context: Context, width: Int) {
        val presses = mutableListOf<String>()
        for (pending in listOf(false, true)) for (label in listOf("Stay", "Switch")) {
            val view = PersonalDriveNotice.switchSheet(context, DriveTabProfile.PERSONAL, pending, { presses += "stay" }, { presses += "switch" })
            exactly("Drive tab switch", view, width, listOf("Switch this Drive tab to Private?", "The current page closes. A fresh blank page " +
                "opens in the same tab. Switching profiles does not give Claude permission to read or act.") +
                if (pending) listOf("Cancel the pending upload request.") else emptyList(), listOf("Stay", "Switch"))
            b50Button(view, label).performClick()
        }
        check(presses == listOf("stay", "switch", "stay", "switch"))
        val read = PersonalDriveNotice.readAccess(context, "https://fixture.invalid", { presses += "deny" }, { presses += "unlock" })
        exactly("read notice", read, width, listOf("Allow read access first", "Read your application?", "Site · https://fixture.invalid",
            "Read only", "After 15 minutes or Stop", "Uses your Personal profile. Editing, uploads and submission are excluded.",
            "Screen lock required"), listOf("Deny", "Unlock to allow read"))
        b50Button(read, "Deny").performClick()
        check(presses.last() == "deny")
    }

    private fun setup(context: Context, width: Int) {
        val file = DriveTaskFile(Uri.parse("content://fixture/transcript.pdf"), "transcript.pdf", 42)
        var settings = 0
        val other = DriveTaskSetup.view(context, B50FixtureHost(), { it(file) }, {}, recipient = Assistant.OTHER) { _, _, _ -> error("Nothing was created") }
        check("SHOW YOUR ASSISTANT" in b50Labels(other) && b50Labels(other).none { "CLAUDE" in it || "CHATGPT" in it })
        val root = DriveTaskSetup.view(context, B50FixtureHost(), { it(file) }, { settings++ }, recipient = Assistant.CLAUDE) { _, _, _ -> error("Nothing was created") }
        val fixed = listOf("New task", "TASK", "SHOW CLAUDE", "Research in chat · Public brief only", "TEMPORARY FILES",
            "Files expire in 24 hours. You decide what goes to each site.")
        check(!b50Button(root, "Create task").isEnabled)
        b50Views(root).filterIsInstance<EditText>().first().setText("Prepare application")
        exactly("task setup", root, width, fixed + "19 / 500", listOf("View settings", "Add file or photo", "Create task"))
        b50Button(root, "View settings").performClick()
        check(settings == 1)
        var stops = 0
        val header = driveTaskHeader(context, "Application", DriveTaskHeaderState.PausedTabs(4, 3)) { stops++ }
        exactly("task header", header, width, listOf("Application", "Paused · 4 tabs · 3 private"), listOf("Stop"))
        b50Button(header, "Stop").apply { performClick(); performClick() }
        check(stops == 1)
    }

    private val hidden = "Title from the browser"
    private val tabs = (1..4).map { n ->
        DriveTab("t$n", hidden, true, n == 2, DriveTabIdentity(DriveTabBinding("t$n", 1,
            if (n == 1) DriveTabProfile.PERSONAL else DriveTabProfile.PRIVATE), "root-$n", if (n == 4) "t3" else null), n == 3)
    }

    /** Every string a view shows or gives to TalkBack. */
    private fun spoken(view: View): List<String> = b50Views(view).flatMap {
        sequenceOf((it as? TextView)?.text, (it as? TextView)?.hint, it.contentDescription) }.mapNotNull { it?.toString() }.toList()

    private fun tabGroup(context: Context, width: Int) {
        val calls = mutableListOf<String>()
        val model = DriveGroupPresentation.from("Application", tabs, mapOf("t1" to "Waiting for the transcript", "t2" to "File located"))
        fun view(of: DriveGroupPresentation = model, stop: (() -> Unit)? = null) = DriveGroupView(context, of, { calls += "select $it" }, { calls += "new" }, { calls += "close $it" },
            { calls += "resume $it" }, { calls += "take" }, { calls += "end" }, { calls += "switch $it" }, null, { calls += "chat" },
            stop, "Stop Claude's drive session")
        val fixed = listOf("Application · 4 tabs · 3 Private · 1 Personal", "Paused · Select a tab to inspect it", "Private 2", "Private 4",
            "Opened by tab 3 · Same temporary session", "Drive paused", "Drive activity", "Switching tabs cancels pending input on the old page.")
        fun shows(names: Map<Int, String?>, root: DriveGroupView, first: List<String> = listOf("New Private tab")) {
            fun words(n: Int, badge: String, preview: String?, state: String) = listOfNotNull(badge, names[n], preview, state).joinToString(" · ")
            exactly("tab group", root, width, fixed + listOf(words(1, "Personal 1", null, "Waiting for the transcript"),
                words(2, "Private 2", null, "Selected · File located"), words(3, "Private 3", null, "Loading"), words(4, "Private 4", null, "Ready")),
                first + listOf(words(1, "Personal 1", null, "Waiting for the transcript"), "Close Personal 1",
                    words(2, "Private 2", "Preview hidden", "Selected · File located"), "Close Private 2",
                    words(3, "Private 3", "Preview hidden", "Loading"), "Close Private 3", words(4, "Private 4", "Preview hidden", "Ready"), "Close Private 4",
                    "Switch to Personal", "Close and return to tab 3", "Task chat", "New Private tab · Signed out · No browser memory",
                    "Take over", "Resume tab 2", "End Drive"))
        }
        val root = view()
        shows(emptyMap(), root)
        // With Stop in its heading the group keeps every other fact and control.
        shows(emptyMap(), view(stop = { calls += "stop" }), listOf("New Private tab", "Stop"))
        root.titles(mapOf("t1" to "Graduate application", "t2" to "Admissions · guide\nfor 2027", "t3" to null))
        shows(mapOf(1 to "Graduate application", 2 to "Admissions · guide for 2027"), root)
        // Taking a name away changes every text within the call, before anything is drawn again.
        root.titles(mapOf("t1" to "Graduate application"))
        check(spoken(root).none { "Admissions" in it })
        shows(mapOf(1 to "Graduate application"), root)
        root.titles(emptyMap())
        shows(emptyMap(), root)
        check(spoken(root).none { hidden in it })
        val presses = listOf("New Private tab" to "new", "Close Personal 1" to "close t1", "Close Private 2" to "close t2",
            "Private 3 · Preview hidden · Loading" to "select t3", "Switch to Personal" to "switch t2", "Close and return to tab 3" to "close t4",
            "Task chat" to "chat", "New Private tab · Signed out · No browser memory" to "new", "Take over" to "take", "Resume tab 2" to "resume t2",
            "End Drive" to "end")
        for ((label, call) in presses) {
            calls.clear()
            b50Button(root, label).performClick()
            check(calls == listOf(call)) { "$label did $calls" }
        }
        // The browser refuses to close a task's only tab, so that tab offers no close control.
        val alone = view(DriveGroupPresentation.from("Application", tabs.take(1), emptyMap()))
        check(b50Labels(alone).none { it.startsWith("Close") })
    }

    private fun chrome(context: Context, calls: MutableList<String>): DriveChrome {
        val options = BrowserSurfaceOptions(enabled = true, theme = BrowserSurfaceTheme.DAY, v12 = true, line = true)
        val clock = object : DriveScheduler {
            override fun nowMillis() = 1_000L
            override fun after(delayMillis: Long, action: () -> Unit) = AutoCloseable { }
            override fun dispatch(action: () -> Unit) = action()
        }
        return DriveChrome(context, options.palette(context), clock, { calls += "take" }, { calls += "give" }, { calls += "stop" },
            { _, _ -> false }, { CompletableFuture.completedFuture(null) }, { CompletableFuture.completedFuture(null) }, { calls += "pause $it" })
            .apply { setBrowserSurfaceOptions(options); setTaskAssistant(Assistant.CLAUDE) }
    }

    private fun questionStop(context: Context, width: Int) {
        val calls = mutableListOf<String>()
        val chrome = chrome(context, calls).apply { setTaskAssistant(null) }
        val ask = DriveApproval(128L, StepKind.NAVIGATE, null, "https://test.example",
            true, 1_000L, 121_000L, listOf("https://test.example"))
        chrome.update(DriveState(DriveMode.WAITING_FOR_YOU, approval = ask), "Claude", "Example", 181_000L)
        val density = context.resources.displayMetrics.density
        chrome.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((480 * density).toInt(), View.MeasureSpec.EXACTLY))
        chrome.layout(0, 0, chrome.measuredWidth, chrome.measuredHeight)
        val buttons = shown(chrome).filterIsInstance<Button>()
        val stop = buttons.single { it.text.toString() == "Stop" }
        check(stop.contentDescription == "Stop your assistant's drive session")
        check(stop.width >= (48 * density).toInt() && stop.height >= (48 * density).toInt())
        check(buttons.single { it.text.toString() == "Allow once" }.isEnabled.not())
        check(buttons.single { it.text.toString() == "Block" }.isEnabled.not())
        check(buttons.single { it.text.toString() == "Allow on this site for this session" }.isEnabled.not())
        check(shown(chrome).filterIsInstance<TextView>().none { it.text.contains("Claude") })
        check(calls.isEmpty())
        stop.performClick()
        check(calls == listOf("stop"))
        chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Example", 0L)
        stop.performClick()
        check(calls == listOf("stop"))
    }

    /** The open tab group has its own Stop, which never scrolls away, in place of the paused band. Every other screen keeps the band. */
    private fun stopInTheTabGroup(context: Context, width: Int) {
        val density = context.resources.displayMetrics.density
        val calls = mutableListOf<String>()
        val chrome = chrome(context, calls)
        val many = (1..9).map { tabs[2].copy(id = "t$it", selected = it == 2) }
        chrome.setTaskGroup({ many }, { true }, { true }, { true }, { emptyList() }, { }, canSwitch = { true })
        fun update(mode: DriveMode) {
            chrome.update(DriveState(mode), "Claude", "Application", 1_000L + 600_000L)
            chrome.measure(View.MeasureSpec.makeMeasureSpec((density * width).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((density * 640).toInt(), View.MeasureSpec.EXACTLY))
            chrome.layout(0, 0, chrome.measuredWidth, chrome.measuredHeight)
        }
        fun group() = shown(chrome).filterIsInstance<DriveGroupView>().singleOrNull()
        fun bands() = shown(chrome).count { (it as? TextView)?.text?.toString() == "Claude is paused" }
        /** Every Stop the owner can reach: what lies under the open group is covered by it. */
        fun stops() = shown(group()?.parent?.parent as? View ?: chrome).filterIsInstance<Button>().filter { it.text.toString() == "Stop" }
        fun seen(view: View) = Rect().let { view.getGlobalVisibleRect(it) && it.width() == view.width && it.height() == view.height }

        update(DriveMode.YOU_ARE_DRIVING)
        check(bands() == 1 && stops().size == 1) { "A paused page keeps its band and its Stop" }
        chrome.showTaskGroup()
        update(DriveMode.YOU_ARE_DRIVING)
        val open = checkNotNull(group())
        check(shown(open.parent.parent as View).none { (it as? TextView)?.text?.toString() == "Claude is paused" }) { "The band stands above the open tab group" }
        val stop = stops().single()
        check(stop.contentDescription == "Stop Claude's drive session")
        check(stop.width >= (48 * density).toInt() && stop.height >= (48 * density).toInt()) { "Stop is ${stop.width} by ${stop.height}" }
        check(seen(stop))
        val scroll = shown(open).filterIsInstance<ScrollView>().single()
        check(scroll.height >= chrome.height / 2) { "The heading leaves ${scroll.height} of ${chrome.height} for the tabs" }
        scroll.scrollTo(0, Int.MAX_VALUE)
        check(scroll.scrollY > 0 && seen(stop) && stops().single() === stop) { "Stop leaves with the tabs" }

        // A touch, a key and a TalkBack press each stop once, and none of them counts as taking over.
        fun touch(action: Int) {
            val frame = IntArray(2).also(chrome::getLocationOnScreen)
            val at = IntArray(2).also(stop::getLocationOnScreen)
            val event = MotionEvent.obtain(0, 0, action, (at[0] - frame[0] + stop.width / 2).toFloat(), (at[1] - frame[1] + stop.height / 2).toFloat(), 0)
            chrome.dispatchTouchEvent(event)
            event.recycle()
        }
        calls.clear()
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_UP)
        check(calls == listOf("stop")) { "A touch on Stop did $calls" }
        calls.clear()
        stop.performClick()
        check(calls == listOf("stop")) { "A press of Stop did $calls" }
        calls.clear()
        stop.isFocusableInTouchMode = true
        check(stop.requestFocus())
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) chrome.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ENTER))
        check(calls == listOf("stop")) { "Enter on Stop did $calls" }

        // While the task waits for the owner the band says so, and its Stop is the only one.
        update(DriveMode.YOUR_TURN)
        check(checkNotNull(group()).let { group -> shown(group).none { (it as? Button)?.text?.toString() == "Stop" } } && stops().size == 1)
        update(DriveMode.YOU_ARE_DRIVING)
        check(stops().size == 1 && shown(checkNotNull(group())).any { it === stops().single() })
        check(chrome.dismissSheet() && group() == null)
        update(DriveMode.YOU_ARE_DRIVING)
        check(bands() == 1 && stops().size == 1) { "The band does not come back when the tab group closes" }
        calls.clear()
        chrome.setPausedAside(true)
        update(DriveMode.YOU_ARE_DRIVING)
        val resume = shown(chrome).filterIsInstance<Button>().single { it.text.toString() == "Carry on" }
        check(calls.isEmpty() && stops().size == 1 && seen(stops().single())) { "Returning must not restart a paused task" }
        resume.performClick()
        check(calls == listOf("give")) { "Only an explicit Carry on may give back the task" }
        update(DriveMode.DRIVING)
        resume.performClick()
        check(calls == listOf("give") && stops().size == 1) { "A stale action must have no authority" }
        update(DriveMode.YOU_ARE_DRIVING)
        check(shown(chrome).filterIsInstance<Button>().none { it.text.toString() == "Carry on" })
        chrome.showTaskGroup()
        chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Application", 0L)
        check(group() == null && stops().isEmpty()) { "One Stop ends the group and every other Stop" }
    }

    /** The names are given to the open tab group alone. The rest of the task's surface, its audit and its callbacks never get them. */
    private fun titlesStayInTheTabGroup(context: Context) {
        val name = "Admissions guide"
        val audit = mutableListOf<DriveAuditEvent>()
        val calls = mutableListOf<String>()
        val chrome = chrome(context, calls)
        val log = DriveActivityLog { audit += it }
        chrome.setDriveActivityLog(log)
        log.record(DriveAuditEvent(StepKind.READ_MAP, "t2", "https://fixture.invalid", StepOutcome.APPLIED))
        chrome.setTaskGroup({ tabs }, { calls += "select $it"; true }, { calls += "new"; true }, { calls += "close $it"; true },
            { listOf(DriveEndFile("transcript.pdf", System.currentTimeMillis() + 3_600_000L)) }, { calls += "chat" }, canSwitch = { true })
        fun groups() = b50Views(chrome).filterIsInstance<DriveGroupView>().toList()
        for (label in listOf("Private 3 · $name · Preview hidden · Loading", "Close Private 4", "New Private tab", "Task chat", "Take over", "Resume tab 2")) {
            chrome.update(DriveState(DriveMode.YOU_ARE_DRIVING), "Claude", "Application", 1_000L + 600_000L)
            chrome.showTaskGroup()
            val group = groups().single()
            check(spoken(chrome).none { name in it }) { "A new tab group starts without names" }
            group.titles(tabs.associate { it.id to name })
            check(spoken(group).count { name in it } >= 8)
            b50Button(chrome, label).performClick()
            check(groups().isEmpty() && spoken(chrome).none { name in it }) { "$label left a name behind" }
        }
        chrome.showTaskGroup()
        groups().single().titles(tabs.associate { it.id to name })
        b50Button(chrome, "End Drive").performClick()
        b50Button(chrome, "Close 3 Private tabs").performClick()
        chrome.update(DriveState(DriveMode.STOPPED), "Claude", "Application", 0L)
        check("No browser access is active." in b50Labels(chrome) && spoken(chrome).none { name in it })
        check((calls + audit.map { it.toString() }).none { name in it })
        check(calls.containsAll(listOf("select t3", "close t4", "new", "chat", "give", "stop")))
    }
}

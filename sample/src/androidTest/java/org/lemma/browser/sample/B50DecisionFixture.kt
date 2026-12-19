// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

class B50DecisionFixture : GuardedBrowserFixtureTest() {
    fun testTrustedCardTiersReceiptsAndClosedPrivateTab() {
        instrumentation.runOnMainSync {
            val now = Instant.parse("2026-12-14T00:00:00Z")
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(instrumentation.targetContext, width, font)
                val host = B50FixtureHost()
                for (tier in DecisionTier.entries) {
                    val profile = if (tier == DecisionTier.TAP_ONCE) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
                    val transient = profile == TabProfileKind.PRIVATE
                    val scope = DriveEventScope(host.task, 1, transient, "t1", profile, "session")
                    val request = DecisionRequest(host.task, DecisionRef("decision-${tier.name}"), 1, "a".repeat(64), tier,
                        "Send transcript?", "t1", profile, 3, "https://fixture.invalid", "Upload", "transcript.pdf",
                        1, null, now.plusSeconds(60), "Sends this file to the site", transient,
                        fileRef = "file", sessionRef = "session")
                    val event = DriveTaskEvent.Decision(scope, request)
                    val tab = DriveLiveTab("t1", profile, 3, request.site, "Upload", mapOf("file" to 1))
                    var snapshot = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedDecisions(1),
                        sessionRef = "session", liveTabs = listOf(tab), events = listOf(event))
                    val presses = DecisionPresses()
                    fun card() = DecisionCard.view(context, request, host, { snapshot }, { now }, presses)
                    val view = card()
                    b50Layout(view, width)
                    val label = if (tier == DecisionTier.TAP_ONCE) "Allow" else "Unlock to send"
                    val allow = b50Button(view, label)
                    check(b50Button(view, "Deny").isEnabled)
                    b50Button(view, "Open in Inbox").performClick()
                    allow.performClick()
                    allow.performClick()
                    check(host.decisions.count { it.first == request.ref } == 1)
                    check("Upload confirmed" !in b50Labels(view))
                    val receipt = DriveTaskEvent.Receipt(scope.copy(sequence = 2), request.ref, 1, request.digest,
                        ReceiptState.CONFIRMED, request.file, 1, request.site, "site-receipt")
                    snapshot = snapshot.copy(events = listOf(event, receipt))
                    val confirmed = card()
                    check("Upload confirmed" in b50Labels(confirmed))
                    check(b50Views(confirmed).filterIsInstance<Button>().none { it.text == label || it.text == "Deny" })
                    snapshot = snapshot.copy(liveTabs = emptyList(), events = listOf(event))
                    check(b50Views(DecisionCard.view(context, request, host, { snapshot }, { now })).none { it is Button })
                }
            }
        }
    }

    fun testOrdinaryYesDoesNotDecideAWaitingRequest() {
        val test = instrumentation
        val host = B50FixtureHost()
        val main = DriveParticipant(ParticipantRef("main"), "Claude", ParticipantRole.MAIN, listOf("Task brief"), null)
        val tab = DriveLiveTab("t6", TabProfileKind.PRIVATE, 3, "https://fixture.invalid", "Upload", mapOf("file" to 1))
        val scope = DriveEventScope(host.task, 1, true, tab.ref, tab.profile, "session")
        val request = DecisionRequest(host.task, DecisionRef("waiting-request"), 1, "c".repeat(64), DecisionTier.TAP_ONCE,
            "Send this transcript?", tab.ref, tab.profile, tab.version, tab.site, tab.field, "transcript.pdf",
            1, null, Instant.now().plusSeconds(120), "Share this transcript", true,
            fileRef = "file", sessionRef = scope.sessionRef)
        val decision = DriveTaskEvent.Decision(scope, request)
        var snapshot = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedDecisions(1),
            sessionRef = scope.sessionRef, participants = listOf(main), liveTabs = listOf(tab), events = listOf(decision))
        b50WithTask(test, activity, host, { snapshot }) { wrapper ->
            fun waiting(): Boolean {
                val labels = b50Labels(wrapper)
                return request.title in labels && "Waiting" in labels && listOf("Allow", "Deny").all { action ->
                    b50Views(wrapper).filterIsInstance<Button>().any { it.isShown && it.isEnabled && it.text.toString() == action }
                }
            }
            b50Await(test, "waiting request beside the ordinary composer") {
                waiting() && "Your reply goes to Main." in b50Labels(wrapper)
            }
            B34CompanionFixture.onUi(test) {
                val input = b50Views(wrapper).filterIsInstance<EditText>().single {
                    it.isShown && it.hint?.toString() == "Message task"
                }
                input.setText("yes")
                val send = b50Views(wrapper).filterIsInstance<Button>().single { it.isShown && it.text.toString() == "Send" }
                check(send.isEnabled && send.performClick())
                val sent = host.messages.single()
                check(sent == Triple("yes", listOf(main.ref), null))
                check(input.text.isEmpty() && host.decisions.isEmpty() && waiting())
                // Echo the actual host message. Re-rendering chat must also leave the request waiting.
                val echo = DriveTaskEvent.Message(scope.copy(sequence = 2), null, sent.first)
                snapshot = snapshot.copy(events = listOf(decision, echo))
            }
            b50Await(test, "ordinary message alongside the still-actionable request") {
                "yes" in b50Labels(wrapper) && waiting()
            }
            B34CompanionFixture.onUi(test) {
                check(host.messages.size == 1 && host.decisions.isEmpty() && host.inbox.isEmpty())
                check(waiting() && "Upload confirmed" !in b50Labels(wrapper))
            }
        }
    }

    fun testClosingPrivateTabRemovesMountedDecisionAndReceipt() {
        val test = instrumentation
        val host = B50FixtureHost()
        val tab = DriveLiveTab("t7", TabProfileKind.PRIVATE, 3, "https://fixture.invalid", "Upload", mapOf("file" to 1))
        val scope = DriveEventScope(host.task, 1, true, tab.ref, tab.profile, "session")
        val request = DecisionRequest(host.task, DecisionRef("private-request"), 1, "b".repeat(64), DecisionTier.TAP_ONCE,
            "Send private transcript?", tab.ref, tab.profile, tab.version, tab.site, tab.field, "private-record.pdf",
            1, null, Instant.now().plusSeconds(120), "Share this private record", true,
            fileRef = "file", sessionRef = scope.sessionRef)
        val decision = DriveTaskEvent.Decision(scope, request)
        val receipt = DriveTaskEvent.Receipt(scope.copy(sequence = 2), request.ref, request.revision, request.digest,
            ReceiptState.CONFIRMED, request.file, request.fileVersion, request.site, "private-receipt")
        val plan = DriveTaskEvent.Message(DriveEventScope(host.task, 3), null, "Keep this task open")
        var snapshot = DriveTaskSnapshot(host.task, "Application", DriveTaskHeaderState.PausedDecisions(1),
            sessionRef = scope.sessionRef, liveTabs = listOf(tab), events = listOf(decision, plan))
        b50WithTask(test, activity, host, { snapshot }) { wrapper ->
            b50Await(test, "mounted Private request") {
                b50Labels(wrapper).containsAll(listOf(plan.text, request.title, "PRIVATE / TAB 7", "Allow", "Deny"))
            }
            B34CompanionFixture.onUi(test) {
                val allow = b50Views(wrapper).filterIsInstance<Button>().single { it.isShown && it.text.toString() == "Allow" }
                check(allow.performClick() && host.decisions.single() == Triple(request.ref, request.revision, true))
                snapshot = snapshot.copy(events = listOf(decision, receipt, plan))
            }
            val privateLabels = listOf(request.title, "PRIVATE / TAB 7", "File · private-record.pdf · version 1",
                request.consequence, "Upload confirmed", "Approved by you", "private-record.pdf · version 1", request.site)
            b50Await(test, "mounted confirmation and receipt details") { b50Labels(wrapper).containsAll(privateLabels) }
            val oldViews = B34CompanionFixture.onUi(test) {
                val mounted = b50Views(wrapper).filterIsInstance<TextView>().filter { it.text.toString() in privateLabels }.toList()
                check(mounted.all { it.isAttachedToWindow })
                // Keep the old events in the snapshot. The tab closure alone must remove them.
                snapshot = snapshot.copy(liveTabs = emptyList())
                mounted
            }
            b50Await(test, "Private request and receipt removed from the same live task") {
                val labels = b50Labels(wrapper)
                plan.text in labels && oldViews.none { it.isAttachedToWindow } && labels.none { text ->
                    text in privateLabels || text.contains(request.site) || text.contains("private-record.pdf")
                }
            }
            B34CompanionFixture.onUi(test) {
                check(b50Views(wrapper).filterIsInstance<Button>().none { it.text.toString() in setOf("Allow", "Deny", "Open in Inbox") })
                check(host.decisions.size == 1)
            }
        }
    }
}

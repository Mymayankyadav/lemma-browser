// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.widget.Button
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
}

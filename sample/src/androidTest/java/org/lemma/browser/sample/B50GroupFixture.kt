// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.tabs.*
import org.lemma.browser.approvals.*

class B50GroupFixture : GuardedBrowserFixtureTest() {
    fun testGroupAndDriveEndSheetAtPhoneAndTablet() {
        instrumentation.runOnMainSync {
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(instrumentation.targetContext, width, font)
                val tabs = (1..4).map { n ->
                    DriveTab("t$n", "Private title must stay hidden", true, n == 2,
                        DriveTabIdentity(DriveTabBinding("t$n", 1, if (n == 1) DriveTabProfile.PERSONAL else DriveTabProfile.PRIVATE),
                            "root-$n", if (n == 4) "t3" else null), n == 3)
                }
                val model = DriveGroupPresentation.from("Application", tabs,
                    mapOf("t1" to "Waiting for the transcript", "t2" to "File located", "t3" to "Loading journal index"))
                val actions = mutableListOf<String>()
                val root = DriveGroupView(context, model, { actions += "select:$it" }, { actions += "new" },
                    { actions += "close:$it" }, { actions += "resume:$it" }, { actions += "take" }, { actions += "end" })
                b50Layout(root, width)
                val labels = b50Labels(root)
                check(labels.containsAll(listOf("Application · 4 tabs · 3 Private · 1 Personal",
                    "Paused · Select a tab to inspect it", "Private 2 · Preview hidden · Selected · File located",
                    "Opened by tab 3 · Same temporary session", "Switching tabs cancels pending input on the old page.")))
                check(labels.none { it.contains("Private title must stay hidden") })
                b50Button(root, "Private 2 · Preview hidden · Selected · File located").performClick()
                b50Button(root, "Close and return to tab 3").performClick()
                b50Button(root, "New Private tab · Signed out · No browser memory").performClick()
                b50Button(root, "Resume tab 2").performClick()
                b50Button(root, "End Drive").performClick()
                check(actions == listOf("select:t2", "close:t4", "new", "resume:t2", "end"))
                val end = DriveEndSheet.view(context, 3, { actions += "closed" }, { actions += "chat" })
                b50Layout(end, width)
                check(b50Labels(end).any { it.contains("Pending Private requests are cancelled.") })
                val close = b50Button(end, "Close 3 Private tabs")
                close.performClick()
                close.performClick()
                check(actions.count { it == "closed" } == 1)
                val finished = DriveEndSheet.finished(context, listOf(DriveEndFile("transcript.pdf", 23 * 60 * 60_000L)), 0) { actions += "chat" }
                check(b50Labels(finished).containsAll(listOf("No browser access is active.", "transcript.pdf · 23 hours left")))
                b50Button(finished, "Open task chat").performClick()
                check(actions.last() == "chat")
            }
        }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import org.lemma.browser.agent.DriveTab
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabIdentity
import org.lemma.browser.agent.tabs.DriveTabProfile

object B50GroupTest {
    @JvmStatic fun main(args: Array<String>) {
        val tabs = (1..4).map { number ->
            val kind = if (number == 1) DriveTabProfile.PERSONAL else DriveTabProfile.PRIVATE
            DriveTab("t$number", "Never expose this private title", true, number == 2,
                DriveTabIdentity(DriveTabBinding("t$number", 1, kind), "fixture-$number",
                    if (number == 4) "t3" else null), number == 3)
        }
        val model = DriveGroupPresentation.from("Application", tabs,
            mapOf("t1" to "Waiting for the transcript", "t2" to "File located", "t3" to "Loading journal index"))
        check(model.heading == "Application · 4 tabs · 3 Private · 1 Personal")
        check(model.rows.map { it.badge } == listOf("Personal 1", "Private 2", "Private 3", "Private 4"))
        check(model.rows.drop(1).all { it.preview == "Preview hidden" })
        check(model.rows[1].state == "Selected · File located")
        check(model.rows[2].state == "Loading journal index")
        check(model.rows[3].state == "Ready")
        check(!model.toString().contains("Never expose"))
        check(DriveEndFile("file", 23 * 60 * 60_000L).remaining(0) == "23 hours left")
        check(DriveEndFile("file", 1L).remaining(1L) == null)
    }
}

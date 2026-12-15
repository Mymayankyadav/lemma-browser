// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.lemma.browser.agent.*
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.PersonalDriveNotice
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A held native transport must not dispatch after Switch, while Stay leaves it untouched. */
class B52SwitchFixture : GuardedBrowserFixtureTest() {
    fun testStayKeepsPendingUploadAndSwitchCancelsWithoutSending() {
        val test = instrumentation
        val activity = getActivity()
        val gate = CompletableFuture<GuardLease>()
        val entered = CompletableFuture<Unit>()
        var hold = false
        var cancelled = 0
        var filesSent = 0
        var stays = 0
        var switched = 0
        val lease = object : GuardLease {
            override fun finish(): CompletableFuture<Boolean> {
                filesSent++
                return CompletableFuture.completedFuture(true)
            }
            override fun cancel() { cancelled++ }
        }
        B48HardSitesFixture.Seat(activity, test, URI("http://127.0.0.1:8765/b48-react.html"),
            setOf(8765), taskTabs = true,
            gate = { if (hold) { entered.complete(Unit); gate } else CompletableFuture.completedFuture(lease) },
            personalHandoff = { _, session, _ -> session.close() },
        ).use { seat ->
            seat.start()
            val before = test.onUi { checkNotNull(seat.browser.currentTabBinding()) }
            val map = seat.awaitMap { snapshot -> seat.entries(snapshot).any { it.optString("name") == "Add one" } }
            val click = DriveStep.Click(seat.ref(map, "Add one"))
            test.onUi { hold = true }
            val pending = test.onUi { seat.runner.runBound(listOf(BoundDriveStep(click, before))) }
            entered.get(10, TimeUnit.SECONDS)
            check(!pending.isDone)
            test.onUi {
                val stay = PersonalDriveNotice.switchSheet(activity, DriveTabProfile.PRIVATE, true,
                    { stays++ }, { error("Stay must not switch") })
                check(b50Labels(stay).contains("Cancel the pending upload request."))
                b50Button(stay, "Stay").performClick()
                check(seat.browser.currentTabBinding() == before)
                check(seat.runner.state.mode == DriveMode.DRIVING)
            }
            check(stays == 1 && !pending.isDone && cancelled == 0 && filesSent == 0)
            test.onUi {
                val sheet = PersonalDriveNotice.switchSheet(activity, DriveTabProfile.PRIVATE, true,
                    { error("Switch must not stay") }, {
                        switched++
                        seat.runner.pause(PauseReason.TAKE_OVER)
                        check(seat.browser.switchOwnerProfile(before.tabRef, DriveTabProfile.PERSONAL))
                    })
                b50Button(sheet, "Switch").performClick()
                check(seat.browser.currentTabBinding()?.profile == DriveTabProfile.PERSONAL)
                check(seat.browser.currentTabBinding()?.tabVersion != before.tabVersion)
            }
            gate.complete(lease)
            check(pending.get(10, TimeUnit.SECONDS).single().outcome != StepOutcome.APPLIED)
            check(filesSent == 0) { "A cancelled pending transport sent a file" }
            check(cancelled > 0 && switched == 1)
            test.onUi {
                check(seat.runner.giveBack())
                val stale = seat.runner.runBound(listOf(BoundDriveStep(click, before)))
                    .get(10, TimeUnit.SECONDS).single()
                check(stale.code == "stale_tab" && stale.outcome == StepOutcome.BLOCKED)
            }
        }
    }

    fun testSheetReadCardAndPersonalEndSummary() {
        val test = instrumentation
        test.runOnMainSync {
            for ((width, font) in listOf(320 to 1f, 800 to 1f, 320 to 2f)) {
                val context = b50Context(test.targetContext, width, font)
                var requested = 0
                val read = PersonalDriveNotice.readAccess(context, "https://fixture.invalid",
                    {}, { requested++ })
                b50Layout(read, width)
                check(b50Labels(read).containsAll(listOf(
                    "Read only", "After 15 minutes or Stop", "Screen lock required",
                    "Uses your Personal profile. Editing, uploads and submission are excluded.",
                )))
                b50Button(read, "Unlock to allow read").performClick()
                check(requested == 1)
                val personal = org.lemma.browser.approvals.DriveGroupRow("t1", "1", DriveTabProfile.PERSONAL,
                    true, false, null, null)
                val end = org.lemma.browser.approvals.DriveEndSheet.view(context, 2, {}, {}, listOf(personal))
                b50Layout(end, width)
                check(b50Labels(end).containsAll(listOf(
                    "Your Personal application stays open.", "Personal 1 · Stays open in Personal · No Drive control",
                )))
            }
        }
    }
}

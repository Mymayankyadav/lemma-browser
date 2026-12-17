// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lemma.browser.shell.profiles.PendingAdmission
import org.lemma.browser.shell.profiles.SwitchAdmission
import org.lemma.browser.shell.profiles.SwitchDestination
import org.lemma.browser.shell.profiles.SwitchVote
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.profiles.decodePersonalProfile

/** Binder ingress, the deadline and UI cleanup are scheduled independently of each other. */
class B49SwitchOwnerTest {
    @get:Rule val folder = TemporaryFolder()
    private val profile = TabProfile("tab-5", TabProfileKind.PERSONAL, 3, "tab-1", 1, "personal")

    private class Decision(val deadline: Long, finish: (Boolean) -> Unit) {
        val admission = SwitchAdmission(UUID.randomUUID().toString(), deadline)
        val ui = ConcurrentLinkedQueue<Runnable>()
        var now = deadline - 7
        lateinit var timer: Runnable
        var cancelled = false
        val owner = PendingAdmission(admission, finish, { now }, { ui.add(it) }, {
            assertSame(timer, it)
            cancelled = true
        })

        fun begin() {
            assertTrue(owner.start { task, delay ->
                assertEquals(7L, delay)
                timer = task
                true
            })
            assertSame(owner, PendingAdmission.find(admission.id))
        }

        fun drain() {
            assertEquals(1, ui.size)
            assertSame(owner, PendingAdmission.find(admission.id))
            ui.remove().run()
            assertTrue(cancelled)
            assertTrue(ui.isEmpty())
            assertNull(PendingAdmission.find(admission.id))
            assertFalse(owner.take(true))
            timer.run()
            assertTrue(ui.isEmpty())
        }
    }

    private fun recreate(publish: Boolean, closeAgain: Boolean, expire: Boolean, slowCleanup: Boolean) {
        val file = File(folder.root, UUID.randomUUID().toString())
        var identities = 0
        fun open() = PersonalTabStore(file, "https://example.invalid/", restoreSwitchProfile = {
            assertEquals(profile, decodePersonalProfile(it.profileRecord))
            identities++
        })
        val old = open()
        val original = ManualTabs(retainLastTab = true, save = old::save)
        original.initialize()
        val id = original.snapshot.selected!!
        original.remember(id, "https://example.invalid/book")
        val before = original.snapshot.tabs.single()
        val pending = Decision(120_000L) { error("The destroyed tray must never receive settlement") }
        assertTrue(original.holdForSwitch(id, pending.admission, profile))
        pending.begin()
        val heldRevision = original.snapshot.revision
        if (slowCleanup) assertTrue(pending.owner.take(true))
        old.leaveSwitch(pending.admission.id)
        old.close()

        val current = open()
        val held = checkNotNull(current.load())
        assertEquals(heldRevision, held.revision)
        assertNotNull(held.switchRecovery)
        assertFalse(held.tabs.any { it.id == id })
        assertEquals(0, identities)
        val replacement = ManualTabs(held, true, current::save)
        var deliveries = 0
        assertTrue(current.followSwitch(replacement) {
            assertTrue(it)
            deliveries++
        })
        assertThrows(IOException::class.java) { replacement.open() }
        // A stale close cannot take ownership back from the replacement.
        old.leaveSwitch(pending.admission.id)
        if (closeAgain) {
            current.leaveSwitch(pending.admission.id)
            current.close()
        }
        if (expire || slowCleanup) {
            pending.now = pending.deadline
            pending.timer.run()
            assertFalse(pending.owner.take(true))
        } else assertEquals(publish, pending.owner.take(publish))
        assertEquals(held, open().load())
        pending.drain()
        val after = checkNotNull(open().load())
        assertEquals(heldRevision + 1, after.revision)
        assertNull(after.switchRecovery)
        assertTrue(after.recentlyClosed.isEmpty())
        assertEquals(if (closeAgain) 0 else 1, deliveries)
        if (!closeAgain) {
            assertEquals(after, replacement.snapshot)
            assertFalse(replacement.switchPending)
        }
        assertEquals(if (publish) 0 else 1, identities)
        assertEquals(1, after.tabs.count { it.id == id } + (if (publish) 1 else 0))
        if (!publish) {
            assertEquals(listOf(before), after.tabs)
            assertEquals(id, after.selected)
        }
        assertEquals(after, open().load())
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
    }

    @Test fun recreationAfterVoteKeepsOneOwnerOnPublicationAndOnRejection() {
        for (closed in listOf(false, true)) for (published in listOf(false, true)) {
            recreate(published, closed, expire = false, slowCleanup = false)
        }
    }

    @Test fun recreatedOwnerRestoresExpiryAndNeverReversesACommitAwaitingSlowCleanup() {
        for (closed in listOf(false, true)) {
            recreate(false, closed, expire = true, slowCleanup = false)
            recreate(true, closed, expire = false, slowCleanup = true)
        }
    }

    @Test fun aSilentLiveReceiverExpiresAtEachOriginalDeadline() {
        for (deadline in listOf(10_000L, 120_000L)) {
            val results = mutableListOf<Boolean>()
            val pending = Decision(deadline) { results.add(it) }
            pending.begin()
            pending.now = deadline
            pending.timer.run()
            assertFalse(pending.owner.take(true))
            pending.drain()
            assertEquals(listOf(false), results)
        }
    }

    @Test fun closingAnEphemeralSourceReleasesItsPageAndDoesNotLeaveAStaleVote() {
        for (accepted in listOf(false, true)) {
            val decision = Decision(10_000L) { error("The closed page cannot receive queued work") }
            decision.begin()
            if (accepted) assertTrue(decision.owner.take(true))
            decision.owner.releasePage()
            assertFalse(decision.owner.take(true))
            decision.drain()
        }
    }

    @Test fun commitAndExpiryAtTheSameInstantHaveOneOutcome() {
        for (deadline in listOf(10_000L, 120_000L)) {
            val results = mutableListOf<Boolean>()
            val pending = Decision(deadline) { results.add(it) }
            pending.begin()
            pending.now = deadline
            val ready = CyclicBarrier(2)
            val timer = thread { ready.await(); pending.timer.run() }
            ready.await()
            assertFalse(pending.owner.take(true))
            timer.join()
            pending.drain()
            assertEquals(listOf(false), results)
        }
    }

    @Test fun receiverDeathBeforeCommitRestoresButDeathAndTimerAfterYesCannotUndoPublication() {
        for (deathFirst in listOf(true, false)) {
            val results = mutableListOf<Boolean>()
            val pending = Decision(10_000L) { results.add(it) }
            pending.begin()
            if (deathFirst) pending.owner.take(false)
            assertEquals(!deathFirst, pending.owner.take(true))
            pending.owner.take(false)
            pending.now = pending.deadline
            pending.timer.run()
            assertTrue(results.isEmpty())
            pending.drain()
            assertEquals(listOf(!deathFirst), results)
        }
    }

    @Test fun destinationAsksOnlyAfterPreparationAndPublishesOnlyOnYesInTheSameCall() {
        for (outcome in listOf("yes", "late", "failed", "cancelled", "died")) {
            val settled = mutableListOf<Boolean>()
            val pending = Decision(120_000L) { settled.add(it) }
            pending.begin()
            val destination = ManualTabs(retainLastTab = false)
            val before = destination.snapshot
            var vote: SwitchVote? = null
            val receiver = SwitchDestination(pending.deadline, { pending.deadline - 1 }) { vote = it; true }
            val events = mutableListOf<String>()
            assertTrue(receiver.admit {
                val home = checkNotNull(destination.reserveSwitchHome(null))
                val publish: ((() -> Boolean)?) -> Boolean = { commit ->
                    val result = destination.commitSwitchHome(home, commit) {
                        events.add("prepared")
                        if (outcome == "cancelled") destination.cancelSwitchHome()
                        true
                    }
                    events.add(if (result) "published" else "rolled back")
                    result
                }
                publish
            })
            if (outcome == "died") pending.owner.take(false)
            if (outcome == "late") {
                pending.now = pending.deadline
                pending.timer.run()
            }
            vote!! { ready ->
                assertSame(before, destination.snapshot)
                if (ready) events.add("commit")
                if (outcome == "failed") false else pending.owner.take(ready)
            }
            assertFalse(destination.switchPending)
            assertEquals(if (outcome == "yes") 2 else 1, destination.snapshot.tabs.size)
            assertEquals(buildList {
                add("prepared")
                if (outcome != "cancelled") add("commit")
                add(if (outcome == "yes") "published" else "rolled back")
            }, events)
            pending.now = pending.deadline
            pending.timer.run()
            assertTrue(settled.isEmpty())
            pending.drain()
            assertEquals(listOf(outcome == "yes"), settled)
        }
    }
}

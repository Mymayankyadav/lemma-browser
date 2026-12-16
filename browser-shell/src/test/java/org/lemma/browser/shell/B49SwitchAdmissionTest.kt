// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.SwitchAttempt
import org.lemma.browser.shell.profiles.SwitchAdmission
import org.lemma.browser.shell.profiles.SwitchDestination
import org.lemma.browser.shell.profiles.SwitchReply
import org.lemma.browser.shell.profiles.RequestCommit
import org.lemma.browser.shell.profiles.SwitchSource
import org.lemma.browser.shell.profiles.SwitchVote
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

/** The two real tray models and admission controls run with independently scheduled message delivery. */
class B49SwitchAdmissionTest {
    private class Handoff(personalSource: Boolean) {
        val deadline = if (personalSource) 120_000L else 10_000L
        var now = deadline - 5
        var revision = 77L
        var address = "https://example.invalid/old"
        var destinationPresent = true
        var failSource = false
        var delayStorage = false
        var refusePublication = false
        var delayPublication = false
        var sourcePresent = true
        var sourceDiesDuringPublication = false
        var acceptReport = true
        private val from = if (personalSource) TabProfileKind.PERSONAL else TabProfileKind.PRIVATE
        private val to = if (personalSource) TabProfileKind.PRIVATE else TabProfileKind.PERSONAL
        val page = TabProfile("tab-7", from, 4, "tab-5", 2, if (personalSource) "personal" else "private-root")
        val sourcePeer = TabProfile("tab-9", from, 2, null, null, page.context)
        val targetPeer = TabProfile("tab-11", to, 6, null, null, if (personalSource) "private-peer" else "personal")
        val source = ManualTabs(retainLastTab = personalSource, save = { _, _ ->
            if (failSource) throw IOException("source storage refused")
        })
        val target = ManualTabs(retainLastTab = !personalSource)
        val sourceLive = mutableMapOf(source.snapshot.selected!! to sourcePeer)
        val targetLive = mutableMapOf(target.snapshot.selected!! to targetPeer)
        val targetBefore = target.snapshot
        val sourceId: String
        val sourceBefore: TabSnapshot
        val attempt = SwitchAttempt(page, revision, address)
        var restoredAddress: String? = null
        var holds = 0
        var publications = 0
        var settlements = 0

        init {
            source.openAddresses(listOf(address))
            sourceId = source.snapshot.selected!!
            sourceLive[sourceId] = page
            sourceBefore = source.snapshot
        }

        val sender = SwitchSource(deadline) hold@{ admission ->
            if (admission == null || !attempt.current(page, revision, address)) return@hold null
            try {
                if (!source.holdForSwitch(sourceId, admission, page)) return@hold null
            } catch (_: IOException) {
                return@hold null
            }
            holds++
            val held = checkNotNull(sourceLive.remove(sourceId))
            return@hold { published ->
                settlements++
                source.settleHeldSwitch(published)
                if (!published) {
                    sourceLive[sourceId] = held
                    source.remember(sourceId, address)
                    restoredAddress = address
                }
            }
        }

        var vote: SwitchVote? = null
        val receiver = SwitchDestination(deadline, { now }, sourceAlive = { sourcePresent }) {
            vote = it
            acceptReport
        }
        fun reserve() = receiver.admit stage@{
            val reservation = target.reserveSwitchHome(null) ?: return@stage null
            if (delayStorage) now = deadline
            return@stage { commit ->
                val publish = target.commitSwitchHome(reservation, commit.takeIf { destinationPresent }) {
                    if (delayPublication) now = deadline
                    if (sourceDiesDuringPublication) sourcePresent = false
                    !refusePublication && receiver.isCurrent()
                }
                if (publish) {
                    publications++
                    val origin = attempt.origin
                    val context = if (to == TabProfileKind.PERSONAL) "personal" else "private-fresh"
                    targetLive[reservation.selected!!] = TabProfile(origin.ref, to, origin.version, origin.openerRef, origin.openerVersion, context)
                }
                publish
            }
        }

        fun decide(): RequestCommit? = sender.decide(vote != null, now)?.let { settle ->
            { ready -> settle(ready); ready }
        }

        fun checkState(switched: Boolean) {
            assertFalse(source.switchPending)
            assertFalse(target.switchPending)
            val expectedSource = if (switched) listOf(sourcePeer) else listOf(sourcePeer, page)
            val expectedTarget = if (switched) listOf(targetPeer, page.copy(kind = to, version = 5,
                context = if (to == TabProfileKind.PERSONAL) "personal" else "private-fresh")) else listOf(targetPeer)
            assertEquals(expectedSource, source.snapshot.tabs.map { sourceLive.getValue(it.id) })
            assertEquals(expectedTarget, target.snapshot.tabs.map { targetLive.getValue(it.id) })
            assertEquals(3, sourceLive.size + targetLive.size)
            assertEquals(1, (sourceLive.values + targetLive.values).count { it.ref == page.ref })
            assertEquals(sourceBefore.recentlyClosed, source.snapshot.recentlyClosed)
            assertEquals(targetBefore.recentlyClosed, target.snapshot.recentlyClosed)
            if (switched) {
                assertEquals(NATIVE_NEW_TAB_ADDRESS, target.snapshot.tabs.last().address)
                assertEquals(target.snapshot.tabs.last().id, target.snapshot.selected)
            } else {
                assertSame(page, sourceLive[sourceId])
                assertEquals(sourceId, source.snapshot.selected)
                assertEquals(targetBefore, target.snapshot.copy(revision = targetBefore.revision))
            }
        }
    }

    private fun both(run: Handoff.() -> Unit) {
        Handoff(false).run()
        Handoff(true).run()
    }

    @Test fun claimedThenHeldInMailboxCannotRenewTheSourceDeadline() = both {
        now = deadline
        assertFalse(reserve())
        assertNull(decide())
        assertFalse(reserve())
        checkState(false)
    }

    @Test fun storageFinishingAtDeadlineRollsBackBeforeReportingReady() = both {
        delayStorage = true
        assertFalse(reserve())
        assertNull(decide())
        checkState(false)
    }

    @Test fun lateReportAndLateSourceUiNeverRetireTheOriginal() = both {
        assertTrue(reserve())
        assertEquals(targetBefore, target.snapshot)
        now = deadline
        vote!!(decide())
        assertEquals(0, holds)
        checkState(false)
    }

    @Test fun senderTimeoutBeforeReportCannotBeReversedByItsArrival() = both {
        assertTrue(reserve())
        assertNull(sender.decide(false, deadline))
        vote!!(decide())
        checkState(false)
    }

    @Test fun sourceNavigationAfterReadRejectsBothSameAddressReloadAndHistoryChange() {
        for (reload in listOf(false, true)) both {
            assertTrue(reserve())
            if (reload) revision++ else address += "#new"
            vote!!(decide())
            assertEquals(0, holds)
            checkState(false)
        }
    }

    @Test fun expiryWhileSourceHeldRestoresTheExactSamePageAndCurrentDocument() = both {
        assertTrue(reserve())
        val settle = checkNotNull(decide())
        assertFalse(sourceLive.containsKey(sourceId))
        assertEquals(targetBefore, target.snapshot)
        revision++
        address = "https://example.invalid/new"
        now = deadline
        vote!!(settle)
        assertEquals(address, restoredAddress)
        assertEquals(address, source.snapshot.tabs.single { it.id == sourceId }.address)
        assertFalse(attempt.current(page, revision, address))
        checkState(false)
    }

    @Test fun receiverClosedOrReplacedBeforePublicationRollsTheSourceBack() = both {
        assertTrue(reserve())
        val settle = checkNotNull(decide())
        target.cancelSwitchHome()
        destinationPresent = false
        vote!!(settle)
        settle(true)
        assertEquals(1, settlements)
        checkState(false)
    }

    @Test fun cancelledReservationCannotPublishEvenWhenTheHostIsStillLive() = both {
        assertTrue(reserve())
        val settle = checkNotNull(decide())
        target.cancelSwitchHome()
        vote!!(settle)
        assertEquals(0, publications)
        assertEquals(1, settlements)
        checkState(false)
    }

    @Test fun finalReceiptAlreadyWonWhenTimeoutAndDeathOvertakeUiCleanup() = both {
        assertTrue(reserve())
        assertFalse(reserve())
        val receipt = SwitchReply(checkNotNull(decide()))
        now = deadline - 1
        var pending: (() -> Unit)? = null
        vote!! { published ->
            val accepted = checkNotNull(receipt.take())
            pending = { accepted(published) }
            published
        }
        assertEquals(1, publications)
        assertEquals(0, settlements)
        now += 10_000
        assertNull(sender.decide(false, now))
        assertNull(receipt.take())
        vote!!(null)
        pending!!()
        pending!!()
        assertEquals(1, settlements)
        checkState(true)
    }

    @Test fun transportFailureCannotCreateASecondLiveIdentity() = both {
        acceptReport = false
        assertFalse(reserve())
        assertNull(sender.decide(false, now))
        vote!!(null)
        checkState(false)
    }

    @Test fun identityWriteRefusalAndSlowWriteCannotPublishOrExtendTheDeadline() {
        for (slow in listOf(false, true)) both {
            assertTrue(reserve())
            val settle = checkNotNull(decide())
            refusePublication = !slow
            delayPublication = slow
            vote!!(settle)
            assertEquals(0, publications)
            assertEquals(1, settlements)
            checkState(false)
        }
    }

    @Test fun sourceDeathAfterItsVoteOrDuringPreparationCannotPublishTheReservation() {
        for (duringWrite in listOf(false, true)) both {
            assertTrue(reserve())
            val settle = checkNotNull(decide())
            if (duringWrite) sourceDiesDuringPublication = true else sourcePresent = false
            vote!!(settle)
            assertEquals(0, publications)
            assertEquals(1, settlements)
            checkState(false)
        }
    }

    @Test fun staleOrRejectedReservationCannotRunIdentityPublication() {
        val target = ManualTabs(retainLastTab = true)
        val first = checkNotNull(target.reserveSwitchHome(null))
        assertFalse(target.settleSwitchHome(first, false) { error("A refused vote cannot prepare identity") })
        val second = checkNotNull(target.reserveSwitchHome(null))
        assertFalse(target.settleSwitchHome(first, true) { error("A stale reservation cannot prepare identity") })
        assertTrue(target.switchPending)
        var writes = 0
        assertTrue(target.settleSwitchHome(second, true) { writes++; true })
        assertEquals(1, writes)
        assertFalse(target.settleSwitchHome(second, true) { writes++; true })
        assertEquals(1, writes)
        val beforeCancelledWrite = target.snapshot
        val third = checkNotNull(target.reserveSwitchHome(null))
        assertFalse(target.settleSwitchHome(third, true) {
            target.cancelSwitchHome()
            true
        })
        assertEquals(beforeCancelledWrite, target.snapshot.copy(revision = beforeCancelledWrite.revision))
    }

    @Test fun sourceSaveFailureAndRollbackWriteFailureDoNotPublishTheWrongSide() {
        Handoff(true).apply {
            failSource = true
            assertTrue(reserve())
            vote!!(decide())
            checkState(false)
        }
        var stored: TabSnapshot? = null
        var fail = false
        val destination = ManualTabs(retainLastTab = true, save = { previous, next ->
            stored?.let { assertEquals(it, previous) }
            if (fail) throw IOException("rollback write refused")
            stored = next
        })
        val original = destination.snapshot
        val id = checkNotNull(destination.reserveSwitchHome(null))
        fail = true
        assertTrue(runCatching { destination.settleSwitchHome(id, false) }.exceptionOrNull() is IOException)
        assertEquals(original, destination.snapshot)
        fail = false
        destination.initialize()
        assertEquals(original.tabs, stored!!.tabs)
    }

    @Test fun privateSeedAndOnlyPersonalSourceDoNotGainExtraUndoOrReplacementRowsOnRollback() {
        val privateTabs = ManualTabs(retainLastTab = false)
        val seed = privateTabs.snapshot
        val id = checkNotNull(privateTabs.reserveSwitchHome(seed.selected))
        assertEquals(seed, privateTabs.snapshot)
        privateTabs.settleSwitchHome(id, false)
        assertEquals(seed, privateTabs.snapshot)
        val second = checkNotNull(privateTabs.reserveSwitchHome(seed.selected))
        assertEquals(id, second)
        assertFalse(privateTabs.settleSwitchHome(id, true))
        assertTrue(privateTabs.switchPending)
        assertTrue(privateTabs.settleSwitchHome(second, true))
        val personal = ManualTabs(retainLastTab = true)
        val before = personal.snapshot
        assertTrue(personal.holdForSwitch(before.selected,
            SwitchAdmission("00000000-0000-0000-0000-000000000007", 10_000L),
            TabProfile("tab-1", TabProfileKind.PERSONAL, 1, null, null, "personal")))
        assertEquals(1, personal.snapshot.tabs.size)
        personal.settleHeldSwitch(false)
        assertEquals(before, personal.snapshot.copy(revision = before.revision))
    }
}

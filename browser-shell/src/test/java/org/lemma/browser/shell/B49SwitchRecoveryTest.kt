// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.lemma.browser.shell.profiles.SwitchAdmission
import org.lemma.browser.shell.profiles.SwitchDestination
import org.lemma.browser.shell.profiles.SwitchReply
import org.lemma.browser.shell.profiles.SwitchSettlement
import org.lemma.browser.shell.profiles.SwitchSource
import org.lemma.browser.shell.profiles.SwitchVote
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind
import org.lemma.browser.shell.profiles.decodePersonalProfile

/** Restart the actual Personal file store at the two admission crash boundaries. */
class B49SwitchRecoveryTest {
    @get:Rule val folder = TemporaryFolder()
    private val profile = TabProfile("tab-71", TabProfileKind.PERSONAL, 9, "tab-37", 4, "personal")
    private val admission = SwitchAdmission("00000000-0000-0000-0000-000000000091", 120_000L)

    private class Disk : PersonalTabStore.Persistence {
        var stored: TabSnapshot? = null
        var failNext = false
        val writes = mutableListOf<TabSnapshot>()
        override fun load() = stored
        override fun save(previous: TabSnapshot, next: TabSnapshot) {
            assertEquals(stored?.revision ?: 0L, previous.revision)
            if (failNext) {
                failNext = false
                throw IOException("The selected atomic write failed")
            }
            stored = next
            writes.add(next)
        }
        override fun close() = Unit
    }

    private fun tray(store: PersonalTabStore) = ManualTabs(retainLastTab = true, save = store::save).apply {
        initialize()
        remember(snapshot.selected!!, BOOK)
    }

    @Test fun deathAfterRemovalBeforeVoteRestoresTheOriginalRowAndIdentity() {
        val file = File(folder.root, "before-vote")
        val store = PersonalTabStore(file, START)
        val model = tray(store)
        val original = model.snapshot.tabs.single()
        val writesBefore = model.snapshot.revision
        assertTrue(model.holdForSwitch(original.id, admission, profile))
        assertEquals(writesBefore + 1, model.snapshot.revision)
        assertEquals(listOf(admission.id), model.snapshot.tabs.map(ManualTab::id))
        assertEquals(admission.expiresAtElapsed, pending(file).expiresAtElapsed)
        assertTrue(model.snapshot.recentlyClosed.isEmpty())
        store.close() // No vote, receipt or source compensation runs after this boundary.

        var identity: TabProfile? = null
        val restarted = PersonalTabStore(file, START, restoreSwitchProfile = { record ->
            assertEquals(original, record.tab)
            assertTrue(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
            identity = decodePersonalProfile(record.profileRecord)
        }).load()!!
        assertEquals(profile, identity)
        assertEquals(listOf(original), restarted.tabs)
        assertEquals(original.id, restarted.selected)
        assertNull(restarted.switchRecovery)
        assertTrue(restarted.recentlyClosed.isEmpty())
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
        assertEquals(restarted, PersonalTabStore(file, START).load())
    }

    @Test fun deathAfterReceiptBeforeCleanupMayDuplicatePersonalButCannotLoseIt() {
        val file = File(folder.root, "after-receipt")
        val sourceStore = PersonalTabStore(file, START)
        val source = tray(sourceStore)
        val original = source.snapshot.tabs.single()
        val destination = ManualTabs(retainLastTab = false)
        val before = destination.snapshot
        var vote: SwitchVote? = null
        var publication = false
        var queuedCleanup: SwitchSettlement? = null
        val sender = SwitchSource(admission.expiresAtElapsed) { permit ->
            if (permit == null || !source.holdForSwitch(original.id, permit, profile)) null
            else source::settleHeldSwitch
        }
        val receiver = SwitchDestination(admission.expiresAtElapsed, { admission.expiresAtElapsed - 1 }) {
            vote = it
            true
        }
        assertTrue(receiver.admit {
            val reservation = destination.reserveSwitchHome(null)!!
            ({ commit ->
                destination.commitSwitchHome(reservation, commit) { true }
                    .also { publication = it }
            })
        })
        val receipt = SwitchReply(sender.decide(true, admission.expiresAtElapsed - 1))
        vote!! { published ->
            assertTrue(published)
            queuedCleanup = receipt.take()
            published
        }
        assertTrue(publication)
        assertEquals(before.tabs.size + 1, destination.snapshot.tabs.size)
        assertNotNull(queuedCleanup)
        assertNull(receipt.take())
        assertNotNull(source.snapshot.switchRecovery)
        sourceStore.close() // The accepted final receipt was queued, but cleanup never ran.

        val recovered = PersonalTabStore(file, START).load()!!
        assertEquals(listOf(original), recovered.tabs)
        assertEquals(1, recovered.tabs.count { it.id == original.id })
        assertTrue(publication) // This is the explicitly accepted duplicate, not a lost tab.
        assertNull(recovered.switchRecovery)
        assertEquals(recovered, PersonalTabStore(file, START).load())
    }

    @Test fun successfulReceiptClearsTheRoomPayloadAndCompatibilityMirror() {
        val file = File(folder.root, "successful-cleanup")
        val disk = Disk()
        val store = PersonalTabStore(file, START, disk)
        val model = tray(store)
        val original = model.snapshot.tabs.single()
        model.holdForSwitch(original.id, admission, profile)
        assertEquals(original, disk.writes.last().switchRecovery!!.tab)
        assertFalse(disk.writes.last().tabs.any { it.id == original.id })
        assertTrue(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
        model.settleHeldSwitch(true)
        assertNull(disk.stored!!.switchRecovery)
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
        assertFalse(PersonalTabStore(file, START).load()!!.tabs.any { it.id == original.id })
        assertEquals(disk.stored, store.load())
    }

    @Test fun failedSuccessfulCleanupCannotRestoreAnEditedPlaceholderOrOverfillTheTray() {
        for (atCapacity in listOf(false, true)) {
            val file = File(folder.root, "retry-cleanup-$atCapacity")
            val disk = Disk()
            val store = PersonalTabStore(file, START, disk)
            val model = tray(store)
            if (atCapacity) repeat(MAX_TABS - 1) { model.open() }
            val original = model.snapshot.tabs.first()
            assertTrue(model.holdForSwitch(original.id, admission, profile))
            disk.failNext = true
            assertThrows(IOException::class.java) { model.settleHeldSwitch(true) }
            assertFalse(model.switchPending)
            assertNull(model.snapshot.switchRecovery)
            assertNotNull(disk.stored!!.switchRecovery)
            if (atCapacity) model.open() else model.remember(admission.id, "$BOOK/new")
            val changed = model.snapshot
            assertNull(disk.stored!!.switchRecovery)
            assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
            val restarted = PersonalTabStore(file, START, disk).load()!!
            assertEquals(changed, restarted)
            assertFalse(restarted.tabs.any { it.id == original.id })
            if (atCapacity) assertEquals(MAX_TABS, restarted.tabs.size)
            else assertEquals("$BOOK/new", restarted.tabs.single().address)
        }
    }

    @Test fun aNewActivityAfterFailedCleanupCannotRestoreAnAlreadyPublishedRef() {
        val file = File(folder.root, "cleanup-after-yes")
        val disk = Disk()
        val store = PersonalTabStore(file, START, disk)
        val model = tray(store)
        val original = model.snapshot.selected!!
        assertTrue(model.holdForSwitch(original, admission, profile))
        disk.failNext = true
        assertThrows(IOException::class.java) { model.settleHeldSwitch(true) }
        assertNotNull(store.readSnapshot()!!.switchRecovery)
        store.close()

        val replacement = PersonalTabStore(file, START, disk) { error("Committed source must stay retired") }
        val after = replacement.load()!!
        assertNull(after.switchRecovery)
        assertFalse(after.tabs.any { it.id == original })
        assertEquals(after, replacement.readSnapshot())
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
    }

    @Test fun destinationDeathDuringIdentityPreparationCannotReopenTheUncommittedBlank() {
        for (accepted in listOf(false, true)) {
            val file = File(folder.root, "destination-$accepted")
            val model = tray(PersonalTabStore(file, START))
            val before = model.snapshot
            val prepared = checkNotNull(model.reserveSwitchHome(null))
            val reservedId = prepared.selected!!
            fun verifyInvisible() {
                val reopened = PersonalTabStore(file, START).load()!!
                assertEquals(before.tabs, reopened.tabs)
                assertEquals(before.selected, reopened.selected)
                assertFalse(reopened.tabs.any { it.id == reservedId })
                assertEquals(before, model.snapshot)
            }
            verifyInvisible()
            assertEquals(accepted, model.commitSwitchHome(prepared, {
                verifyInvisible()
                accepted
            }) {
                verifyInvisible()
                true
            })
            val after = PersonalTabStore(file, START).load()!!
            assertEquals(accepted, after.tabs.any { it.id == reservedId })
            assertEquals(model.snapshot, after)
        }
    }

    @Test fun aWriteFailureAfterYesKeepsTheDestinationLiveAndUsesTheActualRevisionNext() {
        val file = File(folder.root, "destination-after-yes")
        val disk = Disk()
        val store = PersonalTabStore(file, START, disk)
        val model = tray(store)
        val prepared = checkNotNull(model.reserveSwitchHome(null))
        disk.failNext = true
        assertTrue(model.commitSwitchHome(prepared, { true }) { true })
        assertTrue(model.switchNeedsSave)
        assertEquals(prepared, model.snapshot)
        assertFalse(disk.stored!!.tabs.any { it.id == prepared.selected })
        model.remember(prepared.selected!!, "$BOOK/after")
        assertFalse(model.switchNeedsSave)
        assertEquals(model.snapshot, store.load())
    }

    @Test fun liveGroupReadsCannotConsumeTheOwnersPendingRecoveryOrAdvanceItsRevision() {
        for (failedCleanup in listOf(false, true)) {
            val file = File(folder.root, "parallel-observer-$failedCleanup")
            val store = PersonalTabStore(file, START)
            var refuseWrite = false
            val owner = ManualTabs(retainLastTab = true, save = { before, after ->
                if (refuseWrite) {
                    refuseWrite = false
                    throw IOException("Receipt cleanup temporarily unavailable")
                }
                store.save(before, after)
            })
            owner.initialize()
            val originalId = owner.snapshot.selected!!
            owner.remember(originalId, BOOK)
            owner.open()
            val peer = owner.snapshot.selected!!
            owner.select(originalId)
            assertTrue(owner.holdForSwitch(originalId, admission, profile))
            if (failedCleanup) {
                refuseWrite = true
                assertThrows(IOException::class.java) { owner.settleHeldSwitch(true) }
            }
            val heldBytes = file.readText()
            val observer = PersonalTabStore(file, START, restoreSwitchProfile = {
                error("A group observer cannot restore the owner's identity")
            })
            val observed = observer.readSnapshot()!!
            assertNotNull(observed.switchRecovery)
            assertFalse(observed.tabs.any { it.id == originalId })
            assertEquals(peer, observed.selected)
            assertEquals(heldBytes, file.readText())
            if (!failedCleanup) owner.settleHeldSwitch(true)
            owner.remember(peer, "$BOOK/peer")
            assertEquals(owner.snapshot, store.load())
            assertNull(observer.readSnapshot()!!.switchRecovery)
        }
    }

    @Test fun negativeReceiptRestoresOriginalGroupMetadataPeersAndSelectionWithoutUndo() {
        val file = File(folder.root, "negative-receipt")
        val disk = Disk()
        val store = PersonalTabStore(file, START, disk)
        val model = tray(store)
        val originalId = model.snapshot.selected!!
        model.rememberTitle(originalId, "Original title")
        model.pin(originalId, true)
        model.createGroup("Original group", TabGroupColour.BLUE, listOf(originalId))
        model.open()
        model.select(originalId)
        val original = model.snapshot
        assertTrue(model.holdForSwitch(originalId, admission, profile))
        assertEquals(original.groups, disk.stored!!.groups)
        model.settleHeldSwitch(false)
        assertEquals(original, model.snapshot.copy(revision = original.revision))
        assertEquals(model.snapshot, store.load())
        assertTrue(model.snapshot.recentlyClosed.isEmpty())
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
    }

    @Test fun removalWriteFailureLeavesTheOriginalAndNoRecoveryRecord() {
        val file = File(folder.root, "failed-removal")
        val disk = Disk()
        val store = PersonalTabStore(file, START, disk)
        val model = tray(store)
        val before = model.snapshot
        disk.failNext = true
        assertThrows(IOException::class.java) { model.holdForSwitch(before.selected, admission, profile) }
        assertFalse(model.switchPending)
        assertEquals(before, model.snapshot)
        assertEquals(before, store.load())
        assertFalse(file.readText().contains(PERSONAL_SWITCH_LEGACY_PREFIX))
    }

    @Test fun failedIdentityRestorePreservesTheRecordForTheNextStartup() {
        val file = File(folder.root, "identity-failure")
        val model = tray(PersonalTabStore(file, START))
        val original = model.snapshot.tabs.single()
        model.holdForSwitch(original.id, admission, profile)
        val bytes = file.readText()
        val failed = PersonalTabStore(file, START, restoreSwitchProfile = { error("identity write failed") })
        assertThrows(IOException::class.java) { failed.load() }
        assertEquals(bytes, file.readText())
        assertEquals(listOf(original), PersonalTabStore(file, START).load()!!.tabs)
    }

    @Test fun malformedRecoveryCannotSilentlyDiscardTheOriginal() {
        val file = File(folder.root, "bad-recovery")
        val model = tray(PersonalTabStore(file, START))
        model.holdForSwitch(model.snapshot.selected, admission, profile)
        val valid = file.readText()
        val row = valid.substringAfter(PERSONAL_SWITCH_LEGACY_PREFIX)
        for (damaged in listOf(
            valid.substringBefore(PERSONAL_SWITCH_LEGACY_PREFIX) + PERSONAL_SWITCH_LEGACY_PREFIX + "broken\n",
            valid + PERSONAL_SWITCH_LEGACY_PREFIX + row,
            valid + "unexpected\n",
            valid.removeSuffix("\n"),
            valid.replaceFirst("lemma-tabs-v1", "unknown-format"),
        )) {
            file.writeText(damaged)
            assertThrows(IOException::class.java) { PersonalTabStore(file, START).load() }
            assertEquals(damaged, file.readText())
        }
        file.writeText(valid)
        assertEquals(1, PersonalTabStore(file, START).load()!!.tabs.size)
    }

    @Test fun recoveryUsesTheOrdinaryPersonalRedactionAndOnlyPersonalIdentity() {
        val file = File(folder.root, "safe-recovery")
        val model = tray(PersonalTabStore(file, START))
        val originalId = model.snapshot.selected!!
        model.remember(originalId, "$BOOK?private_token=secret#secret")
        model.rememberTitle(originalId, "secret callback")
        model.holdForSwitch(originalId, admission, profile)
        val record = pending(file)
        assertNull(record.tab.address)
        assertEquals("", record.tab.title)
        assertEquals(profile, decodePersonalProfile(record.profileRecord))
        assertEquals(admission.id, record.admissionId)
        assertEquals(admission.expiresAtElapsed, record.expiresAtElapsed)
        assertEquals("held", record.status)
        val restored = PersonalTabStore(file, START).load()!!
        assertNull(restored.tabs.single().address)
        assertEquals("", restored.tabs.single().title)
    }

    private fun pending(file: File) = readPersonalSwitchRecovery(file.readLines().single {
        it.startsWith(PERSONAL_SWITCH_LEGACY_PREFIX)
    }.removePrefix(PERSONAL_SWITCH_LEGACY_PREFIX))

    private companion object {
        const val START = "http://127.0.0.1:8765/"
        const val BOOK = "https://example.invalid/book"
    }
}

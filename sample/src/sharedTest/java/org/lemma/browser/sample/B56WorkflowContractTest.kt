// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import junit.framework.TestCase
import org.lemma.browser.agent.tabs.DriveObservationBinding
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.resources.*
import org.lemma.browser.shell.companion.drive.*
import org.lemma.browser.testing.FakeLocalResourceViewer

/** A synthetic editor and task host. No Android service, network, or device is required. */
class B56Host : DriveWorkflowHost {
    val owner = WorkflowOwner("fixture-task", "session", 3, "participant")
    val tab = DriveTabBinding("t1", 4, DriveTabProfile.PERSONAL)
    val binding = DriveObservationBinding(owner.taskId, "step", "resource", owner.generation, tab, Long.MAX_VALUE)
    var enabled = true
    var available = true
    var clock = 100L
    var task: WorkflowTask? = WorkflowTask(owner.taskId, owner.sessionRef, owner.generation,
        listOf(owner.participantId), listOf(tab))
    var selected = WorkflowSelection(owner, 1, "18", binding)
    var run: WorkflowRun? = WorkflowRun("18", 1, owner, binding, "Read value", WorkflowPhase.WAITING)
    var historyItems = emptyList<WorkflowHistoryItem>()
    val files = LocalResourceTabs({ true }, { true })
    val link = DriveWorkflowLink(this, { task }, { clock }, files::availability)
    val opened = mutableListOf<() -> Unit>()
    val commands = mutableListOf<String>()
    val drafts = mutableListOf<List<String>>()
    var onStop: () -> Unit = {}

    override fun workflowsEnabled() = enabled
    override fun runtimeAvailable() = available
    override fun selection() = selected
    override fun editorRun() = run
    override fun history() = historyItems
    override fun openRun(run: WorkflowRun, returned: () -> Unit) {
        check(run == this.run)
        opened += returned
    }
    override fun pause(run: WorkflowRun) {
        check(run == this.run)
        commands += "pause"
    }
    override fun stop(run: WorkflowRun) {
        check(run == this.run)
        commands += "stop"
        onStop()
    }
    override fun resumeOnCurrentTab(run: WorkflowRun, current: DriveObservationBinding) {
        check(run == this.run && current == selected.current)
        commands += "resume"
    }
    override fun draftFromHistory(selection: WorkflowSelection, orderedIds: List<String>) {
        check(selection == selected)
        drafts += orderedIds
    }

    fun shown() = checkNotNull(link.status())
    fun item(id: String, seq: Long) = WorkflowHistoryItem(owner, "capture", id, seq, DriveTabProfile.PERSONAL,
        WorkflowOperation.READ_VALUE, optedIn = true, eligible = true, sensitive = false)
    fun pauseState() {
        run = checkNotNull(run).copy(phase = WorkflowPhase.PAUSED, revision = 2)
        selected = selected.copy(revision = 2, resumeAllowed = true)
    }
}

open class B56WorkflowContractTest : TestCase() {
    fun testRoutineFieldsComeOnlyFromTheCurrentAuthenticatedPersonalRun() = with(B56Host()) {
        val ordinary = checkNotNull(run)
        val absent = shown()
        assertNull(absent.routineName)
        assertNull(absent.runNumber)
        assertNull(absent.startedBy)
        run = ordinary.copy(routineName = "Applications", runNumber = 3, startedBy = WorkflowStartedBy.YOU)
        val known = shown()
        assertEquals("Applications", known.routineName)
        assertEquals(3L, known.runNumber)
        assertEquals(WorkflowStartedBy.YOU, known.startedBy)
        assertFalse(link.pause(absent))
        run = ordinary.copy(routineName = "Applications")
        assertNull(shown().runNumber)
        assertNull(shown().startedBy)
        assertFalse(link.stop(known))
        run = ordinary.copy(routineName = ordinary.id, runNumber = 0)
        assertNull(shown().routineName)
        assertNull(shown().runNumber)
        run = ordinary.copy(routineName = "A\u2066B", runNumber = -1)
        assertNull(shown().routineName)
        assertNull(shown().runNumber)
        run = known.run
        selected = selected.copy(revision = 2, current = null)
        val lost = shown()
        assertTrue(lost.lostBinding)
        assertNull(lost.routineName)
        assertNull(lost.runNumber)
        assertNull(lost.startedBy)
        assertTrue(commands.isEmpty())
        enabled = false
        assertNull(link.status())
    }

    fun testTheAndroidAdapterStillHasItsOriginalRunConstructor() {
        val original = WorkflowRun::class.java.getConstructor(String::class.java, Long::class.javaPrimitiveType,
            WorkflowOwner::class.java, DriveObservationBinding::class.java, String::class.java,
            WorkflowPhase::class.java, WorkflowFile::class.java)
        with(B56Host()) {
            val projection = original.newInstance("opaque", 41L, owner, binding, "Read", WorkflowPhase.RUNNING, null)
            assertNull(projection.routineName)
            assertNull(projection.runNumber)
            assertNull(projection.startedBy)
        }
    }

    fun testAbsentFlagRuntimeAndTaskFailClosed() = with(B56Host()) {
        enabled = false
        assertNull(link.status())
        enabled = true
        available = false
        assertNull(link.status())
        available = true
        task = null
        assertNull(link.status())
    }

    fun testMismatchedTaskGenerationSessionAndRunAreHidden() {
        with(B56Host()) {
            selected = selected.copy(runId = "19")
            assertNull(link.status())
        }
        with(B56Host()) {
            val original = checkNotNull(task)
            for (other in listOf(original.copy(generation = 4), original.copy(sessionRef = "other"),
                original.copy(taskId = "other"), original.copy(activeParticipants = emptyList()),
                original.copy(activeParticipants = listOf("participant", "participant")))) {
                task = other
                assertNull(link.status())
            }
        }
    }

    fun testParticipantSwitchRetiresAllWaitingControls() = with(B56Host()) {
        val before = shown()
        task = checkNotNull(task).copy(activeParticipants = listOf("new"))
        selected = selected.copy(owner = owner.copy(participantId = "new"), revision = 2)
        val lost = shown()
        check(lost.lostBinding && lost.run == null && !lost.canResume)
        assertFalse(link.open(before) { fail() })
        assertFalse(link.pause(before))
        assertFalse(link.stop(before))
        check(commands.isEmpty())
    }

    fun testTabSwitchRequiresAnExplicitFreshResume() = with(B56Host()) {
        val before = shown()
        val next = binding.copy(tab = tab.copy(tabRef = "t2", tabVersion = 7))
        selected = selected.copy(current = next, revision = 2)
        task = checkNotNull(task).copy(liveTabs = listOf(tab, next.tab))
        check(shown().lostBinding && !link.pause(before))
        assertFalse(link.resume(shown()))
        pauseState()
        val live = shown()
        check(live.canResume && live.lostBinding)
        assertTrue(link.resume(live))
        assertFalse(link.resume(live))
        assertEquals(listOf("resume"), commands)
    }

    fun testProfileReplacementDuplicateTabAndStaleResourceRefuseResume() = with(B56Host()) {
        pauseState()
        val current = shown()
        val original = checkNotNull(task)
        for (tabs in listOf(listOf(tab.copy(profile = DriveTabProfile.PRIVATE)), listOf(tab.copy(tabVersion = 9)),
            listOf(tab, tab), emptyList())) {
            task = original.copy(liveTabs = tabs)
            check(shown().lostBinding && !shown().canResume && !link.resume(current))
        }
        task = original
        selected = selected.copy(current = binding.copy(resourceId = "different"))
        assertFalse(shown().canResume)
        selected = selected.copy(current = binding.copy(stepId = "different"))
        assertFalse(shown().canResume)
        check(commands.isEmpty())
    }

    fun testExpiryWinsAtTheExactDeadline() = with(B56Host()) {
        pauseState()
        val expiring = binding.copy(expiresAtMillis = 101)
        run = checkNotNull(run).copy(binding = expiring)
        selected = selected.copy(current = expiring)
        val current = shown()
        check(!current.lostBinding && current.canResume)
        clock = 101
        check(shown().lostBinding && !link.resume(current))
        assertFalse(shown().canResume)
    }

    fun testViewerRevocationInvalidatesTheResumeButton() = with(B56Host()) {
        pauseState()
        val viewer = FakeLocalResourceViewer(LocalViewerDescription(LocalResourceType.PDF, "application/pdf",
            LocalResourceType.PDF.operations, pageCount = 5))
        val handle = (files.open("application/pdf", viewer) as LocalResourceOpen.Opened).handle
        check(files.select(handle))
        val file = checkNotNull(files.availability(handle.tabRef))
        run = checkNotNull(run).copy(file = WorkflowFile(file.tabRef, file.resourceId, file.epoch))
        check(shown().file == WorkflowFileStatus.WAITING && !shown().canResume)
        val pending = files.read(checkNotNull(files.bindSelected(handle)), LocalResourceRequest.Ready)
        check(viewer.complete(LocalViewerReply.Ready(7)) && pending.join() is LocalResourceResult.Value)
        val live = shown()
        check(live.file == WorkflowFileStatus.READY && live.canResume)
        check(files.revoke(handle))
        check(shown().file == WorkflowFileStatus.REVOKED && !shown().canResume)
        assertFalse(link.resume(live))
        assertTrue(link.stop(shown()))
    }

    fun testOpenRestoresFocusOnceAndNeverSwitchesTab() = with(B56Host()) {
        val current = shown()
        var focus = 0
        assertTrue(link.open(current) { focus++ })
        assertTrue(link.open(current) { focus++ })
        opened.first()()
        assertEquals(0, focus)
        opened.last()()
        opened.last()()
        assertEquals(1, focus)
        check(selected.current == binding && commands.isEmpty())
        assertTrue(link.open(current) { focus++ })
        selected = selected.copy(current = null, revision = 2)
        opened.last()()
        assertEquals(1, focus)
    }

    fun testStopBeforeSynchronousAndLateRepliesCannotReopenRun() = with(B56Host()) {
        val before = shown()
        check(link.open(before) { fail("Old focus callback ran after Stop") })
        onStop = {
            run = checkNotNull(run).copy(revision = 2)
            assertNull(link.status())
            opened.single()()
        }
        assertTrue(link.stop(before))
        run = checkNotNull(run).copy(revision = 3, phase = WorkflowPhase.RUNNING)
        assertNull(link.status())
        assertFalse(link.stop(before))
        assertFalse(link.pause(before))
        assertFalse(link.open(before) {})
        assertEquals(listOf("stop"), commands)
    }

    fun testPauseIsOncePerRevisionAndFlagRevokesCallbacks() = with(B56Host()) {
        val before = shown()
        assertTrue(link.pause(before))
        assertFalse(link.pause(before))
        enabled = false
        assertFalse(link.open(before) {})
        assertFalse(link.pause(before))
        assertEquals(listOf("pause"), commands)
    }

    fun testHistoryExcludesPrivateSecretsAndAmbiguousOrUnrelatedActions() = with(B56Host()) {
        val first = item("first", 1)
        val last = item("last", 9).copy(operation = WorkflowOperation.SAVE_RESULT)
        historyItems = listOf(last, item("other", 2).copy(owner = owner.copy(taskId = "different")),
            item("private", 3).copy(profile = DriveTabProfile.PRIVATE), item("secret", 4).copy(sensitive = true),
            item("denied", 5).copy(eligible = false), item("excluded", 6).copy(optedIn = false),
            item("expired", 7).copy(window = "previous"), first, item("duplicate", 10), item("duplicate", 11),
            item("one", 12), item("two", 12))
        assertTrue(shown().history.isEmpty())
        selected = selected.copy(captureWindow = "capture", ownerMayDraft = true)
        val current = shown()
        assertEquals(listOf(first, last), current.history)
        assertFalse(link.draft(current, emptySet()))
        assertFalse(link.draft(current, setOf("first", "secret")))
        assertTrue(link.draft(current, linkedSetOf("last", "first")))
        assertFalse(link.draft(current, setOf("first", "last")))
        assertEquals(listOf(listOf("first", "last")), drafts)
    }

    fun testHistoryCanStartWithoutARunAndRechecksEligibilityAtTap() = with(B56Host()) {
        selected = selected.copy(runId = null, captureWindow = "capture", ownerMayDraft = true)
        run = null
        val first = item("first", 1)
        historyItems = listOf(first)
        val before = shown()
        check(before.run == null && before.history == listOf(first))
        historyItems = listOf(first.copy(eligible = false))
        assertFalse(link.draft(before, setOf("first")))
        assertNull(link.status())
        historyItems = listOf(item("new", 3))
        assertTrue(link.draft(shown(), setOf("new")))
        assertEquals(listOf(listOf("new")), drafts)
    }

    fun testOldCallbacksNeverReviveAfterObservedDenialOrRollback() = with(B56Host()) {
        val before = shown()
        check(link.open(before) { fail("Returned to a retired view") })
        enabled = false
        assertNull(link.status())
        enabled = true
        val restored = shown()
        assertNotSame(before, restored)
        opened.single()()
        assertFalse(link.pause(before))
        val original = checkNotNull(run)
        run = original.copy(revision = 2)
        selected = selected.copy(revision = 2)
        check(shown().run == run)
        run = original
        assertNull(link.status())
        run = original.copy(revision = 3)
        selected = selected.copy(revision = 1)
        assertNull(link.status())
        assertFalse(link.stop(restored))
        check(commands.isEmpty())
    }

    fun testTerminalRunAndPrivateProfileMigrationCannotResume() = with(B56Host()) {
        pauseState()
        val other = tab.copy(profile = DriveTabProfile.PRIVATE)
        selected = selected.copy(current = binding.copy(tab = other))
        task = checkNotNull(task).copy(liveTabs = listOf(other))
        check(shown().lostBinding && !shown().canResume)
        val original = checkNotNull(run)
        run = original.copy(phase = WorkflowPhase.COMPLETED, revision = 3)
        assertNull(link.status())
        run = original.copy(revision = 4)
        assertNull(link.status())
        check(commands.isEmpty())
    }

    fun testOnlyAnAuthorizedOwnerCanDraftAndRevocationRetiresTheSelection() = with(B56Host()) {
        run = null
        selected = selected.copy(runId = null, captureWindow = "capture")
        historyItems = listOf(item("eligible", 2))
        assertNull(link.status())
        selected = selected.copy(revision = 2, ownerMayDraft = true)
        val before = shown()
        selected = selected.copy(revision = 3, ownerMayDraft = false)
        assertFalse(link.draft(before, setOf("eligible")))
        check(drafts.isEmpty())
    }
}

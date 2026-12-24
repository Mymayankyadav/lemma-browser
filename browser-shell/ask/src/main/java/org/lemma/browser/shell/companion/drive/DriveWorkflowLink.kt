// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.agent.tabs.DriveObservationBinding
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.core.resources.LocalResourceSnapshot
import org.lemma.browser.core.resources.LocalResourceState
import org.lemma.browser.core.resources.ResourceTabKind
import java.util.Collections

/** Only authenticated native snapshots feed this link. No task or run identity is recovered from chat. */
data class WorkflowOwner(val taskId: String, val sessionRef: String, val generation: Long, val participantId: String)

enum class WorkflowPhase { RUNNING, WAITING, PAUSED, STOPPED, COMPLETED }

data class WorkflowFile(val tabRef: String, val resourceId: String, val epoch: Long)

/** Only the native editor can identify who started this particular run. */
enum class WorkflowStartedBy { YOU }

// The seven-argument constructor is also the existing Android selected-run adapter's reflection boundary.
data class WorkflowRun @JvmOverloads constructor(
    val id: String,
    val revision: Long,
    val owner: WorkflowOwner,
    val binding: DriveObservationBinding,
    val stepLabel: String,
    val phase: WorkflowPhase,
    val file: WorkflowFile? = null,
    val routineName: String? = null,
    val runNumber: Long? = null,
    val startedBy: WorkflowStartedBy? = null,
)

/** A new selection revision is required on each participant, tab, lease or permission transition. */
data class WorkflowSelection(
    val owner: WorkflowOwner,
    val revision: Long,
    val runId: String?,
    val current: DriveObservationBinding?,
    val resumeAllowed: Boolean = false,
    val captureWindow: String? = null,
    val ownerMayDraft: Boolean = false,
)

enum class WorkflowOperation { OPEN_RESOURCE, WAIT, READ_VALUE, SAVE_RESULT }

data class WorkflowHistoryItem(
    val owner: WorkflowOwner,
    val window: String,
    val id: String,
    val sequence: Long,
    val profile: DriveTabProfile,
    val operation: WorkflowOperation,
    val optedIn: Boolean = false,
    val eligible: Boolean = false,
    val sensitive: Boolean = true,
)

/** All getters are local UI-thread reads. The editor owns commands, native decisions and effect admission. */
interface DriveWorkflowHost {
    fun workflowsEnabled(): Boolean = false
    fun runtimeAvailable(): Boolean = false
    fun selection(): WorkflowSelection?
    fun editorRun(): WorkflowRun?
    fun history(): List<WorkflowHistoryItem> = emptyList()
    fun openRun(run: WorkflowRun, returned: () -> Unit)
    fun pause(run: WorkflowRun)
    fun stop(run: WorkflowRun)
    fun resumeOnCurrentTab(run: WorkflowRun, current: DriveObservationBinding)
    fun draftFromHistory(selection: WorkflowSelection, orderedIds: List<String>)
}

/** A content-free projection of the live Companion task. Duplicate references remain ambiguous. */
data class WorkflowTask(
    val taskId: String, val sessionRef: String, val generation: Long,
    val activeParticipants: List<String>, val liveTabs: List<DriveTabBinding>,
)

enum class WorkflowFileStatus { READY, WAITING, UNAVAILABLE, REVOKED }

@ConsistentCopyVisibility
data class WorkflowStatus internal constructor(
    val selection: WorkflowSelection,
    val run: WorkflowRun?,
    val lostBinding: Boolean,
    val file: WorkflowFileStatus?,
    val canResume: Boolean,
    val history: List<WorkflowHistoryItem>,
) {
    // An opaque run or plan identifier, lease version and step number are not display metadata.
    private val boundRun get() = run?.takeIf { !lostBinding && it.binding.tab.profile == DriveTabProfile.PERSONAL }
    val routineName get() = boundRun?.routineName?.trim()?.takeIf { name ->
        name.isNotEmpty() && name != run?.id && name.none {
            it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
        }
    }
    val runNumber get() = boundRun?.runNumber?.takeIf { it > 0 }
    val startedBy get() = boundRun?.startedBy
}

/** One link is shared by Companion and the Drive bar. Every tap compares the complete live selection. */
class DriveWorkflowLink(
    private val host: DriveWorkflowHost,
    private val task: () -> WorkflowTask?,
    private val nowMillis: () -> Long,
    private val availability: (String) -> LocalResourceSnapshot? = { null },
) {
    private data class Stopped(val task: String, val session: String, val run: String)
    private val stopped = mutableSetOf<Stopped>()
    private var lastDraft: Pair<WorkflowSelection, List<String>>? = null
    private var lastPause: WorkflowRun? = null
    private var lastResume: WorkflowRun? = null
    private var openToken: Any? = null
    private var visible: WorkflowStatus? = null
    private val runRevisions = mutableMapOf<Stopped, Long>()
    private val selectionRevisions = mutableMapOf<Triple<String, String, Long>, Long>()

    private fun key(run: WorkflowRun) = Stopped(run.owner.taskId, run.owner.sessionRef, run.id)

    // Keep the same object only while the full projection stays live. An observed disappearance
    // retires its callbacks even if a subsequent host read returns equal data.
    fun status(): WorkflowStatus? {
        val next = project()
        if (visible != next) {
            visible = next
            openToken = null
        }
        return visible
    }

    private fun project(): WorkflowStatus? = runCatching {
        if (!host.workflowsEnabled() || !host.runtimeAvailable()) return null
        val task = task() ?: return null
        val selection = host.selection() ?: return null
        val owner = selection.owner
        if (owner.taskId.isBlank() || owner.sessionRef.isBlank() || owner.participantId.isBlank() ||
            owner.generation < 0 || selection.revision < 0 || owner.taskId != task.taskId ||
            owner.sessionRef != task.sessionRef || owner.generation != task.generation ||
            task.activeParticipants.count { it == owner.participantId } != 1) return null
        val session = Triple(owner.taskId, owner.sessionRef, owner.generation)
        if (selection.revision < selectionRevisions.getOrDefault(session, 0L)) return null
        selectionRevisions[session] = selection.revision
        val run = host.editorRun()
        if (selection.runId != run?.id) return null
        if (run != null) {
            val key = key(run)
            if (key in stopped || run.id.isBlank() || run.stepLabel.isBlank() ||
                run.revision < runRevisions.getOrDefault(key, 0L) || run.owner.taskId != owner.taskId ||
                run.owner.sessionRef != owner.sessionRef || run.owner.generation != owner.generation ||
                !run.binding.belongsTo(run.owner)) return null
            runRevisions[key] = run.revision
            if (run.phase == WorkflowPhase.STOPPED || run.phase == WorkflowPhase.COMPLETED) {
                stopped.add(key)
                return null
            }
            // A switch retires every old callback. Never show the previous participant's step.
            if (run.owner.participantId != owner.participantId)
                return WorkflowStatus(selection, null, true, null, false, emptyList())
        }
        val history = eligibleHistory(selection)
        if (run == null && history.isEmpty()) return null
        val current = currentTab(task, selection)
        val file = run?.file?.let(::fileStatus)
        val lost = run != null && (current != run.binding || file != null && file != WorkflowFileStatus.READY)
        val resume = run != null && run.phase == WorkflowPhase.PAUSED && selection.resumeAllowed &&
            current != null && current.tab.profile == run.binding.tab.profile &&
            current.stepId == run.binding.stepId && current.resourceId == run.binding.resourceId &&
            (file == null || file == WorkflowFileStatus.READY)
        WorkflowStatus(selection, run, lost, file, resume, history)
    }.getOrNull()

    private fun DriveObservationBinding.belongsTo(owner: WorkflowOwner) =
        taskId == owner.taskId && generation == owner.generation && tab.tabRef.isNotBlank()

    private fun currentTab(task: WorkflowTask, selection: WorkflowSelection): DriveObservationBinding? {
        val binding = selection.current ?: return null
        if (!binding.belongsTo(selection.owner) || nowMillis() >= binding.expiresAtMillis) return null
        val only = task.liveTabs.singleOrNull { it.tabRef == binding.tab.tabRef }
        return binding.takeIf { only == binding.tab }
    }

    private fun fileStatus(file: WorkflowFile): WorkflowFileStatus {
        val current = availability(file.tabRef) ?: return WorkflowFileStatus.UNAVAILABLE
        if (current.kind != ResourceTabKind.LOCAL_RESOURCE || current.tabRef != file.tabRef ||
            current.resourceId != file.resourceId) return WorkflowFileStatus.UNAVAILABLE
        return when {
            current.state == LocalResourceState.REVOKED -> WorkflowFileStatus.REVOKED
            current.epoch != file.epoch -> WorkflowFileStatus.UNAVAILABLE
            current.state == LocalResourceState.READY && current.selected -> WorkflowFileStatus.READY
            current.state == LocalResourceState.OPENING && current.selected -> WorkflowFileStatus.WAITING
            else -> WorkflowFileStatus.UNAVAILABLE
        }
    }

    private fun eligibleHistory(selection: WorkflowSelection): List<WorkflowHistoryItem> {
        if (!selection.ownerMayDraft) return emptyList()
        val window = selection.captureWindow?.takeIf { it.isNotBlank() } ?: return emptyList()
        val source = host.history().filter { it.owner == selection.owner && it.window == window }
        val ids = source.groupingBy { it.id }.eachCount()
        val sequences = source.groupingBy { it.sequence }.eachCount()
        return Collections.unmodifiableList(source.filter {
            it.optedIn && it.eligible && !it.sensitive && it.profile == DriveTabProfile.PERSONAL &&
                it.id.isNotBlank() && it.sequence >= 0 && ids[it.id] == 1 && sequences[it.sequence] == 1
        }.sortedBy { it.sequence })
    }

    private fun live(shown: WorkflowStatus): WorkflowRun? = shown.run?.takeIf { status() === shown }

    fun open(shown: WorkflowStatus, restoreFocus: () -> Unit): Boolean {
        val run = live(shown) ?: return false
        val token = Any()
        openToken = token
        host.openRun(run) {
            if (openToken === token) {
                openToken = null
                if (live(shown) != null) restoreFocus()
            }
        }
        return true
    }

    fun pause(shown: WorkflowStatus): Boolean {
        val run = live(shown) ?: return false
        if (run.phase == WorkflowPhase.PAUSED || lastPause == run) return false
        lastPause = run
        host.pause(run)
        return true
    }

    fun resume(shown: WorkflowStatus): Boolean {
        val run = live(shown) ?: return false
        val current = shown.selection.current ?: return false
        if (!shown.canResume || lastResume == run) return false
        lastResume = run
        host.resumeOnCurrentTab(run, current)
        return true
    }

    fun stop(shown: WorkflowStatus): Boolean {
        val run = live(shown) ?: return false
        if (!stopped.add(key(run))) return false
        openToken = null
        // Fence this identity before the host can publish a synchronous completion or a late result.
        host.stop(run)
        return true
    }

    fun draft(shown: WorkflowStatus, selected: Set<String>): Boolean {
        if (selected.isEmpty() || status() !== shown) return false
        val ordered = shown.history.map { it.id }.filter(selected::contains)
        if (ordered.size != selected.size) return false
        val request = shown.selection to ordered
        if (request == lastDraft) return false
        lastDraft = request
        host.draftFromHistory(shown.selection, Collections.unmodifiableList(ordered))
        return true
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.os.SystemClock
import org.lemma.browser.agent.tabs.DriveTabBinding
import org.lemma.browser.agent.tabs.DriveTabProfile
import org.lemma.browser.approvals.DriveChrome
import org.lemma.browser.approvals.look.Assistant
import org.lemma.browser.core.resources.LocalResourceTabs
import org.lemma.browser.shell.companion.DriveTaskHeaderState
import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** The embedding app supplies the task snapshot from its authenticated task channel.
 * Do not construct it from Companion messages or infer it from a page.
 */
data class DriveTaskSnapshot @JvmOverloads constructor(
    val task: DriveTaskRef,
    val title: String,
    val state: DriveTaskHeaderState,
    val files: List<StagedFile> = emptyList(),
    val reports: List<ResearchReport> = emptyList(),
    val sessionRef: String? = null,
    val liveTabs: List<DriveLiveTab> = emptyList(),
    val participants: List<DriveParticipant> = emptyList(),
    val events: List<DriveTaskEvent> = emptyList(),
    /** Current generation from the authenticated host, independent of the events it returns. */
    val generation: Long? = null,
    /** The host supplies a server-confirmed recipient, never a participant's chosen label. */
    val assistant: Assistant = Assistant.OTHER,
)

/** Ownership of each local, read-only PDF descriptor passes to the receiver at completion. */
class DriveFileVersion(
    val name: String, val version: Int, val text: String? = null,
    val pdf: android.os.ParcelFileDescriptor? = null,
) : AutoCloseable {
    override fun close() { runCatching { pdf?.close() } }
}

class DriveVersionPair(val before: DriveFileVersion, val after: DriveFileVersion) : AutoCloseable {
    override fun close() {
        before.close()
        after.close()
    }
}

/** The host binds the exact source file, version and page. Display names never act as authority. */
class DriveSourceLine(
    val text: String, val file: String, val page: Int,
    /** A missing opener leaves the citation visible. Both callbacks run on the UI thread. */
    val openSource: ((() -> Boolean, (DriveFileVersion?) -> Unit) -> Unit)? = null,
)

/** A header or hand-over can outlive a Private tab. Bind only its task ID, never its events. */
internal fun DriveTaskSnapshot.taskAction(action: (DriveTaskRef) -> Unit): () -> Unit {
    val ref = task
    return { action(ref) }
}

/** The public, opt-in boundary between the existing Companion and the task host.
 * Stop must retire the task and stop its browser session, not just dismiss the pane.
 * snapshot() is a local, non-blocking read on the UI thread.
 */
class DriveTaskCompanionHost(
    val operations: DriveTaskHost,
    val snapshot: () -> DriveTaskSnapshot?,
    val stopTask: (DriveTaskRef) -> Unit,
    val pickFile: ((DriveTaskFile?) -> Unit) -> Unit,
    val viewSettings: () -> Unit,
    val enabled: Boolean = false,
    val replaceSecurity: ((ParticipantRef) -> Unit)? = null,
    val takeOver: ((DriveTaskRef) -> Unit)? = null,
    val compareVersions: ((DecisionRequest) -> Unit)? = null,
    val viewReceipt: ((DriveTaskEvent.Receipt) -> Unit)? = null,
    val useHere: ((DecisionRequest) -> Unit)? = null,
    val cancelCase: ((CaseRef) -> Unit)? = null,
    val keepReviewOnDevice: ((CaseRef) -> Unit)? = null,
    /** Only the live host can confirm who reads each exact file. A missing entry is unknown. */
    val fileReaders: ((DriveTaskSnapshot) -> Map<String, Set<ParticipantRef>>)? = null,
    val setReader: ((DriveTaskRef, StagedFile, ParticipantRef, Boolean, (DecisionOutcome) -> Unit) -> Unit)? = null,
    val pickPart: ((String, String, () -> Boolean, (DriveTaskFile?) -> Unit) -> Unit)? = null,
    /** Check the sheet lease on the owner thread before each upload boundary. */
    val stageReviewed: ((DriveTaskRef, DriveTaskFile, () -> Boolean, (StagedFile?) -> Unit) -> Unit)? = null,
    val handOverProgress: ((DriveTaskSnapshot) -> org.lemma.browser.approvals.DriveStepProgress?)? = null,
    /** Start only on a tap. Query current and deliver once on the UI thread, including after failure. */
    val versionPair: ((DecisionRequest, DecisionRequest, () -> Boolean, (DriveVersionPair?) -> Unit) -> Unit)? = null,
    val sourceList: ((DriveTaskSnapshot, () -> Boolean, (List<DriveSourceLine>?) -> Unit) -> Unit)? = null,
) {
    internal var workflows: DriveWorkflowLink? = null
        private set

    /** Bind before mounting Companion. The same editor and native authority back both surfaces. */
    fun bindWorkflows(host: DriveWorkflowHost, files: LocalResourceTabs? = null): DriveWorkflowLink {
        check(workflows == null)
        return DriveWorkflowLink(host, ::workflowTask, SystemClock::elapsedRealtime) { ref ->
            files?.availability(ref)
        }.also { workflows = it }
    }

    /** The native Drive session supplies its opaque identifiers independently of its visible task title. */
    fun mountWorkflowBar(chrome: DriveChrome, task: DriveTaskRef, sessionRef: String): AutoCloseable =
        chrome.mountWorkflowBar(DriveWorkflowBar(chrome.context, checkNotNull(workflows), scope = {
            it.taskId == task.value && it.sessionRef == sessionRef
        }))

    private fun workflowTask(): WorkflowTask? {
        if (!enabled) return null
        val live = snapshot() ?: return null
        val now = Instant.now()
        return WorkflowTask(live.task.value, live.sessionRef ?: return null, live.generation ?: return null,
            live.participants.filter { it.live(now) }.map { it.ref.value },
            live.liveTabs.map {
                val profile = when (it.profile) {
                    TabProfileKind.PRIVATE -> DriveTabProfile.PRIVATE
                    TabProfileKind.PERSONAL -> DriveTabProfile.PERSONAL
                }
                DriveTabBinding(it.ref, it.version.toLong(), profile)
            })
    }
}

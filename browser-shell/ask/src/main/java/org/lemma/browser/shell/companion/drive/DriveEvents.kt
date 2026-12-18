// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** Typed, authenticated host channel only. Never parse these events out of chat text. */
data class DriveEventScope(
    val task: DriveTaskRef,
    val sequence: Long,
    val transient: Boolean = false,
    val tabRef: String? = null,
    val profile: TabProfileKind? = null,
    val sessionRef: String? = null,
    val expiresAt: Instant? = null,
    /** Original authenticated binding for a session question or its Security appointment. */
    val generation: Long? = null,
    val tabVersion: Int? = null,
)

enum class ParticipantRole(val label: String) {
    MAIN("Main Claude"), REVIEWER("Reviewer"), WORKSPACE("Workspace"), SECURITY("Security"), WORKER("Worker")
}

data class DriveParticipant(
    val ref: ParticipantRef,
    val name: String,
    val role: ParticipantRole,
    val scope: List<String>,
    val endsAt: Instant?,
    val active: Boolean = true,
) {
    fun live(now: Instant): Boolean = active && (endsAt == null || now < endsAt)
}

enum class QuestionState { WAITING, ANSWERED, REPLACED, CANCELLED }
enum class DecisionTier { TAP_ONCE, SCREEN_LOCK }
enum class DecisionEffect { SEND, SAVE, READ_ACCESS, ADD, EXPORT }
enum class DecisionState { WAITING, APPROVED, DENIED, REPLACED, CANCELLED, CHANGED, EXPIRED, CLAIMED, DONE, UNCERTAIN }
enum class ReceiptState { CONFIRMED, FAILED, UNCERTAIN }

/** All versions are host-supplied, not derived from the visible page or chat. */
data class DecisionRequest(
    val task: DriveTaskRef,
    val ref: DecisionRef,
    val revision: Int,
    val digest: String,
    val tier: DecisionTier,
    val title: String,
    val tabRef: String,
    val profile: TabProfileKind,
    val tabVersion: Int,
    val site: String,
    val field: String?,
    val file: String?,
    val fileVersion: Int?,
    val access: String?,
    val endsAt: Instant,
    val consequence: String,
    val transient: Boolean,
    val effect: DecisionEffect = DecisionEffect.SEND,
    val state: DecisionState = DecisionState.WAITING,
    val fileRef: String? = null,
    val sessionRef: String? = null,
    val replacementRevision: Int? = null,
)

data class DriveLiveTab(
    val ref: String,
    val profile: TabProfileKind,
    val version: Int,
    val site: String,
    val field: String? = null,
    val fileVersions: Map<String, Int> = emptyMap(),
)

data class WorkerInvitation(
    val role: String,
    val input: String,
    val output: String,
    val endsAt: Instant,
    val prompt: String,
)

data class ParticipantJoin(
    val ref: JoinRef,
    val role: String,
    val reportsTo: String,
    val canRead: List<String>,
    val canOffer: List<String>,
    val endsAt: Instant,
    val waiting: Boolean,
)

data class SecurityInvitation(val prompt: String, val endsAt: Instant)
data class SecurityAppointment(
    val ref: NominationRef,
    val provider: String,
    val connection: String,
    val reason: String,
    val scope: List<String>,
    val evidence: List<String>,
    val endsAt: Instant,
    val waiting: Boolean,
)

enum class SecurityGoal(val label: String) {
    APPLICATION("Prepare application"), RESEARCH("Public research"), WORKSPACE("Manage workspace"), OTHER("Task goal")
}
enum class SecurityOperation(val label: String) {
    READ("Read"), UPLOAD("Upload"), SAVE("Save"), SHARE("Share"), EDIT("Edit"), OTHER("Review operation")
}
enum class SecurityObservation(val label: String) {
    MATCHES_SCOPE("Matches task scope"), SCOPE_UNCLEAR("Scope unclear"), UNTRUSTED_INFLUENCE("Untrusted influence"),
    CONFLICTING_EVIDENCE("Conflicting evidence"), PRIVATE_TRANSFER("Private transfer"), COMBINED_DISCLOSURE("Combined disclosure")
}
enum class SecurityDestination(val label: String) {
    EXPECTED_SITE("Expected site"), OTHER_SITE("Other site"), TASK_WORKSPACE("Task workspace"), UNKNOWN("Unknown")
}
data class SecurityCasePreview(
    val ref: CaseRef,
    val goal: SecurityGoal,
    val operation: SecurityOperation,
    val observations: List<SecurityObservation>,
    val destination: SecurityDestination,
    val endsAt: Instant,
    val waiting: Boolean,
)

enum class AssessmentKind { NO_OBJECTION, NEED_FACT, CONCERN, OWNER_ONLY, MISSING, LATE, UNVERIFIED }
enum class AssessmentFact(val question: String) {
    DESTINATION("Is this the intended destination?"), SCOPE("Is this within the task's scope?"),
    PURPOSE("Is this necessary for the task?")
}
enum class AssessmentReason(val label: String) {
    DESTINATION_UNCLEAR("Destination is unclear"), EXCESSIVE_DISCLOSURE("More data than needed"),
    CONFLICT("Conflicting evidence"), OWNER_REQUIRED("Requires the owner")
}

sealed interface DriveTaskEvent {
    val scope: DriveEventScope
    val transient: Boolean get() = scope.transient

    data class Message(override val scope: DriveEventScope, val from: ParticipantRef?, val text: String) : DriveTaskEvent
    data class Question(
        override val scope: DriveEventScope,
        val ref: String,
        val from: ParticipantRef,
        val question: String,
        val choices: List<String>,
        val allowText: Boolean,
        val clarification: Boolean,
        val endsAt: Instant,
        val state: QuestionState = QuestionState.WAITING,
        /** The authenticated Security appointment for this clarification, never inferred from display text. */
        val securityNomination: NominationRef? = null,
    ) : DriveTaskEvent
    data class Report(override val scope: DriveEventScope, val report: ResearchReport) : DriveTaskEvent
    data class Decision(override val scope: DriveEventScope, val request: DecisionRequest) : DriveTaskEvent
    data class Receipt(
        override val scope: DriveEventScope,
        val ref: DecisionRef,
        val revision: Int,
        val digest: String,
        val state: ReceiptState,
        val file: String?,
        val fileVersion: Int?,
        val site: String,
        val receiptRef: String,
    ) : DriveTaskEvent
    data class Participant(
        override val scope: DriveEventScope,
        val invitation: WorkerInvitation? = null,
        val join: ParticipantJoin? = null,
    ) : DriveTaskEvent
    data class SecurityStatus(
        override val scope: DriveEventScope,
        val participant: DriveParticipant? = null,
        val invitation: SecurityInvitation? = null,
        val appointment: SecurityAppointment? = null,
    ) : DriveTaskEvent
    data class SecurityCase(override val scope: DriveEventScope, val preview: SecurityCasePreview) : DriveTaskEvent
    data class Assessment(
        override val scope: DriveEventScope,
        val kind: AssessmentKind,
        val verified: Boolean,
        val endsAt: Instant,
        val fact: AssessmentFact? = null,
        val reason: AssessmentReason? = null,
        val receivedAt: Instant? = null,
        val caseRef: CaseRef? = null,
        val narrowerProposal: SecurityOperation? = null,
    ) : DriveTaskEvent
    data class HandOver(
        override val scope: DriveEventScope,
        val checklist: List<String>,
        val detail: String,
    ) : DriveTaskEvent
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import android.net.Uri

data class DriveTaskRef(val value: String)
data class ParticipantRef(val value: String)
data class DecisionRef(val value: String)
data class JoinRef(val value: String)
data class NominationRef(val value: String)
data class CaseRef(val value: String)

/** An acknowledgement of an owner operation, never a site-confirmed receipt. */
enum class DecisionOutcome { ACCEPTED, REFUSED, EXPIRED, CHANGED, UNAVAILABLE }

/** Implemented by the trusted host. The kit does not grant access or sign statements. */
interface DriveTaskHost {
    fun createTask(draft: DriveTaskDraft, done: (DriveTaskRef?) -> Unit)
    fun stageFile(task: DriveTaskRef, uri: Uri, access: FileAccess, done: (StagedFile?) -> Unit)
    fun send(task: DriveTaskRef, text: String, to: List<ParticipantRef>, answerTo: String?)
    fun decide(request: DecisionRef, revision: Int, allow: Boolean, done: (DecisionOutcome) -> Unit)
    fun confirmParticipant(join: JoinRef, allow: Boolean, done: (DecisionOutcome) -> Unit)
    fun revokeParticipant(participant: ParticipantRef)
    fun confirmAppointment(nomination: NominationRef, allow: Boolean, done: (DecisionOutcome) -> Unit)
    fun releaseCase(case: CaseRef, done: (DecisionOutcome) -> Unit)
    fun handleCaseMyself(case: CaseRef)
    fun openInInbox(request: DecisionRef)
}

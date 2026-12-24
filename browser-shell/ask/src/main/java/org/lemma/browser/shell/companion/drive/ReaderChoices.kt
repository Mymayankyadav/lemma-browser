// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** A missing entry is unavailable. Only the active host knows which switches are on. */
internal data class ReaderChoices(
    val task: DriveTaskRef, val session: String, val generation: Long, val tab: DriveLiveTab,
    val file: StagedFile, val people: List<DriveParticipant>, val allowed: Set<ParticipantRef>,
) {
    fun canChange(person: DriveParticipant, allow: Boolean) =
        person in people && (person.ref in allowed) != allow

    companion object {
        fun current(view: DriveTaskSnapshot, file: StagedFile, grants: Map<String, Set<ParticipantRef>>,
                    now: Instant): ReaderChoices? {
            val session = view.sessionRef?.takeIf { it.isNotBlank() } ?: return null
            val generation = view.generation?.takeIf { it > 0 } ?: return null
            val tab = view.liveTabs.lastOrNull()?.takeIf { it.profile == TabProfileKind.PERSONAL } ?: return null
            if (view.liveTabs.count { it.ref == tab.ref } != 1 || tab.version <= 0 ||
                file.access != FileAccess.MAIN_CAN_READ || file.version <= 0 || now >= file.expiresAt ||
                view.files.singleOrNull { it.ref == file.ref } != file) return null
            val allowed = grants[file.ref]?.toSet() ?: return null
            val people = view.participants.filter { it.role != ParticipantRole.SECURITY && it.live(now) }
            if (people.isEmpty() || people.any { person ->
                    person.ref.value.isBlank() || view.participants.count { it.ref == person.ref } != 1
                } || allowed.any { id -> people.none { it.ref == id } }) return null
            return ReaderChoices(view.task, session, generation, tab, file, people, allowed)
        }
    }
}

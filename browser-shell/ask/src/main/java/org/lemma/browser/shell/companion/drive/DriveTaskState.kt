// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion.drive

import org.lemma.browser.shell.profiles.TabProfileKind
import java.time.Instant

/** No serialization or disk-backed storage. A private event must identify a live tab
 * in the current session; an absent or ambiguous binding is refused.
 */
internal class DriveTaskState {
    private var task: DriveTaskRef? = null
    private var session: String? = null
    private var livePrivate = emptySet<String>()
    private val closedPrivate = mutableSetOf<String>()
    var events: List<DriveTaskEvent> = emptyList()
        private set

    fun update(snapshot: DriveTaskSnapshot, now: Instant): List<DriveTaskEvent> {
        if (task != snapshot.task || session != snapshot.sessionRef) {
            clear()
            task = snapshot.task
            session = snapshot.sessionRef
        }
        val privateTabs = snapshot.liveTabs.groupBy { it.ref }.values.mapNotNull { it.singleOrNull() }
            .filter { it.profile == TabProfileKind.PRIVATE }.map { it.ref }.toSet()
        closedPrivate.addAll(livePrivate - privateTabs)
        livePrivate = privateTabs
        events = snapshot.events.groupBy { it.scope.sequence }.values.mapNotNull { it.singleOrNull() }
            .filter { accepts(it, snapshot, now) }.sortedBy { it.scope.sequence }
        return events
    }

    fun accepts(event: DriveTaskEvent, snapshot: DriveTaskSnapshot, now: Instant): Boolean {
        val scope = event.scope
        if (scope.task != snapshot.task || scope.sequence < 0 || scope.expiresAt?.let { now >= it } == true) return false
        val isPrivate = scope.profile == TabProfileKind.PRIVATE
        if (scope.transient != isPrivate) return false
        if (scope.tabRef != null && scope.profile == null) return false
        val liveProfile = snapshot.liveTabs.singleOrNull { it.ref == scope.tabRef }?.profile
        if (liveProfile != null && liveProfile != scope.profile) return false
        if (event is DriveTaskEvent.Decision) {
            val request = event.request
            if (request.task != scope.task || request.tabRef != scope.tabRef || request.profile != scope.profile ||
                request.transient != scope.transient || request.sessionRef != scope.sessionRef) return false
        }
        if (event is DriveTaskEvent.Receipt && scope.tabRef == null) return false
        if (!isPrivate) return true
        if (scope.sessionRef == null || scope.sessionRef != snapshot.sessionRef || scope.tabRef == null) return false
        if (task == snapshot.task && session == snapshot.sessionRef && scope.tabRef in closedPrivate) return false
        return snapshot.liveTabs.singleOrNull { it.ref == scope.tabRef }?.profile == TabProfileKind.PRIVATE
    }

    fun discardEvents() { events = emptyList() }

    fun clear() {
        task = null
        session = null
        livePrivate = emptySet()
        closedPrivate.clear()
        events = emptyList()
    }
}

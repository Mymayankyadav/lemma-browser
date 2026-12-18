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
    // A sequence number is enough to prevent replay without retaining any card or receipt.
    private val retiredDecisions = mutableSetOf<Long>()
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
        events = visibleEvents(snapshot, now)
        events.filterIsInstance<DriveTaskEvent.Decision>().forEach { retireIfSuperseded(it, snapshot) }
        return events
    }

    private fun visibleEvents(snapshot: DriveTaskSnapshot, now: Instant) =
        snapshot.events.groupBy { it.scope.sequence }.values.mapNotNull { it.singleOrNull() }
            .filter { accepts(it, snapshot, now) }.sortedBy { it.scope.sequence }

    private fun retireIfSuperseded(event: DriveTaskEvent.Decision, snapshot: DriveTaskSnapshot) {
        val request = event.request
        if (request.state != DecisionState.WAITING || !DecisionBinding.current(request, snapshot) ||
            snapshot.events.any { it is DriveTaskEvent.Receipt && it.scope.task == request.task &&
                it.ref == request.ref && it.revision == request.revision }) {
            retiredDecisions.add(event.scope.sequence)
        }
    }

    /** Recheck the unfiltered host snapshot before removing expired or closed-tab events.
     * A hidden replacement or receipt must never restore the preceding Allow button.
     */
    fun decisionSnapshot(event: DriveTaskEvent.Decision, snapshot: DriveTaskSnapshot, now: Instant): DriveTaskSnapshot? {
        if (task != snapshot.task || session != snapshot.sessionRef) return null
        val visible = snapshot.copy(events = visibleEvents(snapshot, now))
        if (event !in visible.events) return null
        retireIfSuperseded(event, snapshot)
        val request = event.request
        if (request.state == DecisionState.WAITING && event.scope.sequence in retiredDecisions &&
            DecisionBinding.current(request, visible)) {
            val receipt = visible.events.filterIsInstance<DriveTaskEvent.Receipt>()
                .singleOrNull { it.ref == request.ref && it.revision == request.revision }
            if (receipt == null || !DecisionBinding.receiptMatches(request, receipt)) return null
        }
        return visible
    }

    fun currentEvent(event: DriveTaskEvent, live: DriveTaskSnapshot, now: Instant): Boolean {
        if (task != live.task || session != live.sessionRef) return false
        if (live.events.count { it.scope.sequence == event.scope.sequence } != 1 ||
            event !in live.events || !accepts(event, live, now)) return false
        // A newer event for the same interactive object retires its old controls.
        return live.events.none { newer ->
            newer.scope.task == event.scope.task && newer.scope.sequence > event.scope.sequence &&
                when (event) {
                    is DriveTaskEvent.Question -> newer is DriveTaskEvent.Question && newer.ref == event.ref
                    is DriveTaskEvent.Participant -> newer is DriveTaskEvent.Participant && event.join != null && newer.join?.ref == event.join.ref
                    is DriveTaskEvent.SecurityStatus -> newer is DriveTaskEvent.SecurityStatus
                    is DriveTaskEvent.SecurityCase -> newer is DriveTaskEvent.SecurityCase && newer.preview.ref == event.preview.ref
                    else -> false
                }
        }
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
        retiredDecisions.clear()
        events = emptyList()
    }
}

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
    private var livePrivate = emptyMap<String, Int>()
    /** A Private tab that closed or left Private, with the last tab version that belonged to that earlier life. */
    private val closedPrivate = mutableMapOf<String, Int>()
    /** The sequences of Private events by tab, and those that arrived in an earlier life. */
    private val livePrivateEvents = mutableMapOf<String, MutableSet<Long>>()
    private val closedPrivateEvents = mutableSetOf<Long>()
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
        val live = snapshot.liveTabs.groupBy { it.ref }.values.mapNotNull { it.singleOrNull() }.associateBy { it.ref }
        val privateTabs = live.values.filter { it.profile == TabProfileKind.PRIVATE }.associate { it.ref to it.version }
        for ((ref, version) in livePrivate - privateTabs.keys) closedPrivate.merge(ref, version, ::maxOf)
        for ((ref, version) in closedPrivate.toMap()) {
            val tab = live[ref] ?: continue
            // The version seen first in a new Private life is the earliest one that can belong to it.
            if (tab.profile != TabProfileKind.PRIVATE) closedPrivate[ref] = maxOf(version, tab.version)
            else if (ref !in livePrivate) closedPrivate[ref] = maxOf(version, tab.version - 1)
        }
        livePrivate = privateTabs
        for (event in snapshot.events) event.scope.takeIf { it.profile == TabProfileKind.PRIVATE }?.tabRef?.let {
            livePrivateEvents.getOrPut(it) { mutableSetOf() }.add(event.scope.sequence)
        }
        for (ref in livePrivateEvents.keys - privateTabs.keys) closedPrivateEvents += livePrivateEvents.remove(ref).orEmpty()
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
        // The same slot can become Private again. An event of an earlier life stays hidden in the new one.
        val closed = closedPrivate[scope.tabRef].takeIf { task == snapshot.task && session == snapshot.sessionRef }
        val tab = snapshot.liveTabs.singleOrNull { it.ref == scope.tabRef } ?: return false
        if (closed != null && (tab.version <= closed || !after(closed, event, snapshot))) return false
        return tab.profile == TabProfileKind.PRIVATE
    }

    /** A decision names its tab version, and a receipt has that of its decision. An event without any version belongs
     * to the life in which it first arrived.
     */
    private fun after(closed: Int, event: DriveTaskEvent, snapshot: DriveTaskSnapshot): Boolean {
        val versions = listOfNotNull(event.scope.tabVersion) + when (event) {
            is DriveTaskEvent.Decision -> listOf(event.request.tabVersion)
            is DriveTaskEvent.Receipt -> snapshot.events.filterIsInstance<DriveTaskEvent.Decision>()
                .filter { it.request.ref == event.ref && it.request.revision == event.revision }.map { it.request.tabVersion }
            else -> emptyList()
        }
        if (versions.isEmpty()) return event !is DriveTaskEvent.Receipt && event.scope.sequence !in closedPrivateEvents
        return versions.all { it > closed }
    }

    fun discardEvents() { events = emptyList() }

    fun clear() {
        task = null
        session = null
        livePrivate = emptyMap()
        closedPrivate.clear()
        livePrivateEvents.clear()
        closedPrivateEvents.clear()
        retiredDecisions.clear()
        events = emptyList()
    }
}

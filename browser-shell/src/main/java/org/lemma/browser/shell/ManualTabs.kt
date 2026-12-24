// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.util.UUID
import org.lemma.browser.shell.profiles.SwitchAdmission
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.encodePersonalProfile

internal const val MAX_TABS = 24
internal const val MAX_RECENTLY_CLOSED = 25
internal const val DAY_MILLIS = 24 * 60 * 60 * 1000L

// A reserved .invalid address persists native homes in both the legacy mirror and Room.
// Existing empty addresses keep their original meaning: restore the host's start page.
internal const val NATIVE_NEW_TAB_ADDRESS = "https://new-tab.lemma.invalid/"

internal fun manualTabStartAddress(tab: ManualTab, startPage: String): String? =
    if (tab.address == NATIVE_NEW_TAB_ADDRESS) null
    else (tab.address ?: startPage).takeUnless { it == "about:blank" }

/** A new Gecko page loads its constructor URI immediately, before site policy can be installed. */
internal fun <P> openManualTabPage(
    privateMode: Boolean,
    initialAddress: String,
    openPrivate: (String) -> P,
    openPersonal: (String) -> P,
    configure: (P) -> Unit,
    navigate: (P, String) -> Unit,
): P {
    val page = if (privateMode) openPrivate("about:blank") else openPersonal("about:blank")
    configure(page)
    if (initialAddress != "about:blank") navigate(page, initialAddress)
    return page
}

internal data class ManualTab(
    val id: String,
    val address: String? = null,
    val title: String = "",
    val lastTouchedAt: Long = 0,
    val pinned: Boolean = false,
    val groupId: String? = null,
) {
    val host: String? get() = address?.takeUnless { it == NATIVE_NEW_TAB_ADDRESS }?.let(::webAddress)?.host
}

internal data class TabSnapshot(
    val revision: Long,
    val tabs: List<ManualTab>,
    val selected: String?,
    val groups: List<TabGroup> = emptyList(),
    val recentlyClosed: List<ClosedTabs> = emptyList(),
    val switchRecovery: PersonalSwitchRecovery? = null,
    val parked: List<StoredAway<ManualTab>> = emptyList(),
    val parkedGroups: List<StoredAway<TabGroup>> = emptyList(),
)

internal data class ClosedTabs(
    val id: String,
    val tabs: List<ManualTab>,
    val groups: List<TabGroup>,
    val positions: List<Int>,
    val selected: String?,
    val replacementId: String?,
    val isGroup: Boolean = false,
    val groupPositions: List<Int> = emptyList(),
    val closedAt: Long? = null,
)

/** The Personal tray retains a start tab and persists. Private tabs are owned by the current tray. */
internal class ManualTabs(
    restored: TabSnapshot? = null,
    private val retainLastTab: Boolean,
    private val save: (previous: TabSnapshot, next: TabSnapshot) -> Unit = { _, _ -> },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = { 0L },
    private val startPage: String? = null,
) {
    // Private only keeps the ID of the current Undo token. The tray owns its short-lived contents.
    private var undoId: String? = null
    // Only replacements created in this process and never used by the owner may be discarded.
    // A URL equal to the start page is not evidence that the tab has no live browsing history.
    private val unusedReplacements = mutableSetOf<String>()
    var snapshot: TabSnapshot = (if (retainLastTab) restored else null) ?: fresh()
        private set

    internal var lineLook: () -> Boolean = { false }

    val tabGroups = TabGroups { name, colour, badge -> createGroup(name, colour, emptyList(), badge) }

    fun initialize() {
        if (snapshot.revision == 0L) commit(snapshot)
    }

    fun open(nativeHome: Boolean = false) {
        insert(listOf(NATIVE_NEW_TAB_ADDRESS.takeIf { nativeHome }))
    }

    private var preparedHome: TabSnapshot? = null
    private data class Held(val before: TabSnapshot, val replacements: Set<String>)
    private var held: Held? = null
    private var pendingRollback: TabSnapshot? = null
    val switchPending: Boolean get() = preparedHome != null || held != null || snapshot.switchRecovery != null
    val switchNeedsSave: Boolean get() = pendingRollback != null && !switchPending

    /**
     * Reserve a revision and check storage before the source retires. The new blank stays
     * out of both the live and durable trays until yes. A Personal destination that dies
     * during identity preparation cannot reopen an uncommitted ref on restart.
     */
    fun reserveSwitchHome(seed: String?): TabSnapshot? {
        if (switchPending) return null
        val before = snapshot
        if (seed == null) {
            if (before.tabs.size >= MAX_TABS) return null
            if (retainLastTab) {
                val previous = pendingRollback ?: before
                val reserved = before.copy(revision = Math.addExact(previous.revision, 1L))
                val home = ManualTab(newId(), NATIVE_NEW_TAB_ADDRESS, lastTouchedAt = now())
                val prepared = withInserted(listOf(home)).copy(revision = Math.addExact(reserved.revision, 1L))
                save(previous, reserved)
                pendingRollback = reserved
                preparedHome = prepared
                return prepared
            }
            open(nativeHome = true)
        } else {
            if (retainLastTab || before.tabs.singleOrNull()?.id != seed || before.selected != seed) return null
            remember(seed, NATIVE_NEW_TAB_ADDRESS)
        }
        val prepared = snapshot
        snapshot = before
        preparedHome = prepared
        return prepared
    }

    fun settleSwitchHome(prepared: TabSnapshot, committed: Boolean, prepare: () -> Boolean = { true }): Boolean =
        commitSwitchHome(prepared, if (committed) ({ true }) else null, prepare)

    /** Preparation may do storage work or cancel the reservation. Ask the source only after
     * rechecking it. The in-memory assignment is the very next step after commit yes. */
    fun commitSwitchHome(prepared: TabSnapshot, commit: (() -> Boolean)?, prepare: () -> Boolean): Boolean {
        if (preparedHome !== prepared) return false
        val ready = commit != null && prepare()
        if (preparedHome !== prepared) return false
        val accepted = ready && commit?.invoke() == true
        preparedHome = null
        if (accepted) {
            snapshot = prepared
            pendingRollback?.let { reserved ->
                try {
                    save(reserved, prepared)
                    pendingRollback = null
                } catch (_: java.io.IOException) {
                    // A yes is final. Keep the live tab and use the reserved revision on
                    // the next save, just like a failed source cleanup.
                }
            }
        } else restoreSwitch(pendingRollback ?: prepared, snapshot)
        return accepted
    }

    fun cancelSwitchHome() {
        preparedHome?.let { settleSwitchHome(it, false) }
    }

    /** Popups have no stored row. The host keeps the exact Page alive outside its live maps. */
    fun holdForSwitch(id: String?, admission: SwitchAdmission, profile: TabProfile): Boolean {
        if (switchPending || snapshot.switchRecovery != null || (id != null && snapshot.tabs.none { it.id == id })) return false
        val hold = Held(snapshot, unusedReplacements.toSet())
        if (id != null) {
            val recovery = if (retainLastTab) PersonalSwitchRecovery(admission.id, admission.expiresAtElapsed,
                snapshot.tabs.single { it.id == id }, snapshot.tabs.indexOfFirst { it.id == id },
                encodePersonalProfile(profile)) else null
            remove(setOf(id), record = false, switchRecovery = recovery)
        }
        held = hold
        return true
    }

    fun settleHeldSwitch(published: Boolean) {
        val hold = held ?: return
        held = null
        if (published) {
            snapshot.switchRecovery?.let {
                // Publication already won. If cleanup storage fails, the live marker is
                // still cleared; the next save compares against the actual disk snapshot
                // and removes its recovery row together with that new change.
                restoreSwitch(snapshot, finishPersonalSwitch(snapshot, true))
            }
            return
        }
        unusedReplacements.clear()
        unusedReplacements.addAll(hold.replacements)
        restoreSwitch(snapshot, hold.before)
    }

    /** The old Activity no longer has a Page to reattach. Use the held Personal row instead. */
    fun settleRecreatedSwitch(admissionId: String, published: Boolean) {
        if (snapshot.switchRecovery?.admissionId != admissionId || held != null) return
        restoreSwitch(snapshot, finishPersonalSwitch(snapshot, published))
    }

    private fun restoreSwitch(prepared: TabSnapshot, before: TabSnapshot) {
        if (prepared == before) return
        // Apply the settled live state even on a failed compensating/cleanup write. The
        // next save must use the actual stored revision and compare with the rows on disk.
        snapshot = before
        if (!retainLastTab) return
        pendingRollback = prepared
        commit(before)
    }

    /** Returns accepted input indices so the sending Personal tray can remove exactly those tabs. */
    fun openAddresses(addresses: List<String>): Set<Int> = insert(addresses).indices.toSet()

    /** Reopen a sent Personal address in its original, still-existing group in one commit. */
    fun canReopenAddress(id: String, address: String, groupId: String?): Boolean =
        retainLastTab && snapshot.tabs.size < MAX_TABS && snapshot.tabs.none { it.id == id } &&
            webAddress(address) != null && (groupId == null || snapshot.groups.any { it.id == groupId })

    fun reopenAddress(id: String, address: String, groupId: String?): Boolean {
        if (!canReopenAddress(id, address, groupId)) return false
        return insert(listOf(address), groupId).size == 1
    }

    private fun insert(addresses: List<String?>, groupId: String? = null): List<ManualTab> {
        val batch = addresses.take(MAX_TABS - snapshot.tabs.size).map {
            ManualTab(newId(), it, lastTouchedAt = now(), groupId = groupId)
        }
        if (batch.isEmpty()) return batch
        commit(withInserted(batch))
        return batch
    }

    private fun withInserted(batch: List<ManualTab>): TabSnapshot {
        val ordered = snapshot.tabs.toMutableList()
        val selectedIndex = ordered.indexOfFirst { it.id == snapshot.selected }
        val pinnedCount = ordered.count(ManualTab::pinned)
        ordered.addAll(maxOf(selectedIndex + 1, pinnedCount), batch)
        return snapshot.copy(tabs = ordered, selected = batch.last().id)
    }

    fun select(id: String) {
        if (id == snapshot.selected || snapshot.tabs.none { it.id == id }) return
        unusedReplacements.remove(id)
        val tabs = snapshot.tabs.map { if (it.id == id) it.copy(lastTouchedAt = now()) else it }
        commit(snapshot.copy(tabs = tabs, selected = id))
    }

    fun selectAdjacent(direction: Int) {
        if (direction != -1 && direction != 1) return
        val index = snapshot.tabs.indexOfFirst { it.id == snapshot.selected }
        if (index < 0) return
        snapshot.tabs.getOrNull(index + direction)?.let { select(it.id) }
    }

    fun touch(id: String) {
        unusedReplacements.remove(id)
        updateTab(id) { it.copy(lastTouchedAt = now()) }
    }

    fun remember(id: String, address: String?) {
        if (address != null && address != startPage) unusedReplacements.remove(id)
        updateTab(id) {
            if (it.address == address) it else it.copy(address = address, title = "")
        }
    }

    fun rememberTitle(id: String, title: String) = updateTab(id) { it.copy(title = title.take(512)) }

    fun pin(id: String, pinned: Boolean) {
        val tab = snapshot.tabs.firstOrNull { it.id == id } ?: return
        if (tab.pinned == pinned) return
        val tabs = snapshot.tabs.filterNot { it.id == id }.toMutableList()
        tabs.add(tabs.count(ManualTab::pinned), tab.copy(pinned = pinned))
        commit(snapshot.copy(tabs = tabs))
    }

    fun reorder(id: String, targetId: String, grouped: Boolean = true, groupMembers: Set<String>? = null) {
        val order = if (grouped) groupedTabOrder(snapshot.tabs, groupMembers) else snapshot.tabs
        val from = order.indexOfFirst { it.id == id }
        val targetIndex = order.indexOfFirst { it.id == targetId }
        if (from == targetIndex || from < 0 || targetIndex < 0) return
        val moving = order[from]
        val target = order[targetIndex]
        if (moving.pinned != target.pinned) return
        fun visibleGroup(tab: ManualTab) = tab.groupId.takeIf {
            grouped && !tab.pinned && (groupMembers == null || tab.id in groupMembers)
        }
        val targetGroup = visibleGroup(target)
        val crossesGroup = grouped && !moving.pinned && visibleGroup(moving) != targetGroup
        // A short drop reorders; joining the target group requires the separate 500 ms dwell.
        // Place outside its whole block, never at an invisible position between its members.
        val to = if (crossesGroup && targetGroup != null) {
            if (from < targetIndex) order.indexOfLast { visibleGroup(it) == targetGroup }
            else order.indexOfFirst { visibleGroup(it) == targetGroup }
        } else targetIndex
        val tabs = order.toMutableList()
        tabs.removeAt(from)
        tabs.add(to, if (crossesGroup) moving.copy(groupId = null) else moving)
        val groups = snapshot.groups.filter { group ->
            group.id != moving.groupId || tabs.any { it.groupId == group.id }
        }
        commit(snapshot.copy(tabs = pinnedFirst(tabs), groups = groups))
    }

    fun search(query: String): List<ManualTab> {
        val text = query.trim()
        return snapshot.tabs.filter { tab ->
            tab.title.contains(text, ignoreCase = true) || tab.host?.contains(text, ignoreCase = true) == true
        }
    }

    fun keepOpen(ids: Set<String>) {
        if (!retainLastTab || !lineLook() || switchPending || ids.isEmpty()) return
        val time = now()
        commit(snapshot.copy(tabs = snapshot.tabs.map { if (it.id in ids) it.copy(lastTouchedAt = time) else it }))
    }

    fun inactiveTabs(days: Int): List<ManualTab> {
        if (days !in setOf(7, 14, 21, 30)) return emptyList()
        val cutoff = now() - days * DAY_MILLIS
        return snapshot.tabs.filter { !it.pinned && it.lastTouchedAt <= cutoff }
    }

    @JvmOverloads
    fun createGroup(
        name: String, colour: TabGroupColour, ids: Collection<String>, badge: String? = null, fromTrail: Boolean = false,
    ): TabGroup {
        val group = TabGroup(UUID.randomUUID().toString(), groupName(name), colour, badge?.take(64),
            madeAt = if (lineLook() && retainLastTab) now() else null, fromTrail = fromTrail)
        assignGroup(ids, group.id, snapshot.groups + group)
        return group
    }

    /** A move leaves the durable Personal row and its original position intact. */
    fun putAway(ids: Set<String>, groupId: String? = null): Boolean {
        if (!retainLastTab || !lineLook() || switchPending) return false
        val before = snapshot
        val members = before.tabs.filter { it.id in ids }
        if (ids.size != members.size || (ids.isEmpty() && groupId == null)) return false
        if (groupId != null && (before.groups.none { it.id == groupId } ||
                before.tabs.filter { it.groupId == groupId }.mapTo(mutableSetOf(), ManualTab::id) != ids)) return false
        val time = now()
        val remaining = before.tabs.filterNot { it.id in ids }
        val replacement = if (remaining.isEmpty()) fresh().tabs.single() else null
        val open = replacement?.let(::listOf) ?: remaining
        val selectedIndex = before.tabs.indexOfFirst { it.id == before.selected }
        val selected = before.selected?.takeUnless(ids::contains)
            ?: open[selectedIndex.coerceIn(0, open.lastIndex)].id
        val affected = members.mapNotNull(ManualTab::groupId).toSet() + listOfNotNull(groupId)
        val hiddenGroups = affected - remaining.mapNotNull(ManualTab::groupId).toSet()
        val parked = before.allPages().mapIndexedNotNull { position, tab ->
            if (tab.id in ids) StoredAway(tab, position, time) else null
        }
        val parkedGroups = before.allGroups().mapIndexedNotNull { position, group ->
            if (group.id in hiddenGroups) StoredAway(group, position, time) else null
        }
        commit(before.copy(
            tabs = open, selected = selected, groups = before.groups.filterNot { it.id in hiddenGroups },
            parked = before.parked + parked, parkedGroups = before.parkedGroups + parkedGroups,
        ))
        unusedReplacements.removeAll(ids)
        replacement?.let { unusedReplacements.add(it.id) }
        return true
    }

    /** The old tray has no Put away surface. Reopen only the rows it can display, without
     * choosing, touching or starting any of the returning tabs. No parked rows means no write. */
    fun reopenWhenOff(): Boolean {
        val before = snapshot
        if (!retainLastTab || switchPending || before.parked.isEmpty() && before.parkedGroups.isEmpty() || lineLook()) {
            return false
        }
        val available = (MAX_TABS - before.tabs.size).coerceAtLeast(0)
        val hidden = before.parked.mapTo(mutableSetOf()) { it.value.id }
        val ordered = before.allPages()
        val returning = ordered.asSequence().filter { it.id in hidden }.take(available).toList()
        val activeGroups = (before.tabs + returning).mapNotNull(ManualTab::groupId).toSet()
        val occupied = before.parked.mapNotNull { it.value.groupId }.toSet()
        val parkedGroups = before.parkedGroups.filter { it.value.id in occupied && it.value.id !in activeGroups }
        if (returning.isEmpty() && parkedGroups.size == before.parkedGroups.size) return false
        hidden.removeAll(returning.map(ManualTab::id).toSet())
        val hiddenGroups = parkedGroups.mapTo(mutableSetOf()) { it.value.id }
        commit(before.copy(
            tabs = pinnedFirst(ordered.filterNot { it.id in hidden }),
            parked = before.parked.filter { it.value.id in hidden },
            groups = before.allGroups().filterNot { it.id in hiddenGroups },
            parkedGroups = parkedGroups,
        ))
        return true
    }

    /** Do not activate restored browser sessions until the owner actually opens a page. */
    fun bringBack(ids: Set<String>, groupId: String? = null): Boolean {
        if (!retainLastTab || !lineLook() || switchPending) return false
        val before = snapshot
        val restored = before.parked.filter { it.value.id in ids }
        if (ids.size != restored.size || (ids.isEmpty() && groupId == null)) return false
        if (groupId != null && (before.parkedGroups.none { it.value.id == groupId } ||
                before.parked.filter { it.value.groupId == groupId }.map { it.value.id }.toSet() != ids)) return false
        if (before.tabs.size + ids.size > MAX_TABS) return false
        val groups = restored.mapNotNull { it.value.groupId }.toSet() + listOfNotNull(groupId)
        val parked = before.parked.filterNot { it.value.id in ids }
        val hiddenPages = parked.map { it.value.id }.toSet()
        val parkedGroups = before.parkedGroups.filterNot { it.value.id in groups }
        val hiddenGroups = parkedGroups.map { it.value.id }.toSet()
        val openGroups = before.allGroups().filterNot { it.id in hiddenGroups }
        val groupIds = openGroups.map { it.id }.toSet()
        val time = now()
        val pages = before.allPages().filterNot { it.id in hiddenPages }.map { tab ->
            if (tab.id !in ids) tab else tab.copy(lastTouchedAt = time, groupId = tab.groupId?.takeIf(groupIds::contains))
        }
        commit(before.copy(tabs = pinnedFirst(pages), groups = openGroups, parked = parked, parkedGroups = parkedGroups))
        return true
    }

    /** Apply the owner's exact proposal once. Refuse stale previews and partial duplicate requests. */
    fun useGroups(
        before: TabSnapshot,
        named: List<Pair<String, List<String>>>,
        duplicates: List<TabSortingDuplicate> = emptyList(),
        colour: TabGroupColour? = null,
        fromTrail: Boolean = false,
    ): TabGroupEdit? {
        if (!retainLastTab || !lineLook() || switchPending || snapshot !== before) return null
        val removing = duplicates.flatMap { it.closeIds }.toSet()
        val assigned = named.flatMap { it.second }
        val active = before.tabs.associateBy(ManualTab::id)
        if (assigned.size != assigned.distinct().size || assigned.any { it !in active }) return null
        for (copies in duplicates) {
            val keep = active[copies.keepId]?.address?.substringBefore('#') ?: return null
            if (copies.keepId in removing || copies.closeIds.any { active[it]?.address?.substringBefore('#') != keep }) return null
        }
        val groups = before.groups.toMutableList()
        val targets = mutableMapOf<String, String>()
        var created = 0
        var reused: TabGroup? = null
        for ((raw, ids) in named) {
            val label = raw.trim().take(120).trimEnd()
            if (label.isEmpty()) return null
            val members = ids.filterNot(removing::contains)
            if (ids.isNotEmpty() && members.isEmpty()) continue
            val group = TabSorting.existingGroup(label, groups)?.also { reused = it } ?: TabGroup(
                UUID.randomUUID().toString(), label,
                colour ?: TabGroupColour.entries[groups.size % TabGroupColour.entries.size],
                madeAt = now(), fromTrail = fromTrail,
            ).also { groups.add(it); created++ }
            members.forEach { targets[it] = group.id }
        }
        val pages = before.tabs.filterNot { it.id in removing }.map { page ->
            targets[page.id]?.let { page.copy(groupId = it) } ?: page
        }
        if (pages.isEmpty()) return null
        val oldGroups = before.tabs.filter { it.id in targets || it.id in removing }.mapNotNull { it.groupId }.toSet()
        val kept = groups.filter { it.id !in oldGroups || pages.any { page -> page.groupId == it.id } }
        val selected = duplicates.firstOrNull { before.selected in it.closeIds }?.keepId ?: before.selected
        val closed = before.tabs.withIndex().filter { it.value.id in removing }.map { closed(listOf(it), null, null) }
        val recent = (closed + before.recentlyClosed).take(MAX_RECENTLY_CLOSED)
        commit(before.copy(tabs = pages, selected = selected, groups = kept, recentlyClosed = recent))
        return TabGroupEdit(before, snapshot, created, reused)
    }

    fun keepTrail(trail: TrailPages, name: String, colour: TabGroupColour): TabGroupEdit? {
        if (!retainLastTab || !lineLook() || switchPending) return null
        val before = snapshot
        val result = trail.append(before, name, colour, now(), newId) ?: return null
        val reused = before.groups.firstOrNull { it.id == result.tabs.last().groupId }
        commit(result)
        return TabGroupEdit(before, snapshot, result.groups.size - before.groups.size, reused)
    }

    fun undoGrouping(edit: TabGroupEdit): Boolean {
        if (!retainLastTab || !lineLook() || switchPending || snapshot !== edit.after) return false
        commit(edit.before)
        return true
    }

    /** Restore this time window as one write, leaving all entries untouched on overflow. */
    fun restoreAll(entries: List<ClosedTabs>): Boolean {
        if (!retainLastTab || !lineLook() || switchPending || entries.isEmpty()) return false
        val ordered = snapshot.recentlyClosed.filter { it in entries }
        if (ordered.size != entries.size) return false
        val staged = ManualTabs(snapshot, true)
        staged.unusedReplacements.addAll(unusedReplacements)
        if (!ordered.all(staged::restore)) return false
        commit(staged.snapshot)
        unusedReplacements.retainAll(staged.unusedReplacements)
        return true
    }

    fun groupTogether(id: String, targetId: String, name: String): TabGroup? {
        if (id == targetId || snapshot.tabs.none { it.id == id }) return null
        val target = snapshot.tabs.firstOrNull { it.id == targetId } ?: return null
        val existing = snapshot.groups.firstOrNull { it.id == target.groupId }
        if (existing != null) {
            addToGroup(listOf(id), existing.id)
            return existing
        }
        val colour = TabGroupColour.entries[snapshot.groups.size % TabGroupColour.entries.size]
        return createGroup(name, colour, listOf(id, targetId))
    }

    fun addToGroup(ids: Collection<String>, groupId: String) {
        if (snapshot.groups.any { it.id == groupId }) assignGroup(ids, groupId, snapshot.groups)
    }

    fun renameGroup(id: String, name: String) = updateGroup(id) { it.copy(name = groupName(name)) }

    fun changeGroupColour(id: String, colour: TabGroupColour) = updateGroup(id) { it.copy(colour = colour) }

    fun setGroupCollapsed(id: String, collapsed: Boolean) = updateGroup(id) { it.copy(collapsed = collapsed) }

    fun ungroup(id: String) {
        val tabs = snapshot.tabs.map { if (it.groupId == id) it.copy(groupId = null) else it }
        commit(snapshot.copy(tabs = tabs, groups = snapshot.groups.filterNot { it.id == id }))
    }

    fun close(id: String): ClosedTabs? = closeTabs(listOf(id))

    fun closeTabs(ids: Collection<String>): ClosedTabs? = remove(ids.toSet())

    fun closeGroup(id: String): ClosedTabs? {
        val group = snapshot.groups.firstOrNull { it.id == id } ?: return null
        return remove(snapshot.tabs.filter { it.groupId == id }.map(ManualTab::id).toSet(), group)
    }

    fun removeForPrivate(ids: Collection<String>) {
        remove(ids.toSet(), record = false)
    }

    private fun remove(ids: Set<String>, group: TabGroup? = null, record: Boolean = true,
        switchRecovery: PersonalSwitchRecovery? = null): ClosedTabs? {
        val removed = snapshot.tabs.withIndex().filter { it.value.id in ids }
        if (removed.isEmpty() && group == null) return null
        val remaining = snapshot.tabs.filterNot { it.id in ids }
        val replacement = if (remaining.isEmpty() && retainLastTab) {
            if (switchRecovery != null) ManualTab(switchRecovery.admissionId, lastTouchedAt = now())
            else fresh().tabs.single()
        } else null
        val open = replacement?.let(::listOf) ?: remaining
        val selectedIndex = snapshot.tabs.indexOfFirst { it.id == snapshot.selected }
        val selected = when {
            replacement != null -> replacement.id
            snapshot.selected !in ids -> snapshot.selected
            else -> remaining.firstOrNull { tab -> snapshot.tabs.indexOf(tab) > selectedIndex }?.id
                ?: remaining.lastOrNull()?.id
        }
        val affectedGroups = removed.mapNotNull { it.value.groupId }.toSet() + listOfNotNull(group?.id)
        // An overflow member still owns its group after the last visible member closes.
        val liveGroups = remaining.mapNotNull(ManualTab::groupId).toSet() +
            snapshot.parked.mapNotNull { it.value.groupId }
        // Keep the original row's group in the same store while recovery may still need it.
        val groups = if (switchRecovery != null) snapshot.groups else
            snapshot.groups.filter { it.id !in affectedGroups || it.id in liveGroups }
        val undo = if (record) closed(removed, group, replacement?.id) else null
        val recent = when {
            !retainLastTab || undo == null -> snapshot.recentlyClosed
            group != null || removed.size == 1 -> (listOf(undo) + snapshot.recentlyClosed).take(MAX_RECENTLY_CLOSED)
            else -> (removed.map { closed(listOf(it), null, replacement?.id) } + snapshot.recentlyClosed)
                .take(MAX_RECENTLY_CLOSED)
        }
        commit(snapshot.copy(tabs = open, selected = selected, groups = groups, recentlyClosed = recent,
            switchRecovery = switchRecovery ?: snapshot.switchRecovery))
        unusedReplacements.removeAll(ids)
        replacement?.let { unusedReplacements.add(it.id) }
        if (undo != null) undoId = undo.id
        return undo
    }

    private fun closed(removed: List<IndexedValue<ManualTab>>, group: TabGroup?, replacementId: String?): ClosedTabs {
        val tabs = removed.map { it.value }
        val groupIds = tabs.mapNotNull(ManualTab::groupId).toSet() + listOfNotNull(group?.id)
        val groups = snapshot.groups.withIndex().filter { it.value.id in groupIds }
        return ClosedTabs(
            UUID.randomUUID().toString(), tabs, groups.map { it.value },
            removed.map { it.index }, snapshot.selected?.takeIf { id -> tabs.any { it.id == id } },
            replacementId, isGroup = group != null, groupPositions = groups.map { it.index },
            closedAt = if (lineLook() && retainLastTab) now() else null,
        )
    }

    fun restore(entry: ClosedTabs): Boolean {
        val closed = snapshot.recentlyClosed.firstOrNull { it.id == entry.id }
            ?: entry.takeIf { it.id == undoId } ?: return false
        val restoring = closed.tabs.map(ManualTab::id).toSet()
        val needsReplacementSlot = snapshot.tabs.size + restoring.size > MAX_TABS
        val open = snapshot.tabs.filterNot {
            snapshot.tabs.size == 1 && (it.id == closed.replacementId || needsReplacementSlot) &&
                it.id in unusedReplacements &&
                !it.pinned && it.groupId == null
        }.toMutableList()
        if (open.size + restoring.size > MAX_TABS || open.any { it.id in restoring }) return false
        closed.tabs.zip(closed.positions).forEach { (tab, position) -> open.add(position.coerceIn(0, open.size), tab) }
        val groups = snapshot.groups.toMutableList()
        closed.groups.forEachIndexed { index, group ->
            if (groups.none { it.id == group.id }) {
                val position = closed.groupPositions.getOrNull(index) ?: groups.size
                groups.add(position.coerceIn(0, groups.size), group)
            }
        }
        val selected = closed.selected ?: snapshot.selected?.takeIf { id -> open.any { it.id == id } }
            ?: open.firstOrNull()?.id
        val recent = snapshot.recentlyClosed.filterNot { recent ->
            recent.id == closed.id || recent.tabs.any { it.id in restoring }
        }
        commit(snapshot.copy(tabs = pinnedFirst(open), selected = selected, groups = groups, recentlyClosed = recent))
        unusedReplacements.retainAll(open.map(ManualTab::id).toSet())
        if (closed.id == undoId) undoId = null
        return true
    }

    private fun updateTab(id: String, change: (ManualTab) -> ManualTab) {
        val tabs = snapshot.tabs.map { if (it.id == id) change(it) else it }
        commit(snapshot.copy(tabs = tabs))
    }

    private fun updateGroup(id: String, change: (TabGroup) -> TabGroup) {
        val groups = snapshot.groups.map { if (it.id == id) change(it) else it }
        commit(snapshot.copy(groups = groups))
    }

    private fun assignGroup(ids: Collection<String>, groupId: String, groups: List<TabGroup>) {
        val reassign = ids.toSet()
        val affected = snapshot.tabs.filter { it.id in reassign }.mapNotNull(ManualTab::groupId).toSet()
        val tabs = snapshot.tabs.map { if (it.id in reassign) it.copy(groupId = groupId) else it }
        val used = tabs.mapNotNull(ManualTab::groupId).toSet()
        commit(snapshot.copy(tabs = tabs, groups = groups.filter { it.id !in affected || it.id in used }))
    }

    private fun groupName(name: String): String = name.trim().take(120).also { require(it.isNotEmpty()) }

    private fun pinnedFirst(tabs: List<ManualTab>): List<ManualTab> = tabs.sortedByDescending(ManualTab::pinned)

    private fun commit(candidate: TabSnapshot) {
        if (switchPending) throw java.io.IOException("Profile switch awaiting source retirement")
        val previous = pendingRollback ?: snapshot
        if (previous.revision != 0L && previous == candidate) return
        val next = candidate.copy(revision = Math.addExact(previous.revision, 1))
        if (retainLastTab) save(previous, next)
        pendingRollback = null
        snapshot = next
    }

    private fun fresh(): TabSnapshot {
        val tab = ManualTab(newId(), lastTouchedAt = now())
        return TabSnapshot(0L, listOf(tab), tab.id)
    }
}

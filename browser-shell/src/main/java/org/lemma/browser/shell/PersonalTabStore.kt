// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.lemma.browser.shell.profiles.PendingAdmission
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Empty addresses restore the start page. Login query and fragment data stay in the live tab. */
internal class PersonalTabStore(
    private val file: File,
    private val startPage: String,
    internal val persistence: Persistence? = null,
    private val restoreSwitchProfile: (PersonalSwitchRecovery) -> Unit = {},
) : AutoCloseable {
    interface Persistence : AutoCloseable {
        fun load(): TabSnapshot?
        fun save(previous: TabSnapshot, next: TabSnapshot)
    }

    fun addressFor(location: String): String? {
        if (location == startPage || location.length !in 1..MAX_ADDRESS) return null
        val address = webAddress(location) ?: return null
        return location.takeIf { address.rawQuery == null && address.rawFragment == null }
    }

    // A page intentionally left out for privacy must not be described as a length failure.
    fun tooLongForRestore(location: String): Boolean {
        if (location == startPage || location.length <= MAX_ADDRESS) return false
        val address = webAddress(location) ?: return false
        return address.rawQuery == null && address.rawFragment == null
    }

    /** Observers may inspect groups while the owning tray has an unsettled switch. */
    @Throws(IOException::class)
    fun readSnapshot(): TabSnapshot? = synchronized(disk) {
        if (persistence == null) loadLegacy() else persistence.load()
    }

    /** Startup recovery belongs to the new owning tray, never to a live group observer. */
    @Throws(IOException::class)
    fun load(): TabSnapshot? = synchronized(disk) {
        val snapshot = readSnapshot()
        val recovery = snapshot?.switchRecovery ?: return@synchronized snapshot
        val id = recovery.admissionId
        if (PendingAdmission.find(id) != null) return@synchronized snapshot
        finishStoredSwitch(snapshot, id in awaitingCleanup)
    }

    // A live owner may already have taken the final decision on Binder while its UI work
    // is queued. Keep the replacement model frozen at the held revision in both cases.
    fun followSwitch(tabs: ManualTabs, settled: (Boolean) -> Unit): Boolean {
        val record = tabs.snapshot.switchRecovery ?: return false
        val owner = PendingAdmission.find(record.admissionId) ?: return false
        owner.attach(this) { published ->
            val saved = try {
                tabs.settleRecreatedSwitch(record.admissionId, published)
                true
            } catch (_: IOException) {
                false
            }
            settled(saved)
        }
        return true
    }

    /** Leave only this application-backed store, never the closing Activity or its pages. */
    fun leaveSwitch(id: String) {
        PendingAdmission.find(id)?.detach(this) { published ->
            synchronized(disk) {
                try {
                    val snapshot = readSnapshot()
                    if (snapshot?.switchRecovery?.admissionId == id) finishStoredSwitch(snapshot, published)
                } catch (_: IOException) {
                    // An unsuccessful rejection write already has a recoverable row. A
                    // successful switch must also stay retired on a same-process reopen.
                    if (published) awaitingCleanup.add(id)
                } finally {
                    close()
                }
            }
        }
    }

    private fun restoreIdentity(recovery: PersonalSwitchRecovery) {
        // If either write is interrupted the recovery row remains. Reapplying the
        // original Personal identity is idempotent and never publishes Private state.
        try {
            restoreSwitchProfile(recovery)
        } catch (failure: RuntimeException) {
            throw IOException("Could not restore the Personal tab identity", failure)
        }
    }

    private fun finishStoredSwitch(snapshot: TabSnapshot, published: Boolean): TabSnapshot {
        val next = finishPersonalSwitch(snapshot, published)
        save(snapshot, next)
        return next
    }

    private fun loadLegacy(): TabSnapshot? {
        if (!file.isFile || file.length() !in 1..MAX_BYTES) return null
        val content = file.readText()
        val hasRecovery = content.lineSequence().any { it.startsWith(PERSONAL_SWITCH_LEGACY_PREFIX) }
        fun invalid(): TabSnapshot? {
            if (hasRecovery) throw IOException("Invalid Personal snapshot with pending recovery")
            return null
        }
        if (!content.endsWith('\n')) return invalid()
        val lines = content.dropLast(1).split('\n')
        val pending = lines.withIndex().filter { it.value.startsWith(PERSONAL_SWITCH_LEGACY_PREFIX) }
        if (pending.isNotEmpty() && (pending.size != 1 || pending.single().index != lines.lastIndex)) return invalid()
        val recovery = pending.singleOrNull()?.value?.removePrefix(PERSONAL_SWITCH_LEGACY_PREFIX)
            ?.let(::readPersonalSwitchRecovery)
        val header = lines.first().split('\t')
        if (header.size != 4 || header[0] != VERSION) return invalid()
        val revision = header[1].toLongOrNull()?.takeIf { it in 1 until Long.MAX_VALUE } ?: return invalid()
        val rows = header[3].toIntOrNull()?.takeIf { it in 1..MAX_TABS } ?: return invalid()
        if (lines.size != rows + 1 + (if (recovery == null) 0 else 1)) return invalid()
        val tabs = lines.drop(1).take(rows).asSequence().mapNotNull { row ->
            val fields = row.split('\t')
            if (fields.size != 2 || !TAB_ID.matches(fields[0])) null
            else ManualTab(fields[0], addressFor(fields[1]))
        }.distinctBy(ManualTab::id).take(MAX_TABS).toList()
        if (tabs.isEmpty()) return invalid()
        val selected = tabs.firstOrNull { it.id == header[2] }?.id ?: tabs.first().id
        return TabSnapshot(revision, tabs, selected, switchRecovery = recovery?.let {
            it.copy(tab = safeTab(it.tab))
        })
    }

    @Throws(IOException::class)
    fun save(previous: TabSnapshot, next: TabSnapshot) = synchronized(disk) {
        // A failed cleanup must never turn a committed switch into recovery just because
        // an Activity was recreated. Keep only its ID until a successful cleanup write.
        val settled = previous.switchRecovery?.takeIf { next.switchRecovery == null }
        if (settled != null) {
            if (next.tabs.any { it.id == settled.tab.id }) restoreIdentity(settled)
            else awaitingCleanup.add(settled.admissionId)
        }
        val after = safeSnapshot(next)
        if (persistence == null) {
            if ((loadLegacy()?.revision ?: 0L) != previous.revision) throw IOException("Stale personal tab snapshot")
            writeLegacy(after)
        } else {
            val before = safeSnapshot(previous)
            persistence.save(before, after)
            if (previous.revision == 0L || before.selected != after.selected || legacyTabs(before) != legacyTabs(after) ||
                before.switchRecovery != after.switchRecovery) {
                // Room is already committed. A failed compatibility write must not roll back the live state.
                try {
                    writeLegacy(after)
                } catch (_: IOException) {
                    // A later change to the open tabs can update the B7 mirror.
                }
            }
        }
        if (settled != null) awaitingCleanup.remove(settled.admissionId)
    }

    private fun safeSnapshot(snapshot: TabSnapshot) = snapshot.copy(
        tabs = snapshot.tabs.map(::safeTab),
        parked = snapshot.parked.map { it.copy(value = safeTab(it.value)) },
        recentlyClosed = snapshot.recentlyClosed.map { it.copy(tabs = it.tabs.map(::safeTab)) },
        switchRecovery = snapshot.switchRecovery?.let { it.copy(tab = safeTab(it.tab)) },
    )

    private fun safeTab(tab: ManualTab): ManualTab {
        val safeAddress = tab.address?.let(::addressFor)
        val title = if (safeAddress != null || tab.address == null || tab.address == startPage) tab.title else ""
        return tab.copy(address = safeAddress, title = title)
    }

    private fun legacyTabs(snapshot: TabSnapshot) = snapshot.tabs.map { it.id to it.address }

    private fun writeLegacy(next: TabSnapshot) {
        val content = buildString {
            append(VERSION).append('\t').append(next.revision).append('\t').append(next.selected)
                .append('\t').append(next.tabs.size).append('\n')
            next.tabs.forEach { tab ->
                append(tab.id).append('\t').append(tab.address.orEmpty()).append('\n')
            }
            next.switchRecovery?.let { recovery ->
                append(PERSONAL_SWITCH_LEGACY_PREFIX).append(writePersonalSwitchRecovery(recovery)).append('\n')
            }
        }
        val buffer = content.toByteArray(Charsets.UTF_8)
        if (buffer.size > MAX_BYTES) throw IOException("Personal tab snapshot is too large")
        val pending = File.createTempFile(file.name, ".pending", file.parentFile)
        try {
            FileOutputStream(pending).use { stream ->
                stream.write(buffer)
                stream.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    override fun close() = synchronized(disk) { persistence?.close() ?: Unit }

    companion object {
        const val LEGACY_FILE_NAME = "manual-personal-tabs.v1"
        private const val VERSION = "lemma-tabs-v1"
        private const val MAX_ADDRESS = 2048
        private const val MAX_BYTES = 64 * 1024L
        private val TAB_ID = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val disk = Any()
        private val awaitingCleanup = mutableSetOf<String>()
    }
}

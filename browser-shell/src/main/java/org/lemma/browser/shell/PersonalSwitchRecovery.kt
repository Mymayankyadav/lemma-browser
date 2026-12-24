// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Base64
import org.lemma.browser.shell.profiles.decodePersonalProfile

/** Only an original Personal row and its own identity; never destination or Private state. */
internal data class PersonalSwitchRecovery(
    val admissionId: String,
    val expiresAtElapsed: Long,
    val tab: ManualTab,
    val position: Int,
    val profileRecord: String,
    val status: String = "held",
)

internal const val PERSONAL_SWITCH_ROW_PREFIX = "b49-switch:"
internal const val PERSONAL_SWITCH_LEGACY_PREFIX = "b49-switch-v1\t"
private val switchRowId = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal fun writePersonalSwitchRecovery(record: PersonalSwitchRecovery): String {
    validateRecovery(record)
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
        out.writeUTF("b49-switch-v1")
        out.writeUTF(record.admissionId)
        out.writeLong(record.expiresAtElapsed)
        out.writeUTF(record.status)
        out.writeUTF(record.profileRecord)
        out.writeInt(record.position)
        with(record.tab) {
            out.writeUTF(id)
            out.writeBoolean(address != null)
            address?.let(out::writeUTF)
            out.writeUTF(title)
            out.writeLong(lastTouchedAt)
            out.writeBoolean(pinned)
            out.writeBoolean(groupId != null)
            groupId?.let(out::writeUTF)
        }
    }
    return Base64.getEncoder().encodeToString(bytes.toByteArray())
}

internal fun readPersonalSwitchRecovery(payload: String): PersonalSwitchRecovery = try {
    require(payload.length in 1..32_768)
    DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(payload))).use { input ->
        require(input.readUTF() == "b49-switch-v1")
        val admissionId = input.readUTF()
        val deadline = input.readLong()
        val status = input.readUTF()
        val profile = input.readUTF()
        val position = input.readInt()
        val tab = ManualTab(input.readUTF(), if (input.readBoolean()) input.readUTF() else null,
            input.readUTF(), input.readLong(), input.readBoolean(),
            if (input.readBoolean()) input.readUTF() else null)
        require(input.available() == 0)
        PersonalSwitchRecovery(admissionId, deadline, tab, position, profile, status).also(::validateRecovery)
    }
} catch (failure: Exception) {
    throw IOException("Invalid Personal switch recovery row", failure)
}

private fun validateRecovery(record: PersonalSwitchRecovery) {
    require(switchRowId.matches(record.admissionId) && switchRowId.matches(record.tab.id))
    require(record.admissionId != record.tab.id && record.expiresAtElapsed > 0L)
    require(record.status == "held" && record.position in 0 until MAX_TABS)
    require(record.tab.title.length <= 512 && (record.tab.address?.length ?: 0) <= 2048)
    require(record.tab.groupId == null || switchRowId.matches(record.tab.groupId))
    require(decodePersonalProfile(record.profileRecord) != null)
}

/** The generated last-tab placeholder uses the admission ID, so recovery never removes a peer. */
internal fun recoverPersonalSwitch(snapshot: TabSnapshot): TabSnapshot {
    val record = snapshot.switchRecovery ?: return snapshot
    val tabs = snapshot.tabs.filterNot { it.id == record.admissionId || it.id == record.tab.id }.toMutableList()
    if (tabs.size >= MAX_TABS) throw IOException("Personal switch recovery has no source slot")
    tabs.add(record.position.coerceIn(0, tabs.size), record.tab)
    return snapshot.copy(revision = Math.addExact(snapshot.revision, 1L), tabs = tabs,
        selected = record.tab.id, switchRecovery = null)
}

/** The terminal write removes the reserved row and, on rejection, restores the original row. */
internal fun finishPersonalSwitch(snapshot: TabSnapshot, published: Boolean): TabSnapshot {
    val record = snapshot.switchRecovery ?: return snapshot
    if (!published) return recoverPersonalSwitch(snapshot)
    val groups = snapshot.groups.filter { group ->
        group.id != record.tab.groupId || snapshot.tabs.any { it.groupId == group.id }
    }
    return snapshot.copy(revision = Math.addExact(snapshot.revision, 1L), switchRecovery = null, groups = groups)
}

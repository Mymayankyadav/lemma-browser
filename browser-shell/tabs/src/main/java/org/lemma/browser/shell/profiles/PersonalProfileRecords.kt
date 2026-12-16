// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import android.content.Context

/** Only Personal tab identity is durable. Never construct this store in a Private browser. */
internal class PersonalProfileRecords(context: Context) {
    private val preferences = context.getSharedPreferences("b49-personal-tab-profiles", Context.MODE_PRIVATE)

    fun allocateRef(): String {
        val next = preferences.getLong("next", 1L)
        check(next > 0 && next % 2 == 1L)
        check(preferences.edit().putLong("next", Math.addExact(next, 2L)).commit())
        return "tab-$next"
    }

    fun privateRefFloor(): Long = PrivateProfileRefs.floorAbove(preferences.all.asSequence()
        .filter { it.key.startsWith("tab:") }
        .mapNotNull { (it.value as? String)?.let(::decodePersonalProfile) })

    fun read(id: String): TabProfile? =
        preferences.getString("tab:$id", null)?.let(::decodePersonalProfile)

    fun write(id: String, profile: TabProfile) {
        check(preferences.edit().putString("tab:$id", encodePersonalProfile(profile)).commit())
    }

    /** A reserved destination ID was never published. Do not retain its failed staged identity. */
    fun discardUnpublished(id: String, profile: TabProfile) {
        if (read(id) == profile) preferences.edit().remove("tab:$id").apply()
    }

    fun retain(ids: Set<String>) {
        val obsolete = preferences.all.keys.filter { it.startsWith("tab:") && it.removePrefix("tab:") !in ids }
        if (obsolete.isEmpty()) return
        val editor = preferences.edit()
        obsolete.forEach { editor.remove(it) }
        editor.apply()
    }
}

internal fun encodePersonalProfile(profile: TabProfile): String {
    require(profile.kind == TabProfileKind.PERSONAL && profile.context == "personal")
    return listOf(profile.ref, profile.version.toString(), profile.openerRef.orEmpty(),
        profile.openerVersion?.toString().orEmpty()).joinToString("|")
}

internal fun decodePersonalProfile(record: String): TabProfile? {
    val parts = record.split('|')
    if (parts.size != 4) return null
    val ref = parts[0]
    val version = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val validRef = Regex("tab-[1-9][0-9]*")
    if (!validRef.matches(ref)) return null
    val opener = parts[2].ifEmpty { null }
    val openerVersion = parts[3].toIntOrNull()?.takeIf { it > 0 }
    if (opener == null) {
        if (parts[3].isNotEmpty()) return null
    } else if (!validRef.matches(opener) || openerVersion == null) return null
    return TabProfile(ref, TabProfileKind.PERSONAL, version, opener, openerVersion, "personal")
}

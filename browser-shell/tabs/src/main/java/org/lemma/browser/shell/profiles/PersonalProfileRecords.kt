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

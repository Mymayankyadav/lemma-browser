// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import android.content.Context
import android.content.SharedPreferences

/** Only Personal tab identity is durable. Never construct this store in a Private browser. */
internal class PersonalProfileRecords(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("b49-personal-tab-profiles", Context.MODE_PRIVATE))

    /**
     * The next reference is unique in this process even when storage is full: preferences keep a failed change in
     * memory. Every later write stores the counter together with the identities that use it, or none of them.
     */
    fun allocateRef(): String {
        val next = preferences.getLong("next", 1L)
        check(next > 0 && next % 2 == 1L)
        preferences.edit().putLong("next", Math.addExact(next, 2L)).commit()
        return "tab-$next"
    }

    fun privateRefFloor(): Long = PrivateProfileRefs.floorAbove(preferences.all.asSequence()
        .filter { it.key.startsWith("tab:") }
        .mapNotNull { (it.value as? String)?.let(::decodePersonalProfile) })

    fun read(id: String): TabProfile? =
        preferences.getString("tab:$id", null)?.let(::decodePersonalProfile)

    /** A profile switch cannot continue unless the identity it hands over is on disk. */
    fun write(id: String, profile: TabProfile) = check(store(id, profile))

    /**
     * The identity of a tab that is already open or restored. A failed write cannot make that tab unusable: it keeps
     * this identity until the browser closes, and gets a new one if the identity was still not stored by then.
     */
    fun remember(id: String, profile: TabProfile) {
        store(id, profile)
    }

    private fun store(id: String, profile: TabProfile) =
        preferences.edit().putString("tab:$id", encodePersonalProfile(profile)).commit()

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

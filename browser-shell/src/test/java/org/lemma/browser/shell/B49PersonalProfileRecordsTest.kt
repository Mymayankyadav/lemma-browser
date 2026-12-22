// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.lemma.browser.shell.profiles.PersonalProfileRecords
import org.lemma.browser.shell.profiles.TabProfile
import org.lemma.browser.shell.profiles.TabProfileKind

class B49PersonalProfileRecordsTest {
    private fun personal(ref: String) = TabProfile(ref, TabProfileKind.PERSONAL, 1, null, null, "personal")

    @Test fun onlyADocumentWithoutAnAddressReportsNothingButItsEdits() {
        for (address in listOf("about:srcdoc", "about:blank", "about:blank#draft", "about:srcdoc?x")) {
            assertTrue(address, inheritedDocument(address))
        }
        for (address in listOf(null, "", "about:config", "about:blankish", "https://example.invalid/", "data:text/html,x",
            "https://example.invalid/about:blank")) {
            assertFalse(address.toString(), inheritedDocument(address))
        }
    }

    @Test fun fullStorageKeepsOpenTabsUsableAndNeverReusesAReference() {
        val storage = Storage()
        val records = PersonalProfileRecords(storage)
        val first = personal(records.allocateRef()).also { records.remember("a", it) }
        storage.full = true
        val second = personal(records.allocateRef()).also { records.remember("b", it) }
        val third = personal(records.allocateRef()).also { records.remember("c", it) }
        assertEquals(3, setOf(first.ref, second.ref, third.ref).size)
        assertEquals("The open tab keeps its identity", second, records.read("b"))
        assertThrows("A switch still needs a stored identity", IllegalStateException::class.java) {
            records.write("b", second.copy(version = 2))
        }

        // The browser closes before any later write succeeds: the counter and its identities go together.
        val restarted = PersonalProfileRecords(storage.restart())
        assertEquals(first, restarted.read("a"))
        assertNull(restarted.read("b"))
        val replacement = personal(restarted.allocateRef()).also { restarted.remember("b", it) }
        assertFalse(replacement.ref == first.ref)

        // With space again, the next write stores everything that was still waiting.
        storage.full = false
        val fourth = personal(records.allocateRef()).also { records.remember("d", it) }
        val recovered = PersonalProfileRecords(storage.restart())
        assertEquals(listOf(first, third, fourth), listOf("a", "c", "d").map(recovered::read))
        assertFalse(recovered.allocateRef() in setOf(first.ref, second.ref, third.ref, fourth.ref))
    }

    /** Android's contract: a failed commit stays in memory, and each write stores the complete file. */
    private class Storage(private val stored: MutableMap<String, Any> = mutableMapOf()) : SharedPreferences {
        private val memory = stored.toMutableMap()
        var full = false

        fun restart() = Storage(stored.toMutableMap())

        override fun getAll(): Map<String, *> = memory
        override fun getString(key: String, default: String?) = memory[key] as String? ?: default
        override fun getStringSet(key: String, default: Set<String>?) = default
        override fun getInt(key: String, default: Int) = default
        override fun getLong(key: String, default: Long) = memory[key] as Long? ?: default
        override fun getFloat(key: String, default: Float) = default
        override fun getBoolean(key: String, default: Boolean) = default
        override fun contains(key: String) = key in memory
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit(): SharedPreferences.Editor = Change()

        private inner class Change : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private fun put(key: String, value: Any?) = apply { changes[key] = value }
            override fun putString(key: String, value: String?) = put(key, value)
            override fun putStringSet(key: String, value: Set<String>?) = put(key, value)
            override fun putInt(key: String, value: Int) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putFloat(key: String, value: Float) = put(key, value)
            override fun putBoolean(key: String, value: Boolean) = put(key, value)
            override fun remove(key: String) = put(key, null)
            override fun clear() = apply { memory.keys.forEach { changes[it] = null } }
            override fun apply() { commit() }
            override fun commit(): Boolean {
                for ((key, value) in changes) if (value == null) memory.remove(key) else memory[key] = value
                if (full) return false
                stored.clear()
                stored.putAll(memory)
                return true
            }
        }
    }
}

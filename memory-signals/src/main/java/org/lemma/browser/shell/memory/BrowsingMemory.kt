// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.memory

enum class MemoryCategory { MUSIC, FOOD, LEARNING, SHOPPING, NEWS, HOBBIES }

data class BrowsingMemory(val id: String, val category: MemoryCategory, val text: String)

/** Receives generated drafts in the local inbox. */
fun interface MemorySink {
    fun propose(memories: List<BrowsingMemory>)
}

/** Called only after the owner keeps a memory. The stable ID is the delivery idempotency key. */
fun interface KeptMemorySink {
    fun keep(memory: BrowsingMemory): Boolean
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import java.util.UUID

/** In-memory Strict roots. A closed root is never assigned to a new standalone tab. */
internal class PrivateContexts(private val clear: (String) -> Unit) {
    private val references = mutableMapOf<String, Int>()

    fun newRoot(): String = "private-${UUID.randomUUID()}"

    fun retain(id: String) {
        references[id] = (references[id] ?: 0) + 1
    }

    fun release(id: String) {
        val count = references[id] ?: return
        if (count > 1) references[id] = count - 1
        else {
            references.remove(id)
            clear(id)
        }
    }
}

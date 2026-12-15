// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.profiles

import java.util.UUID

/** In-memory Strict roots. A closed root is never assigned to a new standalone tab. */
internal class PrivateContexts(private val clear: (String) -> Unit) {
    private val references = mutableMapOf<String, Int>()

    private var stopped = false

    fun newRoot(): String {
        check(!stopped)
        return "private-${UUID.randomUUID()}"
    }

    fun retain(id: String) {
        check(!stopped)
        references[id] = (references[id] ?: 0) + 1
    }

    /** Stop/host exit: retire every live root now; late session drains clear once more
     * after Gecko has actually closed, so a closing session cannot repopulate its root. */
    fun stop() {
        if (stopped) return
        stopped = true
        references.keys.toList().forEach(clear)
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

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.autofill

/** One instance per verified top document. Never holds text, labels or Autofill values. */
internal class PhoneBoxes {
    enum class Change { SHOW, DISMISS, REQUEST }
    var revision = 0
        private set
    var count = 0
        private set
    private var shown = false
    private var asking = false

    fun receive(version: Int, boxes: Int, event: String): Change? {
        if (version <= revision || boxes !in 0..100 || event !in setOf("filled", "changed", "request")) return null
        val requested = asking && version == revision + 1 && boxes == count && boxes > 0
        revision = version
        count = boxes
        asking = false
        shown = event == "filled" && boxes > 0
        return when {
            shown -> Change.SHOW
            event == "request" && requested -> Change.REQUEST
            else -> Change.DISMISS
        }
    }

    fun choose(version: Int, command: String): Boolean {
        if (!shown || revision != version || command !in setOf("another", "clear", "next", "good")) return false
        shown = false
        asking = command == "another"
        return true
    }
}

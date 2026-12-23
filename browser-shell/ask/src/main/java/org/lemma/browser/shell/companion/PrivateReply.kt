// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.companion

/** Read-only state for an already admitted, transient Private question. Never part of the thread. */
interface PrivateCompanionConnection : PrivateCompanionLiveSession {
    /** Only returns a pending code after Send. Never issues a code or starts a request. */
    fun openCode(): String?
    val answersHere: Boolean
}

/** Avoid generated string representations of live values. */
internal class PrivateReply private constructor(val code: String?, val answersHere: Boolean) {
    companion object {
        private val form = Regex("[IO01][A-HJ-NP-Z2-9]{2}-[A-HJ-NP-Z2-9]{3}")
        val external = PrivateReply(null, false)
        fun from(code: String?, answersHere: Boolean): PrivateReply =
            PrivateReply(code?.takeIf { it.length == 7 && form.matches(it) }, answersHere)

        fun acceptsAnswer(live: PrivateCompanionLiveSession?, text: String): Boolean {
            if (live !is PrivateCompanionConnection) return live != null
            return text.isNotBlank() && !form.matches(text) && runCatching { live.answersHere }.getOrDefault(false)
        }

        fun current(live: PrivateCompanionLiveSession?, pending: Boolean): PrivateReply {
            val source = live as? PrivateCompanionConnection ?: return external
            return runCatching { from(if (pending) source.openCode() else null, source.answersHere) }
                .getOrDefault(external)
        }
    }
}

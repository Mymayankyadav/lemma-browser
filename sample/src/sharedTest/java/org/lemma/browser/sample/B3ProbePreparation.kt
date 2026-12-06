// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

internal class B3ProbePreparation<Reply : Any> {
    var reply: Reply? = null

    fun <Target : Any> poll(
        requestFresh: (() -> Unit)? = null,
        resolve: (Reply) -> Target?,
    ): Target? {
        val snapshot = reply ?: return null
        val target = resolve(snapshot)
        if (target == null && requestFresh != null) {
            reply = null
            requestFresh()
        }
        return target
    }
}

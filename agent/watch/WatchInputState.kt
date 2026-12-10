// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent.watch

/** One owner-confirmed attachment. A step waiting on geometry must retain the same permit. */
class WatchInputState {
    class Permit internal constructor()

    var permit: Permit? = Permit()
        private set

    fun pause() { permit = null }

    fun resumeFromOwner() {
        if (permit == null) permit = Permit()
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.agent

import android.os.Handler
import android.os.Looper
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession

/** Keep the opener and its unopened child alive until Gecko consumes the new-session response. */
internal class GeckoPopupHandoff {
    private val main = Handler(Looper.getMainLooper())
    private val pending = mutableSetOf<GeckoSession>()
    private val retired = mutableSetOf<GeckoSession>()

    fun handOff(opener: GeckoSession, create: () -> GeckoSession?): GeckoResult<GeckoSession> {
        val response = GeckoResult<GeckoSession>(main)
        main.post {
            if (!opener.isOpen || !pending.add(opener)) {
                response.complete(null)
                return@post
            }
            val child = runCatching(create).getOrNull()
            if (child == null || opener in retired) {
                response.complete(null)
                finish(opener)
                child?.let(::close)
            } else {
                pending.add(child)
                response.complete(child)
                main.post {
                    finish(opener)
                    finish(child)
                }
            }
        }
        return response
    }

    fun close(session: GeckoSession) {
        if (session in pending) retired.add(session)
        else release(session)
    }

    private fun finish(session: GeckoSession) {
        pending.remove(session)
        if (retired.remove(session)) release(session)
    }

    /**
     * Gecko keeps a session it has opened reachable from native code after close(). Drop the Drive tab's callbacks,
     * and the payment guard's wrapper around them, so a closed tab cannot keep its browser or activity alive.
     */
    private fun release(session: GeckoSession) {
        if (session.isOpen) session.close()
        session.contentDelegate = null
        session.progressDelegate = null
        session.navigationDelegate = null
        session.scrollDelegate = null
        session.historyDelegate = null
        session.promptDelegate = null
        session.permissionDelegate = null
        session.mediaSessionDelegate = null
        session.selectionActionDelegate = null
        session.textInput.setDelegate(null)
    }
}

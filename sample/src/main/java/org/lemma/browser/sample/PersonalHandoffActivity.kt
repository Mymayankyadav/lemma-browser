// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.lemma.browser.shell.profiles.PersonalHandoff

/** Not exported: an outside app cannot supply a fake Personal capability to the launcher. */
class PersonalHandoffActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        val request = PersonalHandoff.receiveRequest(intent)
        setIntent(Intent(this, PersonalHandoffActivity::class.java))
        if (request != null) {
            PendingPersonalOpen.offer(request)
            try {
                startActivity(Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            } catch (_: RuntimeException) {
                PendingPersonalOpen.clear()
            }
        }
        finish()
    }
}

/** In-process one-use mailbox; never place a private URL in a MainActivity intent. */
internal object PendingPersonalOpen {
    private val main = Handler(Looper.getMainLooper())
    private var pending: PersonalHandoff.ReceivedPersonalOpen? = null
    private var deadline = 0L
    private val expiry = Runnable { clear() }

    fun offer(request: PersonalHandoff.ReceivedPersonalOpen) {
        clear()
        pending = request
        deadline = SystemClock.elapsedRealtime() + 10_000L
        main.postDelayed(expiry, 10_000L)
    }

    fun take(): PersonalHandoff.ReceivedPersonalOpen? {
        if (SystemClock.elapsedRealtime() >= deadline) {
            clear()
            return null
        }
        val request = pending
        pending = null
        main.removeCallbacks(expiry)
        return request
    }

    fun clear() {
        pending?.complete(false)
        pending = null
        main.removeCallbacks(expiry)
    }
}

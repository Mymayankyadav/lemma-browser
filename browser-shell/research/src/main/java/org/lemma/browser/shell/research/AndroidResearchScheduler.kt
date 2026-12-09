// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.research

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

class AndroidResearchScheduler : ResearchScheduler {
    private val handler = Handler(Looper.getMainLooper())

    override fun nowMillis(): Long = SystemClock.elapsedRealtime()

    override fun dispatch(action: () -> Unit) {
        if (Looper.myLooper() == handler.looper) action() else handler.post { action() }
    }

    override fun after(delayMillis: Long, action: () -> Unit): AutoCloseable {
        val scheduled = Runnable { action() }
        handler.postDelayed(scheduled, delayMillis)
        return AutoCloseable { handler.removeCallbacks(scheduled) }
    }

    override fun requireCurrentThread() {
        check(Looper.myLooper() == handler.looper) { "Use ResearchRunController on the main thread" }
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.atomic.AtomicLong

/** Dedicated, non-exported owner of the newly rendered private page. */
internal class StrictPrivateHostActivity : Activity() {
    private var request: Bundle? = null
    private var page: BrowserPage? = null
    private var attempted = false
    private val ui = Handler(Looper.getMainLooper())
    private val dismiss = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState != null || !BrowserRuntime.isPrivateProcess(this)) {
            finish()
            return
        }
        request = intent.getBundleExtra(StrictPrivateProtocol.REQUEST)
        if (request == null) {
            finish()
            return
        }
        ui.postDelayed(dismiss, StrictPrivateProtocol.TIMEOUT_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val pending = request ?: return
        if (!hasFocus || attempted || isFinishing || isDestroyed) return
        attempted = true
        request = null
        val generation = hostGenerations.incrementAndGet()
        if (generation <= 0 || !StrictPrivateProtocol.send(pending, generation, StrictPrivateProtocol.CLAIM)) {
            finish()
            return
        }
        try {
            // A fresh blank page is owned by this host. The launch accepts no destination or profile state.
            val opened = ProfileManager(this).openPrivate(this, "about:blank") {}
            page = opened
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.INVISIBLE
                addView(TextView(this@StrictPrivateHostActivity).apply { setText(R.string.lemma_strict_private_title) })
                addView(Button(this@StrictPrivateHostActivity).apply {
                    setText(R.string.lemma_strict_private_close)
                    setOnClickListener { finish() }
                })
                addView(opened.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            setContentView(content)
            if (hasWindowFocus() && !isFinishing &&
                StrictPrivateProtocol.send(pending, generation, StrictPrivateProtocol.OPENED)
            ) {
                content.visibility = View.VISIBLE
                ui.removeCallbacks(dismiss)
            } else {
                StrictPrivateProtocol.send(pending, generation, StrictPrivateProtocol.FAILED)
                finish()
            }
        } catch (_: StrictPrivatePolicyUnavailable) {
            StrictPrivateProtocol.send(pending, generation, StrictPrivateProtocol.POLICY_FAILED)
            finish()
        } catch (_: Exception) {
            StrictPrivateProtocol.send(pending, generation, StrictPrivateProtocol.FAILED)
            finish()
        }
    }

    override fun onDestroy() {
        ui.removeCallbacks(dismiss)
        try {
            page?.close()
        } finally {
            super.onDestroy()
        }
    }

    private companion object {
        val hostGenerations = AtomicLong()
    }
}

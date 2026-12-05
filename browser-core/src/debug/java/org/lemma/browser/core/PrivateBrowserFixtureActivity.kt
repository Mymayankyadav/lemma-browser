// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** This host renders the actual foreground private profile using synthetic pages. */
class PrivateBrowserFixtureActivity : Activity() {
    private lateinit var page: BrowserPage
    private lateinit var status: TextView
    private var requested = READ

    @Suppress("DEPRECATION") // Exercise the embeddable legacy entry in its supported process.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BrowserRuntime.isPrivateProcess(this)) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        status = TextView(this).apply { setText(R.string.private_fixture_loading) }
        page = BrowserPage(this, READ, ::showResult)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(status)
        layout.addView(button(R.string.private_fixture_seed) { navigate(SEED) })
        layout.addView(button(R.string.private_fixture_read) { navigate(READ) })
        layout.addView(button(R.string.private_fixture_first_party) { navigate(FIRST_PARTY) })
        layout.addView(button(R.string.private_fixture_third_party) { navigate(THIRD_PARTY) })
        layout.addView(button(R.string.private_fixture_close, ::closePrivatePage))
        layout.addView(page.view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(layout)
    }

    private fun button(label: Int, click: () -> Unit) = Button(this).apply {
        setText(label)
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        setOnClickListener { click() }
    }

    private fun navigate(uri: String) {
        requested = uri
        status.setText(R.string.private_fixture_loading)
        page.loadFixture(uri)
    }

    private fun showResult(title: String) {
        when {
            requested == THIRD_PARTY && title == "B6:social-blocked" -> {
                page.confirmPrivateFixtureBlock(this, "http://localhost:8765") { confirmed ->
                    if (requested == THIRD_PARTY && !isFinishing && !isDestroyed) {
                        status.text = if (confirmed) "B6:private-social-blocked-by-gecko" else "B6:unconfirmed"
                    }
                }
            }
            title in RESULTS -> status.text = title
        }
    }

    private fun closePrivatePage() {
        page.close()
        finish()
    }

    override fun onDestroy() {
        if (::page.isInitialized) page.close()
        super.onDestroy()
    }

    private companion object {
        const val READ = "http://127.0.0.1:8765/b6/read"
        const val SEED = "http://127.0.0.1:8765/b6/seed-private"
        const val FIRST_PARTY = "http://localhost:8765/b6/social"
        const val THIRD_PARTY = "http://127.0.0.1:8765/b6/social"
        val RESULTS = setOf(
            "B6:none", "B6:seeded-private", "B6:private", "B6:personal", "B6:alpha", "B6:beta",
            "B6:unexpected", "B6:social-allowed", "B6:social-blocked",
        )
    }
}

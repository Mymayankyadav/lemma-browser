// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import android.app.Activity
import android.os.Bundle
import org.lemma.browser.shell.ManualTabView

/** Exercises the same platform Activity dispatch as the installed canary host. */
class B28BackHostActivity : Activity() {
    private lateinit var browser: ManualTabView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        browser = ManualTabView.personal(this, CATALOGUE)
        setContentView(browser)
    }

    override fun onDestroy() {
        browser.close()
        super.onDestroy()
    }
}

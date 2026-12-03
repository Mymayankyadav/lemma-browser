// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/** Owned fixture entry. Private tray state lives only as long as this foreground activity. */
class PrivateTabsActivity : Activity() {
    private var tray: ManualTabView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            Application.getProcessName() != "$packageName:lemma_private"
        ) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        tray = ManualTabView.privateTabs(this, "http://127.0.0.1:8765/").also(::setContentView)
    }

    override fun finish() {
        tray?.close()
        super.finish()
    }

    override fun onDestroy() {
        tray?.close()
        super.onDestroy()
    }
}

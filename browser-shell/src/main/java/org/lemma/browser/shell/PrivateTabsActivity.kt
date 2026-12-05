// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager

/** The private tray lives only as long as its dedicated foreground activity. */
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
        val startPage = intent.getStringExtra(START_PAGE)?.takeIf { webAddress(it) != null } ?: "about:blank"
        tray = ManualTabView.privateTabs(this, startPage).also(::setContentView)
    }

    override fun finish() {
        tray?.close()
        super.finish()
    }

    override fun onDestroy() {
        tray?.close()
        super.onDestroy()
    }

    companion object {
        private const val START_PAGE = "org.lemma.browser.shell.PRIVATE_START_PAGE"

        fun open(activity: Activity, startPage: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.startActivity(Intent(activity, PrivateTabsActivity::class.java).putExtra(START_PAGE, startPage))
            }
        }
    }
}

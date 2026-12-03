/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.widget.Button
import androidx.activity.ComponentActivity
import org.lemma.browser.shell.ManualTabView

internal const val CATALOGUE = "http://127.0.0.1:8765/"

class MainActivity : ComponentActivity() {
    private lateinit var tray: ManualTabView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val privateAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val privateEntry: (() -> Unit)? = if (privateAvailable) {
            { openFixture("org.lemma.browser.shell.PrivateTabsActivity") }
        } else null
        val b6Fixture = if (privateAvailable) listOf(Button(this).apply {
            setText(R.string.open_private_fixture)
            isAllCaps = false
            setOnClickListener { openFixture("org.lemma.browser.core.PrivateBrowserFixtureActivity") }
        }) else emptyList()
        tray = ManualTabView.personal(this, CATALOGUE, setOf(CATALOGUE + "book.html"), privateEntry, b6Fixture)
        setContentView(tray)
    }

    private fun openFixture(component: String) {
        startActivity(Intent().setClassName(packageName, component))
    }

    override fun onDestroy() {
        if (::tray.isInitialized) tray.close()
        super.onDestroy()
    }
}

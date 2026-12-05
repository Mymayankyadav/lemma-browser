/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import org.lemma.browser.core.BrowserPage
import org.lemma.browser.core.ProfileManager

internal const val CATALOGUE = "http://127.0.0.1:8765/"

class MainActivity : ComponentActivity() {
    private lateinit var page: BrowserPage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = ProfileManager(this).openPersonal(this, CATALOGUE) { title = it }
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        ) {
            layout.addView(Button(this).apply {
                setText(R.string.open_private_fixture)
                isAllCaps = false
                setOnClickListener {
                    startActivity(Intent().setClassName(packageName, "org.lemma.browser.core.PrivateBrowserFixtureActivity"))
                }
            })
        }
        layout.addView(page.view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(layout)
    }

    override fun onDestroy() {
        page.close()
        super.onDestroy()
    }
}

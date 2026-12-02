/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.viewinterop.AndroidView
import org.lemma.browser.core.BrowserPage

internal const val CATALOGUE = "http://127.0.0.1:8765/"

class MainActivity : ComponentActivity() {
    private lateinit var page: BrowserPage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = BrowserPage(this, CATALOGUE) { title = it }
        setContent { AndroidView(factory = { page.view }) }
    }

    override fun onDestroy() {
        page.close()
        super.onDestroy()
    }
}

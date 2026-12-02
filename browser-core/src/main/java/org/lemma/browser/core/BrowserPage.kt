/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.core

import android.content.Context
import android.view.View
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView

/** A single page in a private session. Create and close this view on the UI thread. */
class BrowserPage(context: Context, uri: String, onTitle: (String) -> Unit) {
    private val geckoView = GeckoView(context)
    val view: View get() = geckoView
    private val session = GeckoSession(
        GeckoSessionSettings.Builder().usePrivateMode(true).build()
    )

    init {
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                title?.let(onTitle)
            }
        }
        session.open(GeckoRuntime.getDefault(context.applicationContext))
        geckoView.setSession(session)
        session.loadUri(uri)
    }

    fun close() {
        geckoView.releaseSession()
        session.close()
    }
}

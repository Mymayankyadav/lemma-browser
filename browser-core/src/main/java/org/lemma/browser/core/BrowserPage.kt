/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.core

import android.content.Context
import android.view.View
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/** One rendered session. Create and close the page on the UI thread. */
class BrowserPage internal constructor(
    context: Context,
    profile: BrowserProfile,
    uri: String,
    onTitle: (String) -> Unit,
    onLocation: ((String) -> Unit)? = null,
) : AutoCloseable {
    /** The old View constructor remains available only inside the Strict foreground host. */
    @Deprecated("Use StrictPrivateEntry.openPrivate to launch; use ProfileManager.openPrivate in the Strict host.")
    constructor(context: Context, uri: String, onTitle: (String) -> Unit) :
        this(context, BrowserProfile.Private, uri, onTitle)

    private val geckoView = GeckoView(context.also { BrowserRuntime.requireProfileHost(it, profile) })
    val view: View get() = geckoView
    private val session = BrowserRuntime.open(context, profile, onTitle)

    init {
        try {
            if (onLocation != null) {
                session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                    override fun onLocationChange(
                        session: GeckoSession,
                        url: String?,
                        permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
                        hasUserGesture: Boolean,
                    ) {
                        url?.let(onLocation)
                    }
                }
            }
            geckoView.setSession(session)
            session.loadUri(uri)
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override fun close() {
        BrowserRuntime.requireUiThread()
        try {
            geckoView.releaseSession()
        } finally {
            if (session.isOpen) session.close()
        }
    }

    internal fun confirmPrivateFixtureBlock(context: Context, origin: String, onResult: (Boolean) -> Unit) =
        BrowserRuntime.confirmPrivateFixtureBlock(context, session, origin, onResult)

    internal fun loadFixture(uri: String) {
        BrowserRuntime.requireUiThread()
        session.loadUri(uri)
    }
}

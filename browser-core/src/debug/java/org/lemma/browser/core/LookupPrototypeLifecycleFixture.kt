// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import org.mozilla.geckoview.GeckoSession

/** In-process transport for instrumentation. The sessions never start a Gecko renderer. */
internal class LookupPrototypeLifecycleFixture(context: Context) : ContextWrapper(context.applicationContext) {
    private class Page(val session: GeckoSession, val document: String)

    private val pages = mutableMapOf<String, Page>()
    private val connections = mutableSetOf<ServiceConnection>()
    private val service = LookupPrototypeService { session, document ->
        pages[checkNotNull(session.settings.contextId)] = Page(session, document)
    }

    override fun getApplicationContext(): Context = this

    override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
        check(intent.action == LookupPrototypeProtocol.ACTION)
        check(connections.add(conn))
        conn.onServiceConnected(checkNotNull(intent.component), service.messageEndpoint)
        return true
    }

    override fun unbindService(conn: ServiceConnection) {
        check(connections.remove(conn))
    }

    fun bindingCount(): Int = connections.size

    fun reportPageStart(profile: String) {
        val page = pages.getValue(profile)
        checkNotNull(page.session.progressDelegate).onPageStart(page.session, page.document)
    }

    fun reportKill(profile: String) {
        val session = pages.getValue(profile).session
        checkNotNull(session.contentDelegate).onKill(session)
    }

    fun reportCrash(profile: String) {
        val session = pages.getValue(profile).session
        checkNotNull(session.contentDelegate).onCrash(session)
    }
}

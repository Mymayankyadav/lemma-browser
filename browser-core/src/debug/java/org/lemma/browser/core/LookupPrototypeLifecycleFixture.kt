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
    private var exitRequests = 0
    private val processOwner = LookupPrototypeService.ProcessOwner { exitRequests++ }
    private val service = newService()

    private fun newService(shutdown: (() -> Unit)? = null) =
        LookupPrototypeService(processOwner, shutdown) { session, document ->
            pages[checkNotNull(session.settings.contextId)] = Page(session, document)
        }

    override fun getApplicationContext(): Context = this

    override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
        check(intent.action == LookupPrototypeProtocol.ACTION)
        val binder = checkNotNull(service.onBind(intent))
        check(connections.add(conn))
        conn.onServiceConnected(checkNotNull(intent.component), binder)
        return true
    }

    override fun unbindService(conn: ServiceConnection) {
        check(connections.remove(conn))
    }

    fun bindingCount(): Int = connections.size

    fun acceptsBindingAfterServiceRecreation(): Boolean = recreateAfterUnbind(service)

    fun acceptsBindingAfterBootstrapShutdownFailure(): Boolean {
        var shutdownCalls = 0
        val bound = recreateAfterUnbind(newService {
            shutdownCalls++
            throw UnsatisfiedLinkError("Fixture native shutdown unavailable")
        })
        check(shutdownCalls == 1)
        return bound
    }

    private fun recreateAfterUnbind(initialService: LookupPrototypeService): Boolean {
        check(connections.isEmpty())
        val intent = Intent(LookupPrototypeProtocol.ACTION)
        checkNotNull(initialService.onBind(intent))
        initialService.onUnbind(intent)
        check(exitRequests == 1)
        return newService().onBind(intent) != null
    }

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

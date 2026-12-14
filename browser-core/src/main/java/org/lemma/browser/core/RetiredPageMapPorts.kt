// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.lang.ref.WeakReference

/** Gecko 145 queues a document's native connection by session until a delegate claims it. */
object RetiredPageMapPorts {
    private const val EXTENSION_ID = "page-map@lemma.invalid"
    private val channels = listOf("lemma.page_map", "lemma.companion")
    private val reject = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) { port.disconnect() }
    }

    internal fun drainInstalled(runtime: GeckoRuntime, session: GeckoSession) {
        val retired = WeakReference(session)
        runtime.webExtensionController.list().accept({ extensions ->
            val installed = extensions.orEmpty().firstOrNull { it.id == EXTENSION_ID }
            if (installed != null) retired.get()?.let { drain(it, installed) }
        }, { })
    }

    /** Also handles an installation which completes after the Personal page has already closed. */
    fun drain(session: GeckoSession, extension: WebExtension) {
        if (session.isOpen || session.settings.usePrivateMode || extension.id != EXTENSION_ID) return
        val controller = session.webExtensionController
        for (channel in channels) {
            if (controller.getMessageDelegate(extension, channel) == null) {
                controller.setMessageDelegate(extension, reject, channel)
            }
        }
    }
}

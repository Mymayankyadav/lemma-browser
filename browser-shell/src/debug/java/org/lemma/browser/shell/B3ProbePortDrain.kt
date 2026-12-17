// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import org.mozilla.geckoview.WebExtension

/** The sample's instrumented probe uses the same session drain without adding a release API. */
class B3ProbePortDrain {
    private val drain = sessionPortDrain()

    fun track(port: WebExtension.Port) = drain.track(port)
    fun disconnecting(port: WebExtension.Port) = drain.disconnecting(port)
    fun retire(port: WebExtension.Port) = port.retireWithSession(drain)
    fun closeThen(close: () -> Unit) = drain.closeThen({}, close)
}

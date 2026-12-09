// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.pagetools

import android.view.View
import org.lemma.browser.shell.R

/** Registers the owner app's Reader destination for a single browser host. */
object PageReaderHost {
    @JvmStatic
    fun setSendToReader(browser: View, send: SendToReader?) {
        browser.setTag(R.id.page_reader_host, send)
    }

    @Suppress("UNCHECKED_CAST")
    internal fun sendToReader(browser: View): SendToReader? =
        browser.getTag(R.id.page_reader_host) as? SendToReader
}

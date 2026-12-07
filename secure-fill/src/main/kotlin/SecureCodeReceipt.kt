// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.securefill

/** A public location change cannot erase a positive receipt for the final native digit. */
internal class SecureCodeReceipt(private val source: Any, private val finalDigit: Boolean) {
    fun acknowledges(active: Any?, from: Any, ok: Any?, data: Any?): Boolean =
        finalDigit && active === source && from === source && ok == true && data == true
}

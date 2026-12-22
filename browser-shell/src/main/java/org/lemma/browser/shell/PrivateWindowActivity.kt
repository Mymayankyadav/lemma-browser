// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

/**
 * B60: the Private window of a browser whose Personal and Private tabs share one Android task. It keeps the
 * process, engine, storage, lock and secure window of [PrivateTabsActivity]; only its place in Android differs.
 */
class PrivateWindowActivity : PrivateTabsActivity() {
    override val oneWindow: Boolean get() = true
}

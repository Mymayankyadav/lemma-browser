// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.chrome

import android.view.View

/**
 * B60: the Private toolbar offers Ask only with a connected Companion. In one browser with Personal its place stays
 * empty, so that the other buttons do not move when the profile changes.
 */
internal fun askVisibility(v12: Boolean, privateMode: Boolean, companionAvailable: Boolean, oneWindow: Boolean): Int = when {
    !v12 || !privateMode || companionAvailable -> View.VISIBLE
    oneWindow -> View.INVISIBLE
    else -> View.GONE
}

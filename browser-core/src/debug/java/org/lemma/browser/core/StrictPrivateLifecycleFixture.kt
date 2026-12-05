// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.app.Activity

/** Starts an outstanding request for the lifecycle fixture without launching a destination. */
object StrictPrivateLifecycleFixture {
    @JvmStatic
    fun pendingRequest(activity: Activity, onResult: (StrictPrivateResult) -> Unit): StrictPrivateRequest {
        BrowserRuntime.requireUiThread()
        return StrictPrivateRequest(1, onResult).also { it.watchOrigin(activity) }
    }
}

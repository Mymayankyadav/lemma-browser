// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime

/** Gives Drive instrumentation the runtime already owned by the debug browser activity. */
object DriveRuntimeFixture {
    fun runtime(context: Context): GeckoRuntime = BrowserRuntime.personalFixtureRuntime(context)
}

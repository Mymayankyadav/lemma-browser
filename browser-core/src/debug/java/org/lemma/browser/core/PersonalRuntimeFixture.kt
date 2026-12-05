// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtensionController

/** Debug instrumentation access to the running personal browser engine. */
object PersonalRuntimeFixture {
    fun webExtensionController(context: Context): WebExtensionController =
        BrowserRuntime.personalFixtureRuntime(context).webExtensionController

    fun openPrivateProbeSession(context: Context): GeckoSession {
        val runtime = BrowserRuntime.personalFixtureRuntime(context)
        return GeckoSession(GeckoSessionSettings.Builder().usePrivateMode(true).build()).apply {
            open(runtime)
        }
    }
}

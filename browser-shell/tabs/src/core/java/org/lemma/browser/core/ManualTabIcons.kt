// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core

import android.content.Context
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

/** Installs only the fixed favicon reader into the existing foreground runtime. */
object ManualTabIcons {
    private var installation: GeckoResult<WebExtension>? = null

    fun install(context: Context, privateMode: Boolean): GeckoResult<WebExtension> {
        val profile = if (privateMode) BrowserProfile.Private else BrowserProfile.Personal
        val runtime = BrowserRuntime.engine(context, profile)
        installation?.let { return it }
        val controller = runtime.webExtensionController
        val result = controller.ensureBuiltIn("resource://android/assets/lemma-tab-icons/", "tab-icons@lemma.invalid")
            .then { installed ->
                val extension = checkNotNull(installed)
                if (extension.metaData.allowedInPrivateBrowsing == privateMode) GeckoResult.fromValue(extension)
                else controller.setAllowedInPrivateBrowsing(extension, privateMode)
            }
        installation = result
        result.accept({}, { if (installation === result) installation = null })
        return result
    }
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.approvals

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration

/** The browser host opts into the B40 surfaces and can override its day/night appearance. */
data class BrowserSurfaceOptions(
    val enabled: Boolean = false,
    val theme: BrowserSurfaceTheme = BrowserSurfaceTheme.SYSTEM,
    /** B48 Part F: the host's v12 token colours for the point surfaces, or null when its v12 look is off. */
    val v12: B48V12Look? = null,
) {
    fun palette(systemNight: Boolean): LemmaColors = LemmaTokens.v8Palette(theme, systemNight)

    fun palette(context: Context): LemmaColors = palette(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
    )

    companion object {
        fun from(context: Context): BrowserSurfaceOptions {
            var current = context
            while (true) {
                if (current is BrowserSurfaceHost) return current.browserSurfaceOptions
                val base = (current as? ContextWrapper)?.baseContext ?: return BrowserSurfaceOptions()
                if (base === current) return BrowserSurfaceOptions()
                current = base
            }
        }
    }
}

/** Implement on the browser Activity or a themed context used to create its native surfaces. */
interface BrowserSurfaceHost {
    val browserSurfaceOptions: BrowserSurfaceOptions
}

// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.settings

import org.mozilla.geckoview.GeckoRuntimeSettings

internal fun SecureDnsMode.engineResolverMode(): Int = when (this) {
    SecureDnsMode.Off -> GeckoRuntimeSettings.TRR_MODE_DISABLED
    SecureDnsMode.Automatic -> GeckoRuntimeSettings.TRR_MODE_OFF
    is SecureDnsMode.Provider -> GeckoRuntimeSettings.TRR_MODE_ONLY
}

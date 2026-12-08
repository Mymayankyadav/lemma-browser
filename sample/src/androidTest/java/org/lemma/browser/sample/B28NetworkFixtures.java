// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.net.NetworkCapabilities;
import junit.framework.Assert;
import org.lemma.browser.shell.omnibox.BuiltInSuggestionsKt;

/** Real Android capability objects distinguish Wi-Fi association from Internet reachability. */
final class B28NetworkFixtures {
    static void verifyOfflineWithoutUplink() {
        NetworkCapabilities wifiWithoutWan = new NetworkCapabilities()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        Assert.assertFalse(BuiltInSuggestionsKt.hasValidatedInternet(wifiWithoutWan));
        Assert.assertFalse(BuiltInSuggestionsKt.hasValidatedInternet(null));
        wifiWithoutWan.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        Assert.assertTrue(BuiltInSuggestionsKt.hasValidatedInternet(wifiWithoutWan));
        wifiWithoutWan.removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        Assert.assertFalse(BuiltInSuggestionsKt.hasValidatedInternet(wifiWithoutWan));
    }
}

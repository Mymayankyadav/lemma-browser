// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class B49MediaPlacementTest {
    @Test public void onlyStrictSelectsLocalMediaInBothBuildTypes() {
        String personal = BrowserRuntime.INSTANCE.startupPrefs(false, false);
        assertEquals(personal, BrowserRuntime.INSTANCE.startupPrefs(false, true));
        assertFalse(personal.contains("media."));
        assertFalse(personal.contains("localhost"));

        String strict = personal + "  media.utility-process.enabled: false\n" +
                "  layers.gpu-process.enabled: false\n";
        assertEquals(strict, BrowserRuntime.INSTANCE.startupPrefs(true, false));
        assertEquals(strict + "  urlclassifier.features.socialtracking.blacklistHosts: localhost\n",
                BrowserRuntime.INSTANCE.startupPrefs(true, true));
        assertEquals(personal, BrowserRuntime.INSTANCE.startupPrefs(false, false));
    }
}

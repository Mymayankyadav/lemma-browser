// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core;

import org.junit.Test;
import static org.junit.Assert.*;

/** BB113: only the Strict Private runtime turns GeckoView's app-wide GPU service off, in both build types. */
public class BB113PrivateGpuTest {
    @Test public void strictTurnsTheGpuProcessOffAndPersonalKeepsIt() {
        for (boolean debuggable : new boolean[] {false, true}) {
            String personal = BrowserRuntime.INSTANCE.startupPrefs(false, debuggable);
            assertFalse("Personal keeps the GPU process", personal.contains("layers.gpu-process"));

            String strict = BrowserRuntime.INSTANCE.startupPrefs(true, debuggable);
            assertTrue("Strict only adds lines to Personal's startup prefs", strict.startsWith(personal));
            assertTrue("Strict turns the GPU process off as a prefs entry",
                    strict.contains("\n  layers.gpu-process.enabled: false\n"));
            assertEquals("Strict sets the GPU pref exactly once", 2, strict.split("layers\\.gpu-process", -1).length);
        }
    }
}

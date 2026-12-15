// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.core;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class B49PrivateProfileStorageTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void startupRemovesAllPreviousStrictStorageAndPreservesOtherProfiles() throws IOException {
        File base = folder.getRoot();
        File old = folder.newFolder("lemma-b6-foreground-private");
        assertTrue(new File(old, "cookies.sqlite").createNewFile());
        File contexts = new File(old, "storage/default");
        assertTrue(contexts.mkdirs());
        assertTrue(new File(contexts, "private-root-a").mkdir());
        assertTrue(new File(contexts, "private-root-b").mkdir());
        File personal = folder.newFolder("personal");
        assertTrue(new File(personal, "cookies.sqlite").createNewFile());
        File fresh = BrowserRuntime.INSTANCE.resetPrivateProfileStorage(base);
        assertEquals(old, fresh);
        assertTrue(fresh.isDirectory());
        assertArrayEquals(new String[0], fresh.list());
        assertTrue(new File(personal, "cookies.sqlite").isFile());
    }
}

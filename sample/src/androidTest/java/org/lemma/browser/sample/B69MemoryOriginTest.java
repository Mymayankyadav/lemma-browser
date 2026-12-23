// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.test.InstrumentationTestCase;
import java.util.Arrays;
import java.util.Collections;
import org.json.JSONArray;
import org.lemma.browser.shell.history.HistoryEntry;
import org.lemma.browser.shell.memory.MemoryCategory;
import org.lemma.browser.shell.memory.MemoryOriginCodec;
import org.lemma.browser.shell.memory.MemorySignals;

/** Android's real JSON implementation owns this snapshot boundary; local Android JVM jars are stubs. */
public final class B69MemoryOriginTest extends InstrumentationTestCase {
    public void testLocalOriginSnapshotRoundTripAndOldSnapshot() throws Exception {
        long now = 1_800_000_000_000L;
        String address = "https://khanacademy.org/fixture?local=source";
        var source = Arrays.asList(
                new HistoryEntry("first", address, "Fixture lesson", now - 2),
                new HistoryEntry("second", address, "Fixture lesson", now - 1));
        var proposed = MemorySignals.INSTANCE.withOrigins(source, Collections.singleton(MemoryCategory.LEARNING), now);
        assertEquals(proposed.getOrigins(), MemoryOriginCodec.INSTANCE.read(
                new JSONArray(MemoryOriginCodec.INSTANCE.write(proposed.getOrigins()).toString())));
        assertTrue(MemoryOriginCodec.INSTANCE.read(null).isEmpty());
    }
}

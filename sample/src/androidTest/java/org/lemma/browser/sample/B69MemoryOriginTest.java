// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.test.InstrumentationTestCase;
import java.util.Arrays;
import java.util.Collections;
import org.json.JSONArray;
import org.lemma.browser.shell.history.HistoryEntry;
import org.lemma.browser.shell.memory.MemoryCategory;
import org.lemma.browser.shell.memory.MemoryOrigin;
import org.lemma.browser.shell.memory.MemoryOriginCodec;
import org.lemma.browser.shell.memory.MemorySignals;
import org.lemma.browser.shell.memory.MemorySignalsKt;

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

    public void testPartialAndEmptySourcesRoundTripWithoutRestoringDeletedMetadata() throws Exception {
        long now = 1_800_000_000_000L;
        var original = MemorySignalsKt.from(MemoryOrigin.Companion, Arrays.asList(
                new HistoryEntry("first", "https://first.example/", "First page", now - 2),
                new HistoryEntry("second", "https://second.example/", "Second page", now - 1)), now);
        var remaining = original.withoutSources(visit -> visit.getId().equals("first"));
        var decoded = MemoryOriginCodec.INSTANCE.read(new JSONArray(MemoryOriginCodec.INSTANCE.write(
                Collections.singletonMap("note", remaining)).toString())).get("note");
        assertEquals(remaining, decoded);
        assertEquals("Second page", decoded.getTitle());
        assertEquals("https://second.example/", decoded.getAddress());
        assertEquals(1, decoded.getPageCount());
        assertFalse(decoded.toString().contains("First page"));
        var cleared = decoded.withoutSources(visit -> true);
        var saved = MemoryOriginCodec.INSTANCE.read(new JSONArray(MemoryOriginCodec.INSTANCE.write(
                Collections.singletonMap("note", cleared)).toString())).get("note");
        assertEquals(cleared, saved);
        assertEquals(now, saved.getRecordedAt());
        assertFalse(saved.getHasSource());
        assertTrue(saved.getVisits().isEmpty());
        assertNull(saved.getTitle());
        assertNull(saved.getAddress());
    }

    public void testOldAggregateSnapshotDoesNotInventPerVisitPageDetails() throws Exception {
        var legacy = new JSONArray("[{\"id\":\"old\",\"recordedAt\":1800000000000,\"pages\":2,"
                + "\"visits\":[{\"id\":\"first\",\"at\":1},{\"id\":\"second\",\"at\":2}]}]");
        var original = MemoryOriginCodec.INSTANCE.read(legacy).get("old");
        assertNull(original.getVisits().get(0).getAddress());
        var remaining = original.withoutSources(visit -> visit.getId().equals("first"));
        assertEquals("second", remaining.getVisits().get(0).getId());
        assertEquals(1, remaining.getVisits().size());
        assertFalse(remaining.getHasSource());
        assertNull(remaining.getTitle());
        assertNull(remaining.getAddress());
    }
}

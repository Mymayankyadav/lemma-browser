// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import org.lemma.browser.shell.companion.CaptureDraft;
import org.lemma.browser.shell.companion.CaptureKind;
import org.lemma.browser.shell.companion.CompanionSender;
import org.lemma.browser.shell.companion.CompanionTab;
import org.lemma.browser.shell.companion.PageLabel;
import org.lemma.browser.shell.companion.SentCapture;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

import static junit.framework.Assert.*;

final class B35SharedCaptureFixture {
    static void verify() throws Exception {
        var relay = new SampleCompanion();
        var attached = relay.confirm();
        var sender = new CompanionSender(relay, Runnable::run, Instant::now);
        var tab = new CompanionTab("tab", "ungrouped", "https://fixture.invalid/results", "Results");
        var label = new PageLabel(tab.getAddress(), tab.getTitle());
        var refs = new ArrayList<String>();
        for (int i = 0; i < 180; i++) refs.add("pm:result-" + i + "x".repeat(100));
        var draft = new CaptureDraft(tab, CaptureKind.PAGE, label.getUrl(), label.getTitle(), null, null, refs);
        var committed = new ArrayList<SentCapture>();
        Function1<List<SentCapture>, Unit> record = sent -> { committed.addAll(sent); return Unit.INSTANCE; };

        // The capture upload succeeds while the owner message is refused. It is still ineligible for Live.
        try {
            sender.send(tab, "Hide this result", List.of(draft), attached, label, record, () -> true)
                .toCompletableFuture().get(2, TimeUnit.SECONDS);
            fail("The relay accepted the owner message while hidden");
        } catch (ExecutionException expected) {
            assertTrue(expected.getCause() instanceof IllegalStateException);
        }
        assertEquals(1, relay.getUploads().size());
        assertTrue(relay.getMessages().isEmpty() && committed.isEmpty());

        relay.ownerVisibility(true);
        sender.send(tab, "Hide this result", List.of(draft), attached, label, record, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertEquals(1, relay.getUploads().size());
        assertEquals(1, relay.getMessages().size());
        assertEquals(1, committed.size());
        var sent = committed.get(0);
        var wire = relay.getUploads().get(sent.getId()).getJSONArray("element_ids");
        assertTrue(wire.length() > 0 && wire.length() < refs.size());
        assertEquals(wire.length(), sent.getElementIds().size());
        for (int i = 0; i < wire.length(); i++) assertEquals(wire.getString(i), sent.getElementIds().get(i));
    }
}

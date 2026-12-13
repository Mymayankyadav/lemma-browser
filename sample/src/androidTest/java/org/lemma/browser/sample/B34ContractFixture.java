// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Color;
import org.json.JSONArray;
import org.json.JSONObject;
import org.lemma.browser.agent.CompanionJpeg;
import org.lemma.browser.agent.CompanionPixels;
import org.lemma.browser.shell.companion.CaptureDraft;
import org.lemma.browser.shell.companion.CaptureKind;
import org.lemma.browser.shell.companion.CaptureVideo;
import org.lemma.browser.shell.companion.CompanionAttachment;
import org.lemma.browser.shell.companion.CompanionSender;
import org.lemma.browser.shell.companion.CompanionTab;
import org.lemma.browser.shell.companion.CompanionTurnTab;
import org.lemma.browser.shell.companion.CompanionWire;
import org.lemma.browser.shell.companion.PageLabel;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;
import static junit.framework.Assert.assertNull;
import static junit.framework.Assert.assertTrue;

final class B34ContractFixture {
    static void run(Instrumentation test) throws Exception {
        for (String file : new String[] {"owner-capture", "handoff-turn", "browser-view-step"}) {
            JSONObject cases;
            try (InputStream input = test.getContext().getAssets().open(file + ".fixtures.json")) {
                cases = new JSONObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
            for (String branch : new String[] {"valid", "invalid"}) {
                JSONArray samples = cases.getJSONArray(branch);
                int tested = 0;
                for (int index = 0; index < samples.length(); index++) {
                    JSONObject sample = samples.getJSONObject(index);
                    boolean valid = branch.equals("valid");
                    if (file.equals("browser-view-step") && !sample.optString("kind").equals("say")) continue;
                    boolean accepted = switch (file) {
                        case "owner-capture" -> CompanionWire.INSTANCE.captureIsValid(sample);
                        case "handoff-turn" -> CompanionWire.INSTANCE.readTurn(sample) != null;
                        default -> CompanionWire.INSTANCE.readSay(sample) != null;
                    };
                    assertEquals(file + " " + branch + "[" + index + "]", valid, accepted);
                    tested++;
                }
                if (!file.equals("browser-view-step") || branch.equals("valid")) {
                    assertEquals(file + " " + branch + " fixture coverage", true, tested > 0);
                }
            }
        }
        var answer = CompanionWire.INSTANCE.readSay(new JSONObject(
            "{\"kind\":\"say\",\"text\":\"Linkless answer\",\"refs\":[{\"n\":1,\"element_id\":\"pm:fixture\"}]}"));
        assertNotNull(answer);
        assertEquals("pm:fixture", answer.getReferences().get(0).getElementId());
        assertNull(answer.getReferences().get(0).getQuote());
        var linked = CompanionWire.INSTANCE.readSay(new JSONObject(
            "{\"kind\":\"say\",\"text\":\"Open the lecture\",\"links\":[{\"label\":\"Tab 2\",\"tab_ref\":\"lecture-2\"},{\"label\":\"Go to 12:31\",\"url\":\"https://reference.fixture.invalid/lecture\",\"seek_seconds\":751}]}"));
        assertNotNull(linked);
        assertEquals("lecture-2", linked.getLinks().get(0).getTabRef());
        assertEquals(Double.valueOf(751), linked.getLinks().get(1).getSeekSeconds());
        assertNull(CompanionWire.INSTANCE.readSay(new JSONObject(
            "{\"kind\":\"say\",\"text\":\"Bad target\",\"links\":[{\"label\":\"Bad\",\"tab_ref\":\"x\",\"url\":\"https://reference.fixture.invalid/\"}]}")));
        assertNull(CompanionWire.INSTANCE.readSay(new JSONObject(
            "{\"kind\":\"say\",\"text\":\"Bad time\",\"links\":[{\"label\":\"Bad\",\"tab_ref\":\"x\",\"seek_seconds\":-1}]}")));
        assertNull(CompanionWire.INSTANCE.readSay(new JSONObject(
            "{\"kind\":\"say\",\"text\":\"Invalid quote\",\"refs\":[{\"n\":1,\"element_id\":\"pm:fixture\",\"quote\":null}]}")));
    }

    static void transport() throws Exception {
        var fake = new SampleCompanion();
        fake.ownerVisibility(true);
        var sender = new CompanionSender(fake, Runnable::run, Instant::now);
        var page = new CompanionTab("lesson-tab", "ungrouped", "https://courses.example.invalid/lesson", "Plans");
        var label = new PageLabel(page.getAddress(), page.getTitle());
        var bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.BLUE);
        CompanionJpeg jpeg;
        try {
            jpeg = CompanionPixels.INSTANCE.file(bitmap);
        } finally {
            bitmap.recycle();
        }
        var capture = new CaptureDraft(page, CaptureKind.ELEMENT, page.getAddress(), page.getTitle(), "Table",
            "<table><tr><td>Annual</td></tr></table>", List.of("pm:lesson-table"), jpeg, null, false);
        assertTrue(fake.getCaptureRequests().isEmpty() && fake.getUploads().isEmpty());
        sender.send(page, "Compare plans", List.of(capture), null, label, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        var handoffCapture = new JSONObject(fake.getCaptureRequests().get(0));
        var handoffTurn = new JSONObject(fake.getCaptureRequests().get(1));
        var captureId = handoffCapture.getJSONObject("capture").getString("capture_id");
        assertEquals("capture", handoffCapture.getString("kind"));
        assertTrue(handoffCapture.getBoolean("sent") && !handoffCapture.getBoolean("private"));
        assertTrue(handoffCapture.getString("image_base64").length() > 30);
        assertEquals("handoff_turn", handoffTurn.getString("kind"));
        assertEquals(captureId, handoffTurn.getJSONObject("turn").getJSONArray("capture_ids").getString(0));

        var tabs = List.of(new CompanionTurnTab(page.getId(), page.getTitle(), "https://courses.example.invalid", true),
            new CompanionTurnTab("other-tab", "Other", "https://reference.fixture.invalid", false));
        var tabFake = new SampleCompanion();
        tabFake.ownerVisibility(true);
        var tabSender = new CompanionSender(tabFake, Runnable::run, Instant::now);
        tabSender.send(page, "Compare tabs", List.of(), null, label, null, tabs, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        var handoffTabs = new JSONObject(tabFake.getCaptureRequests().get(0)).getJSONObject("turn").getJSONArray("tabs");
        assertEquals(2, handoffTabs.length());
        assertEquals(page.getId(), handoffTabs.getJSONObject(0).getString("tab_ref"));
        assertEquals("https://courses.example.invalid", handoffTabs.getJSONObject(0).getString("origin"));
        assertTrue(handoffTabs.getJSONObject(0).getBoolean("active"));
        var liveAttachment = tabFake.confirm("ungrouped", 720);
        tabSender.send(page, "Compare live tabs", List.of(), liveAttachment, label, null, tabs, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        var liveTabs = tabFake.getMessages().values().iterator().next().getJSONObject("payload").getJSONArray("tabs");
        assertEquals(handoffTabs.toString(), liveTabs.toString());

        CompanionAttachment attached = fake.confirm("ungrouped", 720);
        var captions = IntStream.range(0, 60).mapToObj(time ->
            new CaptureVideo.Caption(time, "क".repeat(300))).collect(Collectors.toList());
        var refs = IntStream.range(0, 180).mapToObj(i -> "pm:lesson-" + i + "x".repeat(100)).collect(Collectors.toList());
        var video = new CaptureDraft(page, CaptureKind.VIDEO_MOMENT, page.getAddress(), page.getTitle(), "Video",
            null, refs, jpeg, new CaptureVideo(30, 180, captions), false);
        sender.send(page, "What is this about?", List.of(video), attached, label, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        var live = new JSONObject(fake.getCaptureRequests().get(2));
        var metadata = live.getJSONObject("capture");
        assertEquals("capture", live.getString("kind"));
        var event = fake.getMessages().values().iterator().next();
        assertEquals("owner_message", event.getString("kind"));
        assertEquals(metadata.getString("capture_id"),
            event.getJSONObject("payload").getJSONArray("capture_ids").getString(0));
        assertTrue(fake.getUploads().containsKey(metadata.getString("capture_id")));
        for (String key : List.of("capture_id", "session_id", "kind", "url", "title", "text", "created_at", "expires_at")) {
            metadata.remove(key);
        }
        metadata.getJSONObject("image").remove("blob");
        assertTrue("Capture metadata exceeded Core's budget",
            metadata.toString().replace(",", ", ").replace("\":", "\": ").getBytes(StandardCharsets.UTF_8).length <= 8192);
    }
}

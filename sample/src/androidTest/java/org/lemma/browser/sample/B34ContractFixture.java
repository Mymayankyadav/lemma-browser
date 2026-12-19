// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.content.Context;
import android.view.ViewGroup;
import android.widget.Switch;
import java.lang.reflect.Proxy;
import java.util.Map;
import org.lemma.browser.shell.R;
import org.lemma.browser.shell.companion.CompanionChip;
import org.lemma.browser.shell.companion.CompanionHeaderKt;
import org.lemma.browser.shell.companion.CompanionLink;
import org.lemma.browser.shell.companion.CompanionMessage;
import org.lemma.browser.shell.companion.CompanionPanel;
import org.lemma.browser.shell.companion.CompanionReference;
import org.lemma.browser.shell.companion.CompanionSay;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.shell.chrome.V12Tokens;
import org.lemma.browser.shell.companion.CompanionAskCard;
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
import org.lemma.browser.shell.companion.CompanionAsk;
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
        B47ConversationFixture.exercise(test);
    }

    // Kotlin's internal UI class is visible at the JVM boundary; keep the device fixture in the sample module.
    static ViewGroup questionCard(Context context, CompanionAsk ask, boolean peek, Function0<Instant> clock,
            Function0<Boolean> answered, Function1<String, Unit> reply) {
        return new CompanionAskCard(context, V12Tokens.INSTANCE.palette(context), ask, peek, clock,
            answered, () -> true, reply, () -> Unit.INSTANCE);
    }

    static void refreshQuestionCard(ViewGroup card) {
        ((CompanionAskCard) card).refresh();
    }

    static ViewGroup conversationPanel(Context context, Function1<String, Unit> action) {
        var actions = (CompanionPanel.Actions) Proxy.newProxyInstance(
            CompanionPanel.Actions.class.getClassLoader(), new Class<?>[] { CompanionPanel.Actions.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "canOpenLink" -> "lecture-2".equals(((CompanionLink) args[1]).getTabRef());
                case "canAnswer" -> true;
                case "answered" -> false;
                case "reveal" -> action.invoke("reference:" + ((CompanionReference) args[1]).getElementId());
                case "openLink" -> action.invoke("link:" + ((CompanionLink) args[1]).getTabRef());
                case "answerAsk" -> action.invoke("reply:" + args[1]);
                case "expand", "stop", "menu", "keep" -> action.invoke(method.getName());
                // A proxy does not run the interface's defaults: answer "no" for any yes/no question this
                // fixture does not script (keyboard, voice), never null, which crashes on unboxing.
                default -> method.getReturnType() == boolean.class ? Boolean.FALSE : null;
            });
        return new CompanionPanel(context, actions);
    }

    static void conversationHeader(ViewGroup view, boolean listening) {
        var panel = (CompanionPanel) view;
        var context = panel.getContext();
        var label = listening ? context.getString(R.string.companion_listening, 12) :
            context.getString(R.string.companion_handoff);
        panel.state(label, listening, true, true, true, false, true, listening, null);
        panel.groupSummary("Study group", 2);
    }

    static void conversationContent(ViewGroup view, CompanionAsk ask, byte[] preview) {
        var panel = (CompanionPanel) view;
        var page = new CompanionTab("lesson-tab", "study-group", "https://reference.fixture.invalid/lesson", "Plans");
        var other = new CompanionTab("lecture-2", "study-group", "https://reference.fixture.invalid/lecture", "Lecture 7");
        var owner = new CompanionMessage("Compare plans", null, page,
            List.of(CompanionChip.WHOLE_PAGE, CompanionChip.ANOTHER_TAB, CompanionChip.DRAWING), Map.of(), null,
            List.of(), null, preview, Map.of(CompanionChip.ANOTHER_TAB, "Lecture 7"), null);
        var answer = new CompanionSay("Annual plan costs less [1].",
            List.of(new CompanionReference(1, "pm:plans", "Plans table")),
            List.of(new CompanionLink("Tab 2 · Lecture 7", "lecture-2", null, null),
                new CompanionLink("Invalid link", "missing", null, null)), ask);
        var response = new CompanionMessage(null, answer, page, List.of(), Map.of("pm:plans", page), null,
            List.of(page, other), null, null, Map.of(), null);
        panel.messages(List.of(owner, response), false, false);
    }

    static void conversationEmpty(ViewGroup view) {
        ((CompanionPanel) view).messages(List.of(), false, false);
    }

    static void conversationSide(ViewGroup view, boolean tablet) {
        ((CompanionPanel) view).setSide(tablet);
    }

    static int conversationInk(Context context) {
        return V12Tokens.INSTANCE.palette(context).getText();
    }

    static void conversationPeek(ViewGroup view, boolean peek) {
        ((CompanionPanel) view).resize(peek);
    }

    static Switch conversationKeepSwitch(Context context, boolean listening, boolean enabled, Function1<Boolean, Unit> change) {
        return CompanionHeaderKt.companionKeepSwitch(context, V12Tokens.INSTANCE.palette(context), listening, enabled, change);
    }

    static void conversationDecoder() throws Exception {
        var expiry = Instant.parse("2026-12-14T00:00:00Z");
        var question = new JSONObject().put("id", "ask-1").put("question", "Which lecture?")
            .put("choices", new JSONArray(List.of("One", "Two"))).put("allow_text", true)
            .put("expires_at", expiry.toString()).put("future_field", 1);
        var step = new JSONObject().put("kind", "say").put("text", "Please choose")
            .put("ask_owner", question).put("unknown", true)
            .put("links", new JSONArray().put(new JSONObject().put("label", "Tab 2").put("tab_ref", "lecture-2")
                .put("future_field", 1)).put(new JSONObject().put("label", "Bad")))
            .put("refs", new JSONArray().put(new JSONObject().put("n", 1).put("element_id", "pm:fixture")).put(42));
        var decoded = CompanionWire.INSTANCE.readConversationSay(step);
        assertNotNull(decoded);
        assertNotNull(decoded.getAsk());
        assertEquals("ask-1", decoded.getAsk().getId());
        assertEquals(List.of("One", "Two"), decoded.getAsk().getChoices());
        assertEquals(expiry, decoded.getAsk().getExpiresAt());
        assertTrue(decoded.getAsk().expired(expiry));
        assertEquals(1, decoded.getLinks().size());
        assertEquals(1, decoded.getReferences().size());
        for (var bad : List.of(
            new JSONObject(question.toString()).put("choices", new JSONArray(List.of("1", "2", "3", "4"))),
            new JSONObject(question.toString()).put("question", " "),
            new JSONObject(question.toString()).put("expires_at", "not a date"),
            new JSONObject(question.toString()).put("allow_text", "true"))) {
            var remaining = CompanionWire.INSTANCE.readConversationSay(new JSONObject(step.toString()).put("ask_owner", bad));
            assertNotNull(remaining);
            assertNull(remaining.getAsk());
            assertEquals(1, remaining.getLinks().size());
        }
    }

    static void transport() throws Exception {
        conversationDecoder();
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
        assertTrue(!tabFake.getMessages().values().iterator().next().getJSONObject("payload").has("answer_to"));
        var ask = new CompanionAsk("ask-1", "Which lecture?", List.of("One", "Two"), false, Instant.now().plusSeconds(120));
        tabSender.answer(page, ask, "One", liveAttachment, tabs, () -> true)
            .toCompletableFuture().get(2, TimeUnit.SECONDS);
        var reply = tabFake.getMessages().values().stream().map(e -> e.optJSONObject("payload"))
            .filter(e -> e.has("answer_to")).findFirst().orElseThrow();
        assertEquals("ask-1", reply.getString("answer_to"));
        assertEquals("One", reply.getString("text"));
        assertEquals(0, reply.getJSONArray("capture_ids").length());
        assertEquals(liveTabs.toString(), reply.getJSONArray("tabs").toString());
        var beforeAuth = tabFake.getAuthorizations();
        var beforeMessages = tabFake.getMessages().size();
        var beforeCaptures = tabFake.getCaptureRequests().size();
        var expired = new CompanionAsk("ask-2", "Which?", List.of("One"), false, Instant.now().minusSeconds(1));
        assertTrue(tabSender.answer(page, expired, "One", liveAttachment, tabs, () -> true)
            .toCompletableFuture().isCompletedExceptionally());
        assertEquals(beforeAuth, tabFake.getAuthorizations());
        assertEquals(beforeMessages, tabFake.getMessages().size());
        assertEquals(beforeCaptures, tabFake.getCaptureRequests().size());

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

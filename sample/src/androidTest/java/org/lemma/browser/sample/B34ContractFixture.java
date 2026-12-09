// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import org.json.JSONArray;
import org.json.JSONObject;
import org.lemma.browser.shell.companion.CompanionWire;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static junit.framework.Assert.assertEquals;
import static junit.framework.Assert.assertNotNull;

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
            "{\"kind\":\"say\",\"text\":\"Linkless answer\",\"refs\":[{\"n\":1,\"element_id\":\"pm:fixture\",\"quote\":\"Plan\"}]}"));
        assertNotNull(answer);
        assertEquals("pm:fixture", answer.getReferences().get(0).getElementId());
    }
}

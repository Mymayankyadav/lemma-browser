// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b26;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import org.json.JSONObject;

public final class PasskeyFixtureTest extends InstrumentationTestCase {
    public void testSecureContextRejectsForeignRpForCreateAndGet() {
        var context = getInstrumentation().getTargetContext();
        Intent intent = new Intent(context, PasskeyActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(PasskeyActivity.TEST_PAGE, true);
        PasskeyActivity activity = (PasskeyActivity) getInstrumentation().startActivitySync(intent);
        try {
            long until = SystemClock.elapsedRealtime() + 30_000;
            while (activity.pageResult().isEmpty() && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(50);
            }
            assertEquals("The live Gecko page must reject both ceremonies before a provider is called",
                    "B26 foreign RP create SecurityError get SecurityError", activity.pageResult());

            int want = BuildConfig.FLAVOR.equals("probe") ? PackageManager.PERMISSION_GRANTED
                    : PackageManager.PERMISSION_DENIED;
            assertEquals(want, activity.checkSelfPermission(PasskeyActivity.SET_ORIGIN));
            assertEquals(want, activity.checkSelfPermission(PasskeyActivity.QUERY_CANDIDATES));
        } finally {
            getInstrumentation().runOnMainSync(activity::finish);
        }
    }

    public void testCredentialManagerUsesTheClientDataFromTheSuppliedHash() throws Exception {
        String clientData = "{\"type\":\"webauthn.get\",\"challenge\":\"fixture\",\"origin\":\"https://b26.example.test\"}";
        var request = new NativeProbes.Request("fixture-ticket", new JSONObject(), clientData);
        var providerResponse = new JSONObject().put("response", new JSONObject()
                .put("clientDataJSON", "eyJvcmlnaW4iOiJhbmRyb2lkOmFway1rZXktaGFzaDpmaXh0dXJlIn0")
                .put("signature", "fixture-signature"));
        var response = request.credentialManagerResponse(providerResponse.toString()).getJSONObject("response");
        byte[] submitted = Base64.decode(response.getString("clientDataJSON"), Base64.URL_SAFE);
        assertEquals(clientData, new String(submitted, StandardCharsets.UTF_8));
        assertTrue(Arrays.equals(request.clientDataHash(), MessageDigest.getInstance("SHA-256").digest(submitted)));
        assertEquals("fixture-signature", response.getString("signature"));
    }
}

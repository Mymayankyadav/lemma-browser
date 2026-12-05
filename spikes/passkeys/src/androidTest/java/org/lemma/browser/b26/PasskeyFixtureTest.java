// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.b26;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;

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
}

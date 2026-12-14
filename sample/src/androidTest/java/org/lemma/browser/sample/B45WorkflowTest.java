// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.view.WindowManager;

/**
 * B45 · the workflow simulation of Ask and Let Claude drive on the emulator: the real UI, a fake Claude at the
 * CompanionTransport boundary (Ask) and at StepRunner / GeckoDriveBrowser (Let Claude drive). Each step asserts
 * what is on screen and a failure names the step.
 */
@SuppressWarnings("deprecation")
public final class B45WorkflowTest extends GuardedBrowserFixtureTest {
    public void testB45AskWorkflow() throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> B45WorkflowFixture.ask(activity, instrumentation));
    }

    public void testB45LetClaudeDriveWorkflow() {
        setActivityIntent(FixtureTest.geckoFixtureWindowIntent(getInstrumentation().getTargetContext()));
        MainActivity activity = getActivity();
        getInstrumentation().runOnMainSync(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            assertTrue("Gecko fixture must start with an empty window",
                    content.getChildAt(0) instanceof ViewGroup host && host.getChildCount() == 0);
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        while (!activity.hasWindowFocus() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100);
        assertTrue("The fixture window never got focus", activity.hasWindowFocus());
        B45WorkflowFixture.drive(activity, getInstrumentation());
    }
}

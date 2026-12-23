// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.ViewGroup;
import android.view.WindowManager;

/**
 * B48 · the hard-site walk: a scripted Claude drives nine pages that defeat a map-only driver (div buttons, a closed
 * shadow root, a cross-origin booking frame, a canvas button, a range slider, an Enter-only search, a cookie banner,
 * a nested scroller and an infinite list) through the real StepRunner and GeckoDriveBrowser. Each step asserts what
 * reached the page, and a failure names the step.
 */
@SuppressWarnings("deprecation")
public final class B48HardSitesTest extends GuardedBrowserFixtureTest {
    private interface Site {
        void drive(MainActivity activity, Instrumentation instrumentation) throws Exception;
    }

    private void drive(Site site) throws Exception {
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
        site.drive(activity, getInstrumentation());
    }

    public void testReactStyleDivButtons() throws Exception { drive(B48HardSitesFixture::react); }
    public void testPublishedRefsSurviveRepeatedReads() throws Exception { drive(B48HardSitesFixture::publishedRefs); }
    public void testClosedShadowRootWidget() throws Exception { drive(B48HardSitesFixture::shadow); }
    public void testCrossOriginBookingFrame() throws Exception { drive(B48HardSitesFixture::booking); }
    public void testCanvasButton() throws Exception { drive(B48HardSitesFixture::canvas); }
    public void testRangeSlider() throws Exception { drive(B48HardSitesFixture::slider); }
    public void testEnterOnlySearch() throws Exception { drive(B48HardSitesFixture::enterOnlySearch); }
    public void testStalePointAtBrowserBoundary() throws Exception { drive(B48PointFixture::staleAtBrowserBoundary); }
    public void testStalePointDuringValidation() throws Exception { drive(B48PointFixture::staleDuringValidation); }
    public void testLostPictureIsTakenAgainForAPoint() throws Exception { drive(B66PictureFixture::point); }
    public void testLostPictureIsTakenAgainForACard() throws Exception { drive(B66PictureFixture::card); }
    public void testLateFocusedSensitivity() throws Exception { drive(B48KeysFixture::lateSensitivity); }
    public void testWaitReplacesKeyOnMountedBar() throws Exception { drive(B48WaitBarFixture::run); }
    public void testWaitReplacesKeyOnOrdinaryBar() throws Exception { drive(B48WaitBarFixture::ordinary); }
    public void testDialogAndFocus() throws Exception { drive(B48KeysFixture::dialogAndFocus); }
    public void testCookieBanner() throws Exception { drive(B48HardSitesFixture::cookieBanner); }
    public void testNestedScroller() throws Exception { drive(B48HardSitesFixture::nestedScroller); }
    public void testInfiniteList() throws Exception { drive(B48HardSitesFixture::infiniteList); }
    public void testPointTapOnHumanCheckFramePauses() throws Exception { drive(B48PointFixture::humanCheckFrame); }
    public void testScreenshotCoversSecretsAndKeepsPagesLegible() throws Exception { drive(B48ScreenshotFixture::run); }
    public void testMissingPictureAndDarkSettingKeepLabels() throws Exception { drive(B61PictureFixture::run); }
}

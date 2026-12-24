/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */
package org.lemma.browser.sample;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Debug;
import android.os.Environment;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.lemma.browser.core.BrowserPage;
import org.lemma.browser.core.LookupPrototypeControl;
import org.lemma.browser.core.LookupPrototypeLifecycleFixture;
import org.lemma.browser.core.LookupPrototypeOpenResult;
import org.lemma.browser.core.LookupPrototypeSession;
import org.lemma.browser.core.PersonalTrackingFixture;
import org.lemma.browser.core.ProfileManager;
import org.lemma.browser.core.StrictPrivateEntry;
import org.lemma.browser.core.StrictPrivateLifecycleFixture;
import org.lemma.browser.core.StrictPrivateRequest;
import org.lemma.browser.core.StrictPrivateResult;
import org.lemma.browser.core.WatchRuntimeFixture;
import org.lemma.browser.shell.ManualTabView;
import org.lemma.browser.shell.companion.CompanionBrowser;
import org.lemma.browser.shell.features.B40MediaSurfaceFixture;
import org.lemma.browser.shell.features.MediaPlaybackService;
import org.lemma.browser.shell.features.PrivateMediaPlaybackService;
import org.lemma.browser.shell.omnibox.BrowserChromePreferences;
import org.lemma.browser.shell.pagetools.NarrationCommands;
import org.lemma.browser.shell.pagetools.PageToolPreferences;

@SuppressWarnings("deprecation")
public class FixtureTest extends GuardedBrowserFixtureTest {
    /**
     * B47 device fixtures must be reachable from the in-scope selected FixtureTest class.
     * The fixed Gradle class filter deliberately remains unchanged (B47's scope excludes build.gradle).
     * An InstrumentationTestSuite injects the real Instrumentation and runs *every* test of each class.
     */
    private void runB47DeviceSuite(Class<? extends junit.framework.TestCase> fixtureClass) {
        android.test.InstrumentationTestSuite suite =
                new android.test.InstrumentationTestSuite(getInstrumentation());
        suite.addTestSuite(fixtureClass);
        junit.framework.TestResult result = new junit.framework.TestResult();
        result.addListener(new junit.framework.TestListener() {
            @Override public void startTest(junit.framework.Test test) {
                Log.i("B47-device", "START " + test.toString());
            }
            @Override public void endTest(junit.framework.Test test) {
                Log.i("B47-device", "END " + test.toString());
            }
            @Override public void addError(junit.framework.Test test, Throwable error) {
                Log.e("B47-device", "ERROR " + test, error);
            }
            @Override public void addFailure(junit.framework.Test test, junit.framework.AssertionFailedError error) {
                Log.e("B47-device", "FAIL " + test, error);
            }
        });
        suite.run(result);
        StringBuilder report = new StringBuilder();
        for (java.util.Enumeration<junit.framework.TestFailure> failures = result.failures();
                failures.hasMoreElements();) {
            junit.framework.TestFailure failure = failures.nextElement();
            report.append(failure.failedTest()).append("\n").append(failure.trace()).append("\n");
        }
        for (java.util.Enumeration<junit.framework.TestFailure> errors = result.errors();
                errors.hasMoreElements();) {
            junit.framework.TestFailure failure = errors.nextElement();
            report.append(failure.failedTest()).append("\n").append(failure.trace()).append("\n");
        }
        assertTrue("B47 selected suite has no tests: " + fixtureClass.getSimpleName(), result.runCount() > 0);
        assertTrue("B47 " + fixtureClass.getSimpleName() + " ran " + result.runCount() +
                " tests with " + result.failureCount() + " failures and " + result.errorCount() +
                " errors:\n" + report, result.wasSuccessful());
    }

    public void testB47ConversationLinksSelectedInFullRun() {
        runB47DeviceSuite(B47ConversationLinksFixtureTest.class);
    }
    public void testB47AnswersSelectedInFullRun() {
        runB47DeviceSuite(B47AnswersFixture.class);
    }
    public void testB47ComposerSelectedInFullRun() {
        runB47DeviceSuite(B47ComposerFixtureTest.class);
    }
    public void testB47ConversationComposerSelectedInFullRun() {
        runB47DeviceSuite(B47ConversationComposerFixtureTest.class);
    }
    public void testB47TabsSelectedInFullRun() {
        runB47DeviceSuite(B47TabsFixtureTest.class);
    }
    public void testB47DialogsSelectedInFullRun() {
        runB47DeviceSuite(B47DialogFixturesTest.class);
    }
    public void testB47LibrarySelectedInFullRun() {
        runB47DeviceSuite(B47LibraryFixture.class);
    }
    public void testB47MediaSelectedInFullRun() {
        runB47DeviceSuite(B47MediaFixture.class);
    }

    private static final String CATALOGUE = "http://127.0.0.1:8765/";
    private static final String COOKIES = CATALOGUE + "b6/";
    private static final String STRICT_PRIVATE_TITLE = "Strict private browsing";
    private MainActivity freshPersonalHost;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (freshPersonalHost != null) {
                PersonalTabsFixture.finishAndReset(getInstrumentation(), freshPersonalHost);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testB69NamedGroupSendsOneQuestionAndGuideUsesTheCoreContract() {
        new org.lemma.browser.shell.companion.GroupAskFixture().readingOnly();
    }

    public void testB69LongerSearchNamesConfirmedPagesAndWaitsForOwnerControls() {
        B69LongerSearch.run(getActivity(), getInstrumentation());
    }

    public void testB38VisibleResearchPausesOnTouchBubbleLeaveAndLock() {
        B38ResearchFixture.run(getActivity(), getInstrumentation());
    }

    public void testB38CitedSourcesOpenWithOnePersonalSlotFree() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B38CitedSourcesFixture.run(activity, getInstrumentation(), true));
    }

    public void testB38CitedSourcesStayGroupedWithTabGroupsDisabled() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B38CitedSourcesFixture.run(activity, getInstrumentation(), false));
    }

    public void testB38QueuedResearchRechecksApprovalBeforeServiceRead() {
        org.lemma.browser.guard.ResearchAuthorizationFixture.run(getInstrumentation().getTargetContext(), getInstrumentation());
    }

    public void testB38ReadRecipesInitializeAndResolveBoundedArguments() {
        org.lemma.browser.guard.ResearchAuthorizationFixture.checkRecipeTemplates();
    }

    public void testB38ResearchRejectsResponseCookiesAndPersonalProfileCookies() throws Exception {
        MainActivity activity = getActivity();
        ProfileManager profiles = new ProfileManager(activity, () -> true);
        PageOpener<BrowserPage> personal = (url, onTitle) -> show(activity, profiles.openPersonal(activity, url, onTitle));
        AutoCloseable seed = openAndExpect(personal, "seed-personal", "seeded-personal");
        try {
            assertTrue("Research accepted a response cookie or inherited the personal jar",
                    org.lemma.browser.guard.ResearchCookieFixture.check(activity).get(75, TimeUnit.SECONDS));
            verifyCookie(personal, "personal");
        } finally {
            closeOnMain(seed);
        }
    }

    public void testB35ViewStepContract() {
        B35MarksFixture.contract(getInstrumentation());
    }

    public void testB35OnlyCommittedElementIdsReachLive() throws Exception {
        B35SharedCaptureFixture.verify();
    }

    public void testB35DrawnCaptureRedactsBeforeEncoding() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B35DrawingFixture.capture(activity, getInstrumentation()));
    }

    public void testB35MarksReanchorAndClear() {
        B35MarksFixture.anchors(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testB35LiveWatchOverlay() {
        Bf4WatchFixture.liveOverlay(getActivity(), getInstrumentation());
    }

    public void testB1PassiveLifecycleFixture() {
        B1LifecycleFixture.run(getActivity(), getInstrumentation());
    }

    public void testB1LockedScreenObservationRequiresDisplayOff() {
        B1RegressionFixtures.checkLockedScreenObservation();
    }

    public void testB1LockedWindowDeadlinesAndProgress() {
        B1LockWindowFixtures.checkObservation();
    }

    public void testB1OwnTaskRefusalAndStop() {
        B1RegressionFixtures.checkTaskOutcomes(getInstrumentation());
    }

    public void testB1VanishedOwnedTaskLookupAndReturn() {
        B1RegressionFixtures.checkVanishedTask(getInstrumentation());
    }

    public void testB1StopClosesAnIncompleteLoopbackRequest() {
        B1RegressionFixtures.checkIncompleteRequest();
    }

    public void testB3OwnedViewInput() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            B3InputFixture.run(activity, getInstrumentation());
        });
    }

    public void testB3OwnerProbeOnLoopback() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            B3OwnerTest.mountProbeShell(activity, getInstrumentation());
            B3OwnerProbe.verifyFixture(activity, getInstrumentation());
        });
    }

    public void testBf2TrustedStepsAndOwnerPause() {
        Bf2DriveFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf2HeldGeckoRequestApprovals() {
        Bf2HeldRequestFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4ClassifiedReviewStopsTheNextStep() {
        Bf4ReviewFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4KnownCheckoutHandsOffWithoutReadApproval() {
        Bf4ReviewFixture.checkout(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4RefusesReviewWhenTheGuardDeniesRead() {
        Bf4ReviewFixture.guardDeniesRead(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4TrapsInGeckoWithOnlyTheNetworkGuard() {
        Bf4GuardTrapFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveTrapClassificationAndReview() {
        Bf4TrapMatrixFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveFetchCartApproval() {
        Bf4LiveCartFixture.fetch(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveBeaconCartApproval() {
        Bf4LiveCartFixture.beacon(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveWorkerCartApproval() {
        Bf4LiveCartFixture.worker(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveExplicitGetCartApproval() {
        Bf4LiveCartFixture.explicitGet(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LivePlannedPostCartApproval() {
        Bf4LiveCartFixture.plannedPost(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4LiveClassifiedGatewayHandoff() {
        Bf4LiveCartFixture.gatewayHandoff(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4WatchSettingsBundle() {
        WatchRuntimeFixture.verifySettingsReply();
    }

    public void testBf4WatchFirstPaintAndNativeCommands() {
        Bf4WatchFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testBf4WatchGuardsLifecycleRequests() {
        Bf4WatchFixture.guardLifecycle(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testB24PaymentHandoverOpensChooserOnlyFromOwnerTap() {
        B24PaymentFixture.run(awaitFocusedGeckoFixtureHost(), getInstrumentation());
    }

    public void testB24GatewayRetryFromLiveOwnerCheckout() {
        B24PaymentFixture.runGateway(getActivity(), getInstrumentation(), B24PaymentFixture.GatewayEntry.OPEN_TAB, true);
    }

    public void testB24GatewayRetryFromSameTab() {
        B24PaymentFixture.runGateway(getActivity(), getInstrumentation(), B24PaymentFixture.GatewayEntry.NAVIGATE, true);
    }

    public void testB24OwnerCanFollowGatewayRedirect() {
        B24PaymentFixture.runGateway(getActivity(), getInstrumentation(), B24PaymentFixture.GatewayEntry.OWNER_TAP, true);
    }

    public void testB24OwnerGatewayRespectsHostNavigationPolicy() {
        B24PaymentFixture.runGateway(getActivity(), getInstrumentation(), B24PaymentFixture.GatewayEntry.OWNER_TAP, false);
    }

    static Intent geckoFixtureWindowIntent(Context context) {
        return new Intent(Intent.ACTION_MAIN).setClass(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_GECKO_FIXTURE_WINDOW, true);
    }

    private MainActivity awaitFocusedGeckoFixtureHost() {
        setActivityIntent(geckoFixtureWindowIntent(getInstrumentation().getTargetContext()));
        MainActivity activity = getActivity();
        getInstrumentation().runOnMainSync(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            assertTrue("Gecko fixture must start with an empty window",
                    content.getChildAt(0) instanceof ViewGroup host && host.getChildCount() == 0);
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
        // These fixtures construct Drive after onResume. Its lifecycle reads the owner's
        // current window focus at construction, which can arrive after getActivity returns.
        awaitActivityFocus(activity, "Gecko fixture setup");
        return activity;
    }

    static String driveWindowState(MainActivity activity) {
        return "ownerFocus=" + activity.hasWindowFocus()
                + ", ownerLifecycle=" + activity.getLifecycle().getCurrentState()
                + ", interactive=" + activity.getSystemService(PowerManager.class).isInteractive()
                + ", keyguardLocked=" + activity.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    static String currentFixtureWindow(Instrumentation instrumentation) {
        try {
            for (String line : windowDump(instrumentation, "displays").split("\n")) {
                String summary = line.trim();
                if (summary.startsWith("mCurrentFocus=")) return summary;
            }
        } catch (IOException unavailable) {
            return "focused window unavailable";
        }
        return "focused window unavailable";
    }

    public void testBf2WarmPaperApprovalScreenshotAndTalkBack() {
        Bf2ApprovalFixture.screenshot(getActivity(), getInstrumentation(), false);
    }

    public void testBf2WarmGraphiteApprovalScreenshotAndTalkBack() {
        Bf2ApprovalFixture.screenshot(getActivity(), getInstrumentation(), true);
    }

    public void testB25WarmPaperPasskeyScreenshotsAndTalkBack() {
        B25ApprovalFixture.screenshots(getActivity(), getInstrumentation(), false);
    }

    public void testB25WarmGraphitePasskeyScreenshotsAndTalkBack() {
        B25ApprovalFixture.screenshots(getActivity(), getInstrumentation(), true);
    }

    public void testB25PasskeyRuntimeFocusAndHandoff() {
        B25ApprovalFixture.runtimeFocusAndHandoff(getActivity(), getInstrumentation());
    }

    public void testB39MiniBrowserTransfersLivePersonalTab() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            B39MiniBrowserFixture.transfer(activity, getInstrumentation());
            B39MiniBrowserFixture.deniedNavigationDoesNotFetchIcons(activity, getInstrumentation());
        });
    }

    public void testB39MiniBrowserRequestsNoOverlayPermission() {
        B39MiniBrowserFixture.noOverlayPermission(getActivity());
    }

    public void testB39MiniBrowserDragClosesAboveFloatingPage() {
        B39MiniBrowserFixture.dropToClose(getActivity(), getInstrumentation());
    }

    public void testB39MiniBrowserBubbleDragCanMoveAndClose() {
        B39MiniBrowserFixture.bubbleDragToClose(getActivity(), getInstrumentation());
    }

    public void testB39MiniBrowserNarrowDockKeepsOmniboxTarget() {
        B39MiniBrowserFixture.narrowDockAddress(getActivity(), getInstrumentation());
    }

    public void testB39MiniBrowserShortDockKeepsPageVisibleWithCompanion() {
        B39MiniBrowserFixture.shortDockCompanion(getActivity(), getInstrumentation());
    }

    public void testB39InactiveMiniMemberKeepsFullBrowserDelegates() {
        B39MiniBrowserFixture.fullTabDelegates(getActivity(), getInstrumentation(), this::clickTabControl);
    }

    public void testB39MiniDownloadUsesPickerAndSharedLibrary() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-links.html");
            awaitManualTitle(activity, "Fixture downloads and app links");
            B39MiniDownloadFixture.verify(activity, getInstrumentation());
        });
    }

    public void testB39InlineAudioLeavesWithoutPictureInPicture() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B39MiniMediaFixture.inlineAudioLeavesWithoutPictureInPicture(
                        activity, getInstrumentation(), () -> clickTabControl("Play fixture audio")));
    }

    public void testB39InlineVideoEntersPictureInPicture() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B39MiniMediaFixture.inlineVideoEntersPictureInPicture(
                        activity, getInstrumentation(), () -> clickTabControl("Play inline fixture video")));
    }

    public void testB39PlayingFullTabKeepsBubbleControls() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-media.html");
            awaitManualTitle(activity, "Fixture browser media");
            B39MiniMediaFixture.playingFullTabKeepsBubbleControls(activity, getInstrumentation(), () -> {
                clickTabControl("Play fixture audio");
                awaitManualTitle(activity, "Fixture audio playing");
            }, this::clickTabControl);
        });
    }

    public void testB39MiniTabsShowWindowBadgeUntilEvicted() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B39MiniBrowserFixture.windowBadges(activity, getInstrumentation(), index -> {
                    clickTabControl("New tab");
                    enterAddress(activity, CATALOGUE + "b9-links.html?window=" + index);
                }));
    }

    public void testB32DefaultBrowserOpensWebIntentInANewPersonalTab() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var supportsBrowserActions = new AtomicBoolean();
            getInstrumentation().runOnMainSync(() -> {
                View browser = personalBrowser(activity);
                supportsBrowserActions.set(browser instanceof org.lemma.browser.shell.settings.BrowserActivityActions);
            });
            assertTrue("The active Personal view must supply B32 activity callbacks", supportsBrowserActions.get());
            var before = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
            Intent http = new Intent(Intent.ACTION_VIEW, Uri.parse(CATALOGUE + "book.html"))
                    .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(activity.getPackageName());
            Intent https = new Intent(http).setData(Uri.parse("https://fixture.invalid/"));
            for (Intent web : List.of(http, https)) {
                var handler = web.resolveActivity(activity.getPackageManager());
                assertNotNull("The sample must qualify to handle both web schemes", handler);
                assertEquals(MainActivity.class.getName(), handler.getClassName());
            }

            getInstrumentation().runOnMainSync(() -> activity.startActivity(http));
            awaitManualTitle(activity, "Sample book record");
            awaitAddress(activity, CATALOGUE + "book.html");
            var after = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
            assertEquals(before.size() + 1, after.size());
            assertTrue("The previous tab's address must be preserved", after.contains(before.get(1)));
            assertEquals(selectedTab(after) + "\t" + CATALOGUE + "book.html", after.get(after.size() - 1));
        });
    }

    public void testB30GeckoContextMenusAndOwnerActions() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.contextMenus(activity, getInstrumentation()));
    }

    public void testB69ImageSizeAndUnknownSizeLeaveNoGap() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.lineImageSizes(activity, getInstrumentation()));
    }

    public void testB30OrdinaryAttachmentAndFixtureCookieScope() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.ordinaryAttachment(activity, getInstrumentation()));
    }

    public void testB30ToolbarMenuDispatchesOnNativeHome() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.menuOnNativeHome(activity, getInstrumentation()));
    }

    public void testB30PersonalMenuAddsAndSelectsNewPrivateTab() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enableSwitcherViewIds();
            try {
                getInstrumentation().runOnMainSync(() ->
                        org.lemma.browser.shell.PrivateTabsActivity.Companion.open(activity, CATALOGUE + "book.html"));
                assertTrue(tabControl("Sample book record", false, 60_000));
                openTabTray();
                awaitPrivateCards(1);
                clickTabControl("Personal tabs");
                awaitActivityFocus(activity, "return to the Personal menu with one Private tab retained");

                clickNewPrivateTabFromPersonalMenu();
                assertPrivateNativeHome(activity);
                openTabTray();
                awaitPrivateCards(2);
                List<AccessibilityNodeInfo> cards = activeSwitcherViews("tab_switcher_tab");
                String newTab = activity.getString(org.lemma.browser.shell.R.string.browser_new_private_tab);
                assertTrue("The new blank Private tab must be selected", cards.stream().anyMatch(card ->
                        card.isSelected() && newTab.equals(String.valueOf(card.getContentDescription()))));
                assertTrue("The original Private tab must remain in the background", cards.stream().anyMatch(card ->
                        !card.isSelected() && String.valueOf(card.getContentDescription()).startsWith("Sample book record")));
            } finally {
                closePrivateFixtureTabs(activity);
            }
        });
    }

    public void testB30PersonalMenuCreatesOnePrivateTabOnFirstLaunch() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enableSwitcherViewIds();
            try {
                clickNewPrivateTabFromPersonalMenu();
                assertPrivateNativeHome(activity);
                openTabTray();
                awaitPrivateCards(1);
            } finally {
                closePrivateFixtureTabs(activity);
            }
        });
    }

    private void clickNewPrivateTabFromPersonalMenu() {
        clickTabControl("Menu");
        clickTabControl("Expand menu");
        clickTabControl("New private tab");
    }

    public void testB30MenuPreservesEditedLibraryBookmarkIdentity() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.bookmarkIdentity(activity, getInstrumentation()));
    }

    public void testB30TabMenuActionsUseTheLiveSwitcher() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.tabMenuActions(activity, getInstrumentation()));
    }

    public void testB30RepeatedImageContextAfterCancelledDownload() throws Exception {
        try (AutoCloseable inputLogging = B30MenuFixture.nativeInputLogging()) {
            withFreshPersonalTabs((activity, context, snapshot) ->
                    B30MenuFixture.repeatedImageContext(activity, getInstrumentation()));
        }
    }

    public void testB37ImageProvenanceEntryPointsAskEachTime() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B30MenuFixture.imageProvenance(activity, getInstrumentation()));
    }

    public void testB37PublicReadServiceRejectsPrivatePeersAndRevokedRules() {
        org.lemma.browser.core.ProvenanceReadFixture.verify(getInstrumentation().getTargetContext());
    }

    public void testB37LensPostRequiresLiveOwnerVote() {
        org.lemma.browser.core.ProvenanceUploadFixture.verify(getInstrumentation().getTargetContext());
    }

    public void testB37ChatImageIsReencodedWithoutExif() {
        B37ImageFixture.reencode(getInstrumentation());
    }

    public void testB37CanaryLoadsLiveOwnerRuleInputs() {
        B37CanaryRulesFixture.verify(getActivity());
    }

    public void testB30MenuAndSelectionAccessibilityAt200Percent() throws Exception {
        try (AutoCloseable fontScale = B30MenuFixture.largeText(getInstrumentation())) {
            withFreshPersonalTabs((activity, context, snapshot) ->
                    B30MenuFixture.accessibility(activity, getInstrumentation()));
        }
    }

    public void testB34OsL46Contracts() throws Exception {
        B34ContractFixture.run(getInstrumentation());
        B34ContractFixture.transport();
    }

    public void testB34GeckoJpegRedaction() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseRedaction(activity, getInstrumentation()));
    }

    public void testB34CompanionModes() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseModes(activity, getInstrumentation()));
    }

    public void testB41SharedPhotoHandoffWaitsForSend() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseSharedPhotoHandoff(activity, getInstrumentation()));
    }

    public void testB34NeverAskRefusesCapture() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseNeverAsk(activity, getInstrumentation()));
    }

    public void testB34PickingDrawingAndAnotherTabStayLocal() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseStaging(activity, getInstrumentation()));
    }

    public void testB34LateHandOffPinsToTheOriginalPage() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseLateHandOff(activity, getInstrumentation()));
    }

    public void testB34HandOffPinsAfterActivityRecreation() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseRestoredHandOff(activity, getInstrumentation()));
    }

    public void testB34OnlyHttpsPageChipsReachTheFakeRelay() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseHttpsCapture(activity, getInstrumentation()));
    }

    public void testB34DefaultCompanionKeepsLateHostCallback() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseDefaultAskHost(activity, getInstrumentation()));
    }

    public void testB34SendUsesCurrentHttpsContextAfterChatOpenFails() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseSendWithContext(activity, getInstrumentation()));
    }

    public void testB34ExistingHostKeepsItsAskAboutCallback() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseExistingAskHost(activity, getInstrumentation()));
    }

    public void testB34TabGroupsKeepSeparateDrafts() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseTabGroups(activity, getInstrumentation()));
    }

    public void testB18ProviderDraftsWithoutCompanionTransport() throws Exception {
        setActivityIntent(new Intent().putExtra(MainActivityKt.COMPANION_DRAFTS_FIXTURE, true));
        withFreshPersonalTabs((activity, context, snapshot) ->
                B34CompanionFixture.exerciseProviderDrafts(activity, getInstrumentation()));
    }

    public void testB36MediaSaveOptions() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B36MediaFixture.run(activity, getInstrumentation()));
    }

    public void testB31ReaderFindZoomAndQrAccessibility() throws Exception {
        try (AutoCloseable zoom = isolateFixtureSiteZoom(getInstrumentation().getTargetContext());
             AutoCloseable fontScale = B30MenuFixture.largeText(getInstrumentation())) {
            withPageToolsCatalogue((activity, context, snapshot) -> {
                String article = CATALOGUE + "b31-reader.html";
                enterAddress(activity, article);
                awaitManualTitle(activity, "The library on the hill");
                awaitAddress(activity, article);
                var imported = new AtomicReference<org.lemma.browser.shell.pagetools.ReaderArticle>();
                getInstrumentation().runOnMainSync(() -> {
                    org.lemma.browser.shell.pagetools.PageReaderHost.setSendToReader(personalBrowser(activity),
                            data -> { imported.set(data); return kotlin.Unit.INSTANCE; });
                });
                clickTabControl("Reader view");
                assertTrue("Reader view should expose the article title on its own screen",
                        tabControl("The library on the hill", false, 10_000));
                clickTabControl("Send to Reader");
                var reader = imported.get();
                assertNotNull("The isolated Reader view should deliver its article payload", reader);
                assertEquals(article, reader.getUrl());
                assertEquals("The library on the hill", reader.getTitle());
                assertTrue(reader.getText().contains("The hill library welcomes readers"));
                assertFalse(reader.getText().contains("B31_DO_NOT_READ"));
                assertTrue(tabControl("Listen to this page", false, 2_000));
                clickTabControl("Reader appearance");
                assertTrue(tabControl("Larger text", false, 2_000));
                clickTabControl("Larger text");
                assertTrue(tabControl("Text size, 3 of 4", false, 2_000));
                getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                clickTabControl("Close Reader view");
                awaitActivityFocus(activity, "return from the isolated reader");
                clickTabControl("Change article route");
                awaitAddress(activity, article + "?chapter=second");
                clickTabControl("Reader view");
                clickTabControl("Send to Reader");
                assertEquals(article + "?chapter=second", imported.get().getUrl());
                clickTabControl("Close Reader view");
                awaitActivityFocus(activity, "return from the updated article");

                clickPageMenu("Find in page");
                setFindQuery(activity, "Orchid");
                assertTrue(tabControl("1 of 3 matches", false, 5_000));
                clickTabControl("Find options");
                clickTabControl("Whole words");
                assertTrue(tabControl("1 of 2 matches", false, 5_000));
                clickTabControl("Find options");
                clickTabControl("Match case");
                assertTrue(tabControl("1 of 1 matches", false, 5_000));
                clickTabControl("Close find");

                String zoomSite = CATALOGUE + "b31-zoom.html";
                enterAddress(activity, zoomSite);
                awaitManualTitle(activity, "Zoom page fixture");
                clickTabControl("Zoom sample");
                int before = waitForZoomButtonWidth(activity, 100, 1, Integer.MAX_VALUE);
                clickPageMenu("Zoom");
                clickTabControl("Zoom in");
                clickTabControl("Zoom in");
                clickTabControl("Zoom in");
                assertTrue(tabControl("130%", false, 2_000));
                getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                awaitActivityFocus(activity, "return from zoom controls");
                int larger = waitForZoomButtonWidth(activity, 130, before + 1, Integer.MAX_VALUE);
                assertTrue("Gecko must reflow the current page at the new zoom", larger > before);

                clickPageMenu("New tab");
                enterAddress(activity, "http://localhost:8765/b31-zoom.html");
                awaitManualTitle(activity, "Zoom page fixture");
                clickTabControl("Zoom sample");
                int independent = waitForZoomButtonWidth(activity, 100, 1, larger - 1);
                assertTrue("A different site should use its own zoom", independent < larger);
                if (!tabControl("Personal tab 1", false, 500)) clickTabControl("2 tabs");
                clickTabControl("Personal tab 1");
                awaitAddress(activity, zoomSite);
                assertEquals("Tab focus should reapply the selected site's zoom without reloading",
                        larger, waitForZoomButtonWidth(activity, 130, larger, larger));
                new B32BrowserFixture(activity, getInstrumentation()).verifySettingsPreserveSiteZoom(130);
                var monitor = getInstrumentation().addMonitor(
                        org.lemma.browser.shell.pagetools.PageShortcutActivity.class.getName(), null, false);
                Activity shortcut = null;
                try {
                    var target = new org.lemma.browser.shell.pagetools.ShortcutTarget(
                            "org.lemma.browser.shell.OPEN_SITE_SHORTCUT", "http://localhost:8765/b31-zoom.html");
                    var intent = org.lemma.browser.shell.pagetools.PageShortcutsKt.shortcutIntent(context, target, null);
                    getInstrumentation().runOnMainSync(() -> activity.startActivity(intent));
                    shortcut = getInstrumentation().waitForMonitorWithTimeout(monitor, 10_000);
                    assertNotNull("The shortcut must open its own browser window", shortcut);
                    clickTabControl("Zoom sample");
                    assertEquals(independent, waitForZoomButtonWidth(shortcut, 100, independent, independent));
                } finally {
                    if (shortcut != null) getInstrumentation().runOnMainSync(shortcut::finish);
                    getInstrumentation().removeMonitor(monitor);
                }
                awaitActivityFocus(activity, "return to the already loaded browser window");
                assertEquals("Window focus should restore the foreground site's zoom",
                        larger, waitForZoomButtonWidth(activity, 130, larger, larger));
                clickPageMenu("Zoom");
                assertTrue(tabControl("130%", false, 2_000));
                clickTabControl("Reset zoom");
                getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);

                awaitActivityFocus(activity, "return from zoom controls before sharing");
                clickPageMenu("Share…");
                clickTabControl("QR code");
                assertTrue(tabControl("QR code for the page address", false, 3_000));
                clickTabControl("Close QR code");
            });
        }
    }

    public void testB31FindOptionsStayActiveAcrossMatchNavigation() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            String article = CATALOGUE + "b31-reader.html";
            enterAddress(activity, article);
            awaitManualTitle(activity, "The library on the hill");
            awaitAddress(activity, article);
            clickPageMenu("Find in page");
            setFindQuery(activity, "Orchid");
            assertTrue(tabControl("1 of 3 matches", false, 5_000));
            clickTabControl("Find options");
            clickTabControl("Whole words");
            assertTrue(tabControl("1 of 2 matches", false, 5_000));
            clickTabControl("Next");
            assertTrue(tabControl("2 of 2 matches", false, 5_000));
            clickTabControl("Previous");
            assertTrue(tabControl("1 of 2 matches", false, 5_000));
            clickTabControl("Find options");
            clickTabControl("Match case");
            assertTrue(tabControl("1 of 1 matches", false, 5_000));
            clickTabControl("Close find");
        });
    }

    public void testB31ReaderIsAvailableOnTheFirstPageOfANewTab() throws Exception {
        withPageToolsCatalogue((activity, context, snapshot) -> {
            clickPageMenu("New tab");
            String article = CATALOGUE + "b31-reader.html";
            enterAddress(activity, article);
            awaitManualTitle(activity, "The library on the hill");
            assertTrue("The first document must connect the Reader icon", tabControl("Reader view", false, 10_000));
            clickPageMenu("Reader view");
            assertTrue("The menu must open the isolated article", tabControl("The library on the hill", false, 10_000));
            clickTabControl("Close Reader view");
        });
    }

    public void testB31NarrationControlsUseTheB9ServiceWithTheScreenOff() throws Exception {
        withPageToolsCatalogue((catalogue, context, snapshot) -> withNarrationTasks(catalogue, this::verifyScreenOffNarration));
    }

    public void testB31NarrationFailureReturnsToTheCatalogue() throws Exception {
        withPageToolsCatalogue((catalogue, context, snapshot) -> {
            var windows = new ArrayList<Activity>();
            var injected = new AssertionError("Injected narration fixture failure while asleep");
            var power = catalogue.getSystemService(PowerManager.class);
            try {
                withNarrationTasks(catalogue, (activity, existing) -> {
                    windows.add(existing);
                    windows.add(activity);
                    setNarrationDisplay(power, false);
                    throw injected;
                });
                fail("The original narration assertion must reach the caller");
            } catch (AssertionError failure) {
                if (failure != injected || failure.getSuppressed().length != 0) throw failure;
            }
            assertEquals(2, windows.size());
            for (Activity window : windows) {
                assertTrue("Both narration windows must be destroyed", window.isDestroyed());
            }
            assertTrue("The fixture must wake the device after a failure", power.isInteractive());
            assertFalse("The catalogue must be unlocked", catalogue.getSystemService(KeyguardManager.class).isKeyguardLocked());
            if (!activityHasFocus(catalogue)) {
                fail("The catalogue must have focus after a failure: " + fixtureWindowState(catalogue, getInstrumentation()));
            }
        });
    }

    @FunctionalInterface
    private interface NarrationCheck {
        void run(Activity activity, Activity existing) throws Exception;
    }

    private void withNarrationTasks(MainActivity catalogue, NarrationCheck check) throws Exception {
        // A failure in either narration window must still return to the real catalogue behind them.
        try (AutoCloseable restoreCatalogue = () -> {
            restoreNarrationWindow(catalogue, catalogue.getSystemService(PowerManager.class),
                    "Restore the catalogue after closing both narration tasks");
            PersonalTabsFixture.awaitCatalogueTitle(getInstrumentation(), catalogue);
        }) {
            Activity existing = launchPageToolsHost();
            try (AutoCloseable closeExisting = () -> finishNarrationTask(existing)) {
                assertTrue("The other narration window must own a separate task", catalogue.getTaskId() != existing.getTaskId());
                awaitActivityFocus(existing, "open the existing fixture window");
                Activity activity = launchPageToolsHost();
                try (AutoCloseable closeActivity = () -> finishNarrationTask(activity)) {
                    assertTrue("Narration must own a fresh task", existing.getTaskId() != activity.getTaskId());
                    assertTrue("Narration must leave the catalogue in its own task", catalogue.getTaskId() != activity.getTaskId());
                    awaitActivityFocus(activity, "start the Reader narration fixture");
                    var display = activity.getSystemService(PowerManager.class);
                    // The synthetic narrator has no audio device to keep the CPU running
                    // during a screen-off pause or while recovering from an assertion.
                    var controls = display.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lemma:ReaderNotificationFixture");
                    controls.acquire();
                    try (AutoCloseable release = controls::release;
                         AutoCloseable restore = () -> restoreNarrationWindow(activity, display,
                                 "Restore the browser window after screen-off narration")) {
                        check.run(activity, existing);
                    }
                }
            }
        }
    }

    private void finishNarrationTask(Activity activity) throws Exception {
        activity.runOnUiThread(activity::finishAndRemoveTask);
        PersonalTabsFixture.awaitWindow(activity, activity::isDestroyed, "finish a narration task");
    }

    private Activity launchPageToolsHost() {
        var instrumentation = getInstrumentation();
        Context context = instrumentation.getTargetContext();
        String action = "org.lemma.browser.sample.PAGE_TOOLS_HOST." + UUID.randomUUID();
        var intent = new Intent(context, B31PageToolsHostActivity.class).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        var monitor = instrumentation.addMonitor(new IntentFilter(action), null, false);
        try {
            context.startActivity(intent);
            Activity activity = monitor.waitForActivityWithTimeout(15_000);
            assertNotNull("Android did not launch the page-tools fixture window", activity);
            return activity;
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    private void verifyScreenOffNarration(Activity activity, Activity otherWindow) throws Exception {
        var privateService = activity.getPackageManager().getServiceInfo(
                new ComponentName(activity, PrivateMediaPlaybackService.class), 0);
        assertFalse(privateService.exported);
        assertEquals(activity.getPackageName() + ":lemma_private", privateService.processName);
        var notification = MediaPlaybackService.narrationNotification(activity, false);
        String title = "B31 fixture narration";
        var operations = new LinkedBlockingQueue<String>();
        NarrationCommands commands = new NarrationCommands() {
            @Override public void play() { notification.started(this, title); operations.add("play"); }
            @Override public void pause() { notification.paused(this, title); operations.add("pause"); }
            @Override public void stop() { notification.clear(this); operations.add("stop"); }
        };
        var display = activity.getSystemService(PowerManager.class);
        try (AutoCloseable stop = () -> getInstrumentation().runOnMainSync(commands::stop)) {
            getInstrumentation().runOnMainSync(() -> notification.started(commands, title));
            awaitNarrationNotification(activity, title, PlaybackState.STATE_PLAYING);
            // Waking the device unlocks whichever task was on top. Exercise the case
            // where that is a different window of this app, with the same component.
            focusNarrationTask(otherWindow, SystemClock.elapsedRealtime() + 15_000,
                    "Focus the other fixture window before sleep");
            setNarrationDisplay(display, false);
            var playing = awaitNarrationNotification(activity, title, PlaybackState.STATE_PLAYING);
            playing.actions[0].actionIntent.send();
            assertEquals("pause", operations.poll(5, TimeUnit.SECONDS));
            var paused = awaitNarrationNotification(activity, title, PlaybackState.STATE_PAUSED);
            assertFalse("The previous Pause button cannot resume paused narration",
                    hasNarrationControls(activity, playing, PlaybackState.STATE_PAUSED));
            paused.actions[0].actionIntent.send();
            assertEquals("play", operations.poll(5, TimeUnit.SECONDS));
            var resumed = awaitNarrationNotification(activity, title, PlaybackState.STATE_PLAYING);
            assertFalse("The previous Play button cannot pause resumed narration",
                    hasNarrationControls(activity, paused, PlaybackState.STATE_PLAYING));
            resumed.actions[1].actionIntent.send();
            assertEquals("stop", operations.poll(5, TimeUnit.SECONDS));
            assertFalse("The playback controls should leave the display asleep", display.isInteractive());
        }
    }

    private void restoreNarrationWindow(Activity activity, PowerManager display, String stage) throws IOException {
        if (!display.isInteractive()) setNarrationDisplay(display, true);
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        var keyguard = activity.getSystemService(KeyguardManager.class);
        try (var command = getInstrumentation().getUiAutomation().executeShellCommand("wm dismiss-keyguard")) {
            while (keyguard.isKeyguardLocked() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50);
            }
            if (keyguard.isKeyguardLocked()) {
                fail(stage + ": keyguard remained locked (" + fixtureWindowState(activity, getInstrumentation()) + ")");
            }
        }
        focusNarrationTask(activity, deadline, stage);
    }

    private void focusNarrationTask(Activity activity, long deadline, String stage) throws IOException {
        int taskId = activity.getTaskId();
        assertTrue("Expected a live fixture task", taskId >= 0);
        try (var command = getInstrumentation().getUiAutomation().executeShellCommand("am task focus " + taskId)) {
            awaitActivityWindowFocus(activity, true, stage + " (task " + taskId + ")",
                    Math.max(0L, deadline - SystemClock.elapsedRealtime()));
        }
    }

    private void setNarrationDisplay(PowerManager display, boolean awake) {
        var automation = getInstrumentation().getUiAutomation();
        int key = awake ? KeyEvent.KEYCODE_WAKEUP : KeyEvent.KEYCODE_SLEEP;
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            var event = new KeyEvent(down, SystemClock.uptimeMillis(), action, key, 0);
            event.setSource(InputDevice.SOURCE_KEYBOARD);
            assertTrue("Android rejected " + KeyEvent.keyCodeToString(key), automation.injectInputEvent(event, false));
        }
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        while (display.isInteractive() != awake && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
        assertEquals("Display state after " + KeyEvent.keyCodeToString(key), awake, display.isInteractive());
    }

    private static Notification awaitNarrationNotification(Context context, String title, int expected) {
        var notifications = context.getSystemService(NotificationManager.class);
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        do {
            for (var posted : notifications.getActiveNotifications()) {
                var notification = posted.getNotification();
                if (!"lemma_browser_media".equals(notification.getChannelId()) ||
                        !title.contentEquals(notification.extras.getCharSequence(Notification.EXTRA_TITLE, ""))) continue;
                if (hasNarrationControls(context, notification, expected)) return notification;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("The B9 narration notification did not reach playback state " + expected);
    }

    private static boolean hasNarrationControls(Context context, Notification posted, int expectedState) {
        MediaSession.Token token = posted.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
        if (token == null || posted.actions == null || posted.actions.length != 2) return false;
        // An older notification keeps its own PendingIntents but shares the current MediaSession token.
        int primary = expectedState == PlaybackState.STATE_PLAYING
                ? org.lemma.browser.shell.R.string.browser_pause : org.lemma.browser.shell.R.string.browser_play;
        CharSequence stop = context.getText(org.lemma.browser.shell.R.string.browser_stop);
        if (!TextUtils.equals(posted.actions[0].title, context.getText(primary)) ||
                !TextUtils.equals(posted.actions[1].title, stop) ||
                posted.actions[0].actionIntent == null || posted.actions[1].actionIntent == null) return false;
        var state = new MediaController(context, token).getPlaybackState();
        return state != null && state.getState() == expectedState;
    }

    private static AutoCloseable isolateFixtureSiteZoom(Context context) {
        var prefs = context.getSharedPreferences(PageToolPreferences.FILE, Context.MODE_PRIVATE);
        var prior = prefs.getAll();
        // Both fixture sites start at the default zoom. Preserve absence as well as saved overrides.
        var sites = List.of(PageToolPreferences.SITE_ZOOM + "127.0.0.1", PageToolPreferences.SITE_ZOOM + "localhost");
        var clean = prefs.edit();
        sites.forEach(clean::remove);
        clean.apply();
        return () -> {
            var restore = prefs.edit();
            for (String site : sites) {
                if (prior.containsKey(site)) restore.putInt(site, (Integer) prior.get(site));
                else restore.remove(site);
            }
            restore.apply();
        };
    }

    private int waitForZoomButtonWidth(Activity activity, int percent, int minimum, int maximum) {
        var resources = activity.getResources();
        // Gecko's nsDeviceContext rounds the 60 layout units per CSS pixel at each scale.
        // At 200% system text, even two distinct site settings can produce the same device scale.
        int unitZoom = Math.max(1, Math.round(60f / resources.getDisplayMetrics().density));
        float zoom = resources.getConfiguration().fontScale * percent / 100f;
        int layoutUnits = Math.max(1, Math.round(unitZoom / zoom));
        String layout = "Zoom layout " + layoutUnits;
        long deadline = SystemClock.elapsedRealtime() + 8_000;
        assertTrue("Gecko did not render " + percent + "% at " + layout,
                tabControl(layout, false, 8_000));
        String label = "Zoom sample kept";
        var bounds = new Rect();
        // Gecko exposes HTML controls as virtual children. Its NodeProvider has no text search.
        long remaining = Math.max(0, deadline - SystemClock.elapsedRealtime());
        boolean found = PersonalTabsFixture.findControl(getInstrumentation(), label, remaining, Button.class, node -> {
            if (!node.refresh() || !node.isVisibleToUser() || !node.isClickable()
                    || !(TextUtils.equals(label, node.getText()) || TextUtils.equals(label, node.getContentDescription()))) {
                return false;
            }
            node.getBoundsInScreen(bounds);
            return bounds.width() >= minimum && bounds.width() <= maximum;
        });
        if (found) return bounds.width();
        throw new AssertionError("Expected Gecko button '" + label + "' width in [" + minimum + ", " + maximum
                + "] px. Last bounds " + bounds);
    }

    public void testB31PinnedShortcutIntentsTargetTheBrowser() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        var component = new ComponentName(context, org.lemma.browser.shell.pagetools.PageShortcutActivity.class);
        assertFalse(context.getPackageManager().getActivityInfo(component, 0).exported);
        String link = CATALOGUE + "b31-reader.html?chapter=second";
        var site = org.lemma.browser.shell.pagetools.PageShortcutsKt.shortcutIntent(context,
                new org.lemma.browser.shell.pagetools.ShortcutTarget("org.lemma.browser.shell.OPEN_SITE_SHORTCUT", link), null);
        assertEquals(component, site.getComponent());
        assertEquals(link, site.getDataString());
        String start = "https://books.example.test/app/start";
        String scope = "https://books.example.test/app/";
        var install = org.lemma.browser.shell.pagetools.PageShortcutsKt.shortcutIntent(context,
                new org.lemma.browser.shell.pagetools.ShortcutTarget("org.lemma.browser.shell.OPEN_INSTALLED_WEB_APP", start), scope);
        assertEquals(component, install.getComponent());
        assertEquals(start, install.getDataString());
        assertEquals("org.lemma.browser.shell.OPEN_INSTALLED_WEB_APP", install.getAction());
        assertEquals(scope, install.getStringExtra("org.lemma.browser.shell.PWA_SCOPE"));

        // A launcher opens the production shortcut from its own foreground task.
        Activity launcher = launchPageToolsHost();
        var opened = new AtomicReference<Activity>();
        try (AutoCloseable cleanup = () ->
                PersonalTabsFixture.finishTask(launcher, opened.get(), "destroy the pinned shortcut task")) {
            awaitActivityFocus(launcher, "open the pinned shortcut window");
            var monitor = getInstrumentation().addMonitor(component.getClassName(), null, false);
            try {
                getInstrumentation().runOnMainSync(() -> launcher.startActivity(site));
                Activity shortcut = monitor.waitForActivityWithTimeout(10_000);
                opened.set(shortcut);
                assertNotNull("A pinned link should start Lemma’s Gecko shortcut window", shortcut);
                assertEquals("The shortcut must open above its launcher", launcher.getTaskId(), shortcut.getTaskId());
                awaitActivityFocus(shortcut, "display the pinned site");
                assertTrue("The shortcut should render its link in the personal browser",
                        tabControl("Change article route", false, 10_000));
            } finally {
                getInstrumentation().removeMonitor(monitor);
            }
        }
    }

    public void testB31HindiFixtureAndOwnerPdfDownload() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            String hindi = CATALOGUE + "b31-hindi.html";
            enterAddress(activity, hindi);
            awaitManualTitle(activity, "Hindi page tools fixture");
            awaitAddress(activity, hindi);
            assertTrue("Opening the fixture should leave the original Hindi text visible",
                    tabControl("पुस्तकालय की यात्रा", false, 10_000));
            if (engineSupportsHindiToEnglish()) {
                assertTrue("Gecko advertised this pair, but the Hindi translation offer was missing",
                        tabControl("Translate from Hindi to English", false, 10_000));
                clickTabControl("Translation options");
                assertTrue(tabControl("Always translate this language", false, 2_000));
                assertTrue(tabControl("Never translate this site", false, 2_000));
                getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            } else {
                getInstrumentation().runOnMainSync(() -> {
                    View strip = activity.findViewById(org.lemma.browser.shell.R.id.page_translation_bar);
                    assertNotNull(strip);
                    assertEquals("Unsupported translations should hide the offer strip", View.GONE, strip.getVisibility());
                });
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;
            awaitActivityFocus(activity, "save the Hindi fixture as PDF");
            var previous = b31PdfDownloads(context);
            B30MenuFixture.awaitPrintablePage(activity, getInstrumentation(), hindi);
            clickPageMenu("Print or save as PDF");
            clickTabControl("Save as PDF");
            assertTrue(tabControl("Download file?", false, 10_000));
            assertEquals(previous, b31PdfDownloads(context));
            B33DownloadFixture.prepareFirstNotificationRequest(activity, getInstrumentation());
            clickDialogButton("SAVE");
            // This may be the process's first Save. Finish its one-time system prompt before closing the activity.
            B33DownloadFixture.allowNotificationsIfRequested(activity, getInstrumentation());
            assertPublishedPagePdf(context, previous);
        });
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    public void testB69LinePrintWaitsForOwnerBeforePublishingPdf() throws Exception {
        var instrumentation = getInstrumentation();
        withFreshLineTabs((activity, context, snapshot) -> {
            var previous = b31PdfDownloads(context);
            B69ReadingSelectionFixture.openPdfOffer(activity, instrumentation, CATALOGUE);
            assertEquals("A preview must not publish a file", previous, b31PdfDownloads(context));
            clickTabControl(context.getString(android.R.string.cancel));
            awaitActivityFocus(activity, "return from cancelling the PDF");
            assertEquals(previous, b31PdfDownloads(context));

            B69ReadingSelectionFixture.openPdfOffer(activity, instrumentation, CATALOGUE);
            assertEquals("Only the owner can confirm the download", previous, b31PdfDownloads(context));
            B33DownloadFixture.prepareFirstNotificationRequest(activity, instrumentation);
            clickTabControl(context.getString(org.lemma.browser.shell.R.string.line_file_save_here));
            B33DownloadFixture.allowNotificationsIfRequested(activity, instrumentation);
            assertPublishedPagePdf(context, previous);
        });
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    public void testB69LinePageMenuStarPersistsUntilRemoved() throws Exception {
        withFreshLineTabs((activity, context, snapshot) ->
                B69ReadingSelectionFixture.pageStar(activity, getInstrumentation()));
    }

    private void withFreshLineTabs(PersonalTabsFixture.Check check) throws Exception {
        var instrumentation = getInstrumentation();
        var chrome = instrumentation.getTargetContext().getSharedPreferences(
                BrowserChromePreferences.FILE_NAME, Context.MODE_PRIVATE);
        var before = chrome.getAll();
        var keys = List.of(BrowserChromePreferences.KEY_V12_LOOK, BrowserChromePreferences.KEY_LINE_LOOK);
        try {
            var enable = chrome.edit();
            for (String key : keys) enable.putBoolean(key, true);
            enable.apply();
            withFreshPersonalTabs(check);
        } finally {
            var restore = chrome.edit();
            for (String key : keys) {
                if (before.containsKey(key)) restore.putBoolean(key, (Boolean) before.get(key));
                else restore.remove(key);
            }
            restore.apply();
        }
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static void assertPublishedPagePdf(Context context, List<Uri> previous) throws IOException {
        var resolver = context.getContentResolver();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            for (Uri file : b31PdfDownloads(context)) {
                if (previous.contains(file)) continue;
                try {
                    try (var input = resolver.openInputStream(file)) {
                        assertNotNull(input);
                        assertEquals("%PDF-", new String(input.readNBytes(5), StandardCharsets.US_ASCII));
                    }
                    try (var descriptor = resolver.openFileDescriptor(file, "r");
                         var pdf = new android.graphics.pdf.PdfRenderer(descriptor)) {
                        assertTrue("Gecko's saved PDF should have a rendered page", pdf.getPageCount() > 0);
                    }
                } finally {
                    resolver.delete(file, null, null);
                }
                return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("The owner-confirmed PDF was not published in Downloads");
    }

    private boolean engineSupportsHindiToEnglish() throws InterruptedException {
        var supported = new AtomicBoolean();
        var checked = new CountDownLatch(1);
        getInstrumentation().runOnMainSync(() -> org.mozilla.geckoview.TranslationsController.RuntimeTranslation
                .isTranslationsEngineSupported().accept(capable -> {
                    if (!Boolean.TRUE.equals(capable)) {
                        checked.countDown();
                        return;
                    }
                    org.mozilla.geckoview.TranslationsController.RuntimeTranslation.listSupportedLanguages().accept(languages -> {
                        supported.set(languages != null && languages.fromLanguages != null && languages.toLanguages != null
                                && languages.fromLanguages.stream().anyMatch(language -> "hi".equals(language.code))
                                && languages.toLanguages.stream().anyMatch(language -> "en".equals(language.code)));
                        checked.countDown();
                    }, error -> checked.countDown());
                }, error -> checked.countDown()));
        assertTrue("The Gecko translation capability query did not complete", checked.await(20, TimeUnit.SECONDS));
        return supported.get();
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static List<Uri> b31PdfDownloads(Context context) {
        var result = new ArrayList<Uri>();
        var collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String id = MediaStore.Downloads._ID;
        try (var cursor = context.getContentResolver().query(collection, new String[]{id},
                MediaStore.Downloads.DISPLAY_NAME + " LIKE ? AND " + MediaStore.Downloads.MIME_TYPE
                        + " = ? AND " + MediaStore.Downloads.IS_PENDING + " = 0",
                new String[] {"page%.pdf", "application/pdf"}, id)) {
            assertNotNull(cursor);
            while (cursor.moveToNext()) result.add(ContentUris.withAppendedId(collection, cursor.getLong(0)));
        }
        return result;
    }

    public void testGuestReachesReadyFixtureAndGeckoLoadsTitle() throws Exception {
        URL ready = new URL("http://127.0.0.1:8765/ready");
        HttpURLConnection connection = (HttpURLConnection) ready.openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        try {
            assertEquals(200, connection.getResponseCode());
            try (BufferedReader input = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                assertEquals("lemma-fixture-ready", input.readLine());
                assertNull(input.readLine());
            }
        } finally {
            connection.disconnect();
        }

        // Reproduce a previous fixture leaving its HTTP authentication tab selected at shutdown.
        Context context = getInstrumentation().getTargetContext();
        PersonalTabsFixture.reset(context);
        String tab = "00000000-0000-4000-8000-000000000048";
        String previousSession = "lemma-tabs-v1\t1\t" + tab + "\t1\n" + tab + "\t" + CATALOGUE + "b9/auth\n";
        Files.write(PersonalTabsFixture.snapshot(context).toPath(), previousSession.getBytes(StandardCharsets.UTF_8));

        awaitCatalogueTitle(openFreshPersonalTabs());
    }

    private void awaitCatalogueTitle(MainActivity activity) {
        PersonalTabsFixture.awaitCatalogueTitle(getInstrumentation(), activity);
    }

    public void testB7ManualPersonalTabsKeepSeparateIdsAndRestore() throws Exception {
        withFreshPersonalTabs(this::verifyB7PersonalTray);
    }

    public void testB29SwipeCloseUndoKeepsLiveHistoryAndScroll() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.swipeCloseAndUndo(activity, getInstrumentation()));
    }

    public void testB29ClosingBackgroundMediaStopsBeforeUndoExpires() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.closingBackgroundMediaStopsItDuringUndo(activity, getInstrumentation()));
    }

    public void testB29GroupsRestoreAfterRestartAndExposeLabels() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            B29TabFixtures.createGroup(activity, getInstrumentation());
            PersonalTabsFixture.finishAndAwaitDestruction(activity);
            MainActivity restarted = (MainActivity) getInstrumentation().startActivitySync(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                            .setClass(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            setActivity(restarted);
            awaitCatalogueTitle(restarted);
            B29TabFixtures.assertRestoredGroup(restarted, getInstrumentation());
        });
    }

    public void testB29RoomMigrationPreservesTabsAndValidatesExportedSchema() {
        B29RoomMigrationFixture.run(getInstrumentation());
    }

    public void testB29PinnedGroupAppearsInGridAndList() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.pinnedGroupAppearsInGridAndList(activity, getInstrumentation()));
    }

    public void testB29RecentQueryRestoresFromMemoryWithoutPersistingQuery() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.recentQueryRestoresWithoutPersistingQuery(activity, getInstrumentation()));
    }

    public void testB29RecentRestoreKeepsUsedReplacementSessionAndHistory() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.recentRestorePreservesUsedReplacement(activity, getInstrumentation()));
    }

    public void testB29DeclaredFaviconDoesNotReplayTheDocument() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.declaredFaviconUsesLiveDocument(activity, getInstrumentation()));
    }

    public void testB29NavigationStartsBeforeOptionalIconSetupCompletes() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.navigationStartsBeforeOptionalIconSetupCompletes(activity, getInstrumentation()));
    }

    public void testB29EmptyGroupUndoAndLargeBadgeLayout() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.emptyGroupClosesWithUndoAndLargeBadgeDoesNotClip(activity, getInstrumentation()));
    }

    public void testB29PrivateLockLabelsAndStateAtTwoHundredPercent() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B29TabFixtures.privateLockLabelsAndLargeText(activity, getInstrumentation()));
    }

    public void testPersonalSwitcherRoutesToPrivateOnEverySupportedApi() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enableSwitcherViewIds();
            openTabTray();
            var runner = getInstrumentation();
            var monitor = runner.addMonitor(org.lemma.browser.shell.PrivateTabsActivity.class.getName(), null, true);
            try {
                clickActiveSwitcherView("tab_switcher_private", 0);
                assertEquals("Private must reach the activity that owns the lock and runtime availability check",
                        1, monitor.getHits());
            } finally {
                runner.removeMonitor(monitor);
            }
        });
    }

    public void testB29PrivateDirectOpenRetainsTabsAlongsideNativeHome() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var privateComponent = new ComponentName(activity, org.lemma.browser.shell.PrivateTabsActivity.class);
            var privateInfo = activity.getPackageManager().getActivityInfo(privateComponent, 0);
            assertEquals("Private tabs must return to their existing task", ActivityInfo.LAUNCH_SINGLE_TASK,
                    privateInfo.launchMode);
            assertEquals("Private tabs must have a separate task from Personal",
                    activity.getPackageName() + ".lemma_private", privateInfo.taskAffinity);
            enableSwitcherViewIds();
            try (AutoCloseable cleanup = () -> closePrivateFixtureTabs(activity)) {
                getInstrumentation().runOnMainSync(() ->
                        org.lemma.browser.shell.PrivateTabsActivity.Companion.open(activity, CATALOGUE + "book.html"));
                assertTrue(tabControl("Sample book record", false, 60_000));
                openTabTray("from the directly opened Private document");
                awaitPrivateCards(1);
                clickActiveSwitcherView("tab_switcher_add", 0);
                assertPrivateNativeHome(activity);
                openTabTray("from the first new Private home");
                awaitPrivateCards(2);
                clickTabControl("Personal tabs");
                awaitActivityFocus(activity, "return before configuring retained Private tray");
                getInstrumentation().runOnMainSync(() ->
                        org.lemma.browser.shell.PrivateTabsActivity.Companion.openSwitcher(activity, CATALOGUE));
                awaitPrivateCards(2);
                clickActiveSwitcherView("tab_switcher_tab", 0);
                assertTrue("The retained tab lost its directly opened document",
                        tabControl("Sample book record", false, 15_000));
                openTabTray("from the retained Private document");
                clickActiveSwitcherView("tab_switcher_add", 0);
                assertPrivateNativeHome(activity);
                openTabTray("from the second new Private home");
                awaitPrivateCards(3);
            }
        });
    }

    public void testB47PrivateSearchUsesDedicatedNativePage() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var options = new org.lemma.browser.shell.omnibox.BrowserChromePreferences(activity);
            boolean oldLook = options.getV12Look();
            options.setV12Look(true);
            enableSwitcherViewIds();
            try (AutoCloseable cleanup = () -> closePrivateFixtureTabs(activity)) {
                getInstrumentation().runOnMainSync(() ->
                        org.lemma.browser.shell.PrivateTabsActivity.Companion.openSwitcher(activity, CATALOGUE));
                awaitPrivateSwitcher();
                clickActiveSwitcherView("b46_private_new_tab_tile", 0);
                assertPrivateNativeHome(activity, true);
                assertTrue("Search privately is not clickable",
                        actOnBrowserWindowView(org.lemma.browser.shell.R.id.new_tab_search, 15_000,
                                node -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)));
                assertTrue("Private search destination was not mounted",
                        actOnBrowserWindowView(org.lemma.browser.shell.R.id.b47f_private_search_page, 15_000,
                                node -> node.isVisibleToUser()));
                assertTrue("Private search has no explicit Search action",
                        actOnBrowserWindowView(org.lemma.browser.shell.R.id.b47f_private_search_submit, 15_000,
                                node -> node.isClickable() && node.getText() != null &&
                                        "Search".contentEquals(node.getText())));
                assertTrue("Private search has no text input",
                        actOnBrowserWindowView(org.lemma.browser.shell.R.id.b47f_private_search_input, 15_000,
                                node -> node.isEditable()));
                assertFalse("Private search fell back to the address overlay",
                        actOnBrowserWindowView(org.lemma.browser.shell.R.id.omnibox_close, 500, node -> true));
            } finally {
                options.setV12Look(oldLook);
            }
        });
    }

    private void assertPrivateNativeHome(MainActivity activity) {
        assertPrivateNativeHome(activity, false);
    }

    private void assertPrivateNativeHome(MainActivity activity, boolean v12) {
        assertTrue("A new Private tab did not focus the address overlay",
                actOnBrowserWindowView(org.lemma.browser.shell.R.id.omnibox_close, 15_000,
                        node -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)));
        assertTrue("A new Private tab did not retain the Private home explanation",
                tabControl(activity.getString(v12 ? org.lemma.browser.shell.R.string.b46_private_home_history
                        : org.lemma.browser.shell.R.string.new_tab_private_title), false, 15_000));
        var keyguard = activity.getSystemService(android.app.KeyguardManager.class);
        boolean canLock = keyguard != null && keyguard.isDeviceSecure();
        assertTrue("The Private home omitted its labelled lock preference",
                actOnBrowserWindowView(org.lemma.browser.shell.R.id.new_tab_private_lock_switch, 15_000,
                        node -> node.isCheckable() && node.isEnabled() == canLock
                                && activity.getString(org.lemma.browser.shell.R.string.new_tab_private_lock)
                                        .equals(String.valueOf(node.getText()))));
        assertFalse("Private home exposed Personal shortcuts",
                actOnBrowserWindowView(org.lemma.browser.shell.R.id.new_tab_shortcut_tile, 500, node -> true));
        assertFalse("Private home exposed Continue rows",
                actOnBrowserWindowView(org.lemma.browser.shell.R.id.new_tab_continue, 500, node -> true));
    }

    public void testB8RoomDaoSearchSuggestBookmarkAndClear() {
        Bf1HistoryFixtures.runDaoTests(getInstrumentation().getTargetContext());
    }

    public void testB33DeleteLastHourKeepsOlderFixtureHistory() {
        B33ClearDataFixture.lastHour(getInstrumentation().getTargetContext(), getInstrumentation());
    }

    public void testB33RoomMigrationPreservesHistoryAndBookmarks() {
        B33MigrationFixture.run(getInstrumentation().getTargetContext());
    }

    public void testB33BookmarkPickerUsesLocalDocumentsOnly() {
        org.lemma.browser.shell.library.B33BookmarkPickerFixture.verify();
    }

    public void testB33WebUploadsKeepSingleAndMultipleFileSelections() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> B33PickerFixture.run(activity, getInstrumentation()));
    }

    public void testB33ClosingSelectedTabRefreshesTheNextTabsActivity() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> B33ClosedTabFixture.run(activity, getInstrumentation(), snapshot));
    }

    public void testB33LegacyOfflineAndSharedGrantsRejectReplacement() {
        B33LegacyGrantFixture.run(getInstrumentation().getTargetContext());
    }

    public void testB33LargeHistoryRemainsPagedAndClearsInSql() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> B33LargeHistoryFixture.run(activity, getInstrumentation()));
    }

    public void testB33OfflinePdfRetryFinishesReadingListSave() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> B33DownloadFixture.retryOfflinePdf(activity, getInstrumentation()));
    }

    public void testB33PublishedPdfRecoveryFinishesReadingListSave() {
        B33PdfRecoveryFixture.recover(getInstrumentation().getTargetContext());
    }

    public void testB33OfflinePdfRoomFailureRemainsRetryable() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> B33PdfRecoveryFixture.failedLink(activity, getInstrumentation()));
    }

    public void testB33ThrottledDownloadPauseAndResume() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.pauseAndResume(activity, getInstrumentation()));
    }

    public void testB33ThrottledDownloadRestartsWithoutAValidator() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.pauseAndResume(activity, getInstrumentation(), false));
    }

    public void testB33NotificationResumeHonorsRedirectRules() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.pauseAndResume(activity, getInstrumentation(), true, true));
    }

    public void testB33DownloadRemainsControllableAfterClearingHistoryWithNotificationsDenied() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.downloadAfterClearingHistory(activity, getInstrumentation()));
    }

    public void testB33OneUsePostAttachmentSavesItsOriginalResponse() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.saveOneUsePostAttachment(activity, getInstrumentation()));
    }

    public void testB33AuthenticatedDownloadRetryKeepsSession() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.retryAfterReadFailure(activity, getInstrumentation(), false));
    }

    public void testB33LiveBlobDownloadRetriesAfterReadFailure() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.retryAfterReadFailure(activity, getInstrumentation(), true));
    }

    public void testB33InlineTextDownloadRetriesAfterReadFailure() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.retryAfterReadFailure(activity, getInstrumentation(), false, true, false));
    }

    public void testB33RedirectedRetryShowsTheSupplyingHost() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33DownloadFixture.retryAfterReadFailure(activity, getInstrumentation(), false, false, true));
    }

    public void testB33LibraryAccessibilityAndLastHourDeletion() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) ->
                B33LibraryFixture.verify(getInstrumentation(), activity));
    }

    public void testB8PrivateTabsNeverReachPersonalHistory() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            long since = System.currentTimeMillis();
            String personal = CATALOGUE + "book.html?personal-history=" + since;
            String privatePage = CATALOGUE + "b7-tools.html?private-history=" + since;
            enterAddress(activity, personal);
            awaitManualTitle(activity, "Sample book record");
            Bf1HistoryFixtures.awaitVisitCount(context, since, personal, 1);
            enterAddress(activity, personal);
            Bf1HistoryFixtures.awaitVisitCount(context, since, personal, 2);
            getInstrumentation().runOnMainSync(() ->
                    org.lemma.browser.shell.PrivateTabsActivity.Companion.open(activity, privatePage));
            try {
                assertTrue("Private fixture did not navigate",
                        tabControl("Mobile fixture load 1", false, 60_000));
            } finally {
                closePrivateFixtureTabs(activity);
            }
            Bf1HistoryFixtures.assertPersonalOnly(context, since, personal, privatePage);
        });
    }

    public void testB9AppLinkAndDownloadWaitForTheOwner() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-links.html");
            awaitManualTitle(activity, "Fixture downloads and app links");

            var mailFilter = new IntentFilter(Intent.ACTION_VIEW);
            mailFilter.addCategory(Intent.CATEGORY_BROWSABLE);
            mailFilter.addDataScheme("mailto");
            Instrumentation.ActivityMonitor mail = getInstrumentation().addMonitor(
                    mailFilter, new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true);
            try {
                clickTabControl("Open fixture mail app link");
                assertTrue(tabControl("Open another app?", false, 10_000));
                assertEquals(0, mail.getHits());
                clickDialogButton("CANCEL");
                assertEquals(0, mail.getHits());
                awaitActivityFocus(activity, "return from the cancelled app link");
                clickTabControl("Open fixture mail app link");
                assertTrue(tabControl("Open another app?", false, 10_000));
                clickDialogButton("OPEN");
                assertEquals(1, mail.getHits());
            } finally {
                getInstrumentation().removeMonitor(mail);
            }
            var previous = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? b9Downloads(context) : List.<Uri>of();
            requestFixtureDownload(activity);
            clickDialogButton("CANCEL");
            assertTrue(tabControl("Download fixture text", false, 10_000));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                assertEquals(previous, b9Downloads(context));
                requestFixtureDownload(activity);
                assertEquals(previous, b9Downloads(context));
                clickDialogButton("SAVE");
                B33DownloadFixture.allowNotificationsIfRequested(activity, getInstrumentation());
                assertB9SavedDownload(context, previous);
            }
        });
    }

    private void requestFixtureDownload(MainActivity activity) {
        // The dialog's button can finish before WindowManager returns focus to the page.
        awaitActivityFocus(activity, "request the download from the foreground page");
        clickTabControl("Download fixture text");
        boolean offered = tabControl("Download file?", false, 10_000);
        assertTrue("Missing download confirmation after link activation. Page title: " + activity.getTitle()
                + ", activity focused: " + activityHasFocus(activity), offered);
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static List<Uri> b9Downloads(Context context) {
        var collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        var id = MediaStore.Downloads._ID;
        var downloads = new ArrayList<Uri>();
        try (var cursor = context.getContentResolver().query(collection, new String[] {id},
                MediaStore.Downloads.DISPLAY_NAME + " LIKE ? AND " + MediaStore.Downloads.RELATIVE_PATH
                        + " = ? AND " + MediaStore.Downloads.IS_PENDING + " = 0",
                new String[] {"lemma-fixture%", Environment.DIRECTORY_DOWNLOADS + "/"}, id)) {
            assertNotNull(cursor);
            while (cursor.moveToNext()) downloads.add(ContentUris.withAppendedId(collection, cursor.getLong(0)));
        }
        return downloads;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static void assertB9SavedDownload(Context context, List<Uri> previous) throws Exception {
        var resolver = context.getContentResolver();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            for (Uri uri : b9Downloads(context)) {
                if (previous.contains(uri)) continue;
                try (var file = resolver.openInputStream(uri)) {
                    assertNotNull(file);
                    assertEquals("Synthetic fixture file\n", new String(file.readAllBytes(), StandardCharsets.UTF_8));
                } finally {
                    resolver.delete(uri, null, null);
                }
                return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("The confirmed response was not saved to Downloads");
    }

    public void testB9HttpAuthUsesAPasswordField() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9/auth");
            assertTrue(tabControl("Sign in to this site", false, 10_000));
            AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
            assertNotNull(root);
            ArrayDeque<AccessibilityNodeInfo> nodes = new ArrayDeque<>();
            nodes.add(root);
            boolean masked = false;
            while (!nodes.isEmpty()) {
                AccessibilityNodeInfo node = nodes.removeFirst();
                if (node.isPassword() && "android.widget.EditText".contentEquals(node.getClassName())) {
                    masked = true;
                    break;
                }
                for (int i = 0; i < node.getChildCount(); i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) nodes.addLast(child);
                }
            }
            assertTrue("The HTTP authentication dialog did not expose a masked field", masked);
            awaitActivityWindowFocus(activity, false, "The HTTP authentication dialog did not gain focus", 10_000);
            clickDialogButton("CANCEL");
            awaitActivityFocus(activity, "dismiss the HTTP authentication dialog");
        });
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.P)
    public void testB9DismissedLocationPromptCanBeRequestedAgain() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var automation = getInstrumentation().getUiAutomation();
            automation.grantRuntimePermission(context.getPackageName(), android.Manifest.permission.ACCESS_COARSE_LOCATION);
            automation.grantRuntimePermission(context.getPackageName(), android.Manifest.permission.ACCESS_FINE_LOCATION);
            enterAddress(activity, CATALOGUE + "b9-permissions.html");
            awaitManualTitle(activity, "Fixture site permissions");

            clickTabControl("Request fixture location");
            assertTrue(tabControl("Site permission", false, 10_000));
            dismissSitePermissionDialog(activity);
            awaitManualTitle(activity, "Fixture location denied");

            clickTabControl("Request fixture location");
            assertTrue("Dismissing the first request persisted a denied permission",
                    tabControl("Site permission", false, 10_000));
            dismissSitePermissionDialog(activity);
        });
    }

    private void dismissSitePermissionDialog(MainActivity activity) {
        awaitActivityWindowFocus(activity, false, "The site permission dialog did not gain window focus", 10_000);
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        awaitActivityFocus(activity, "dismiss the site permission dialog");
    }

    public void testB9DatePickerCommitsLeapDayInBuddhistLocale() throws Exception {
        verifyB9DateInLocale(Locale.forLanguageTag("th-TH-u-ca-buddhist-nu-latn"),
                "Open fixture date picker", "29", "2024-02-29");
    }

    public void testB9DatePickerCommitsIsoDateBeforeTheCalendarCutover() throws Exception {
        verifyB9DateInLocale(Locale.US, "Open fixture date before 1582", "25", "1500-02-25");
    }

    public void testB9BackgroundAudioKeepsThePlayingNotification() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-media.html");
            awaitManualTitle(activity, "Fixture browser media");
            clickTabControl("Play fixture audio");
            awaitManualTitle(activity, "Fixture audio playing");
            awaitB9PlayingNotification(activity, context, true);

            var moved = new AtomicBoolean();
            getInstrumentation().runOnMainSync(() -> moved.set(activity.moveTaskToBack(true)));
            assertTrue("Could not put the browser in the background", moved.get());
            awaitB9PlayingNotification(activity, context, false);
        });
    }

    private void awaitB9PlayingNotification(MainActivity activity, Context context, boolean focused) {
        var notifications = context.getSystemService(NotificationManager.class);
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        do {
            if (activityHasFocus(activity) == focused) {
                for (var posted : notifications.getActiveNotifications()) {
                    var notification = posted.getNotification();
                    if (!"lemma_browser_media".equals(notification.getChannelId())) continue;
                    MediaSession.Token token = notification.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                    if (token == null) continue;
                    var state = new MediaController(context, token).getPlaybackState();
                    if (state != null && state.getState() == PlaybackState.STATE_PLAYING) return;
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("No playing media notification while the browser was " + (focused ? "visible" : "in the background"));
    }

    private void verifyB9DateInLocale(Locale locale, String openLabel, String day, String expected) throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-date.html");
            awaitManualTitle(activity, "Fixture date picker");

            Locale previous = Locale.getDefault();
            getInstrumentation().runOnMainSync(() -> Locale.setDefault(locale));
            try {
                clickTabControl(openLabel);
                assertTrue(tabControl("Choose a date", false, 10_000));
                clickTabControl(day);
                assertTrue("The date picker did not settle on day " + day,
                        tabControl(day, false, 10_000, EditText.class));
                clickTabControl(activity.getString(android.R.string.ok));
                awaitManualTitle(activity, expected);
            } finally {
                getInstrumentation().runOnMainSync(() -> Locale.setDefault(previous));
            }
        });
    }

    public void testB10PersonalGeckoViewUsesAndroidAutofill() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b10-login.html");
            awaitManualTitle(activity, "Fixture autofill sign-in");
            assertTrue(tabControl("Fixture password", false, 10_000));
            Bf1AutofillFixtures.verifyPolicy(activity, getInstrumentation());
        });
    }

    public void testB18AskProvidersScreenshot() throws Exception {
        setActivityIntent(new Intent().putExtra(MainActivityKt.COMPANION_DRAFTS_FIXTURE, true));
        withFreshPersonalTabs((activity, context, snapshot) -> {
            String question = "Orchids & café?";
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.edit(activity, question));
            assertTrue(tabControl("Ask Claude", false, 5_000));
            assertTrue(tabControl("Ask ChatGPT", false, 5_000));
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.snapshot(activity, false));

            assertAskDraftIntent("Ask Claude", "claude.ai", "/new", "q", question);
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.edit(activity, question));
            assertAskDraftIntent("Ask ChatGPT", "chatgpt.com", "/", "prompt", question);
        });
    }

    private void assertAskDraftIntent(String label, String host, String path, String param, String question) {
        var launched = new AtomicReference<Intent>();
        var monitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                launched.set(intent);
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
            }
        };
        getInstrumentation().addMonitor(monitor);
        try {
            clickTabControl(label);
            getInstrumentation().waitForIdleSync();
            Intent intent = launched.get();
            assertNotNull("The provider did not receive the draft", intent);
            assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE));
            var address = intent.getData();
            assertNotNull(address);
            assertEquals("https", address.getScheme());
            assertEquals(host, address.getHost());
            assertEquals(path, address.getPath());
            assertEquals(java.util.Set.of(param), address.getQueryParameterNames());
            assertEquals(question, address.getQueryParameter(param));
        } finally {
            getInstrumentation().removeMonitor(monitor);
        }
    }

    public void testB18AddressQuestionsOpenCompanion() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            String question = "Orchids & café?";
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.edit(activity, question));
            assertTrue(tabControl("Ask", false, 5_000));
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.snapshot(activity, false));
            getInstrumentation().runOnMainSync(() -> B34CompanionFixture.openSuggestion(activity, question));
        });
    }

    public void testB18AttachedAnswerScreenshotPinCopyAndDetach() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var chat = new Bf1AskFixtures.FakeChat();
            getInstrumentation().runOnMainSync(() -> {
                Bf1AskFixtures.attach(activity, chat);
                Bf1AskFixtures.edit(activity, "Which orchid is blue?");
            });
            assertFalse(tabControl("Ask Claude", false, 500));
            clickTabControl("Ask attached chat");
            var event = chat.takeMessage();
            assertEquals("synthetic-watch-session", event.getSessionId());
            assertEquals("owner_message", event.getKind());
            assertEquals("Which orchid is blue?", event.getPayload().getText());

            String title = "Fixture orchid answer " + Long.toString(SystemClock.elapsedRealtime());
            String answer = "Compare the nursery's blue cultivars with your saved notes.";
            chat.answer(new org.lemma.browser.shell.ask.AskSayAnswer(answer, List.of(
                    new org.lemma.browser.shell.ask.AskSource("Fixture nursery", CATALOGUE + "book.html"),
                    new org.lemma.browser.shell.ask.AskSource("Orchid memory", null)), title));
            assertTrue(tabControl(title, false, 10_000));
            assertTrue(tabControl("Fixture nursery", false, 5_000));
            assertTrue(tabControl("Orchid memory", false, 5_000));
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.snapshot(activity, true));
            clickTabControl("Copy");
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.assertClipboard(activity, answer));
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.pinTwice(activity));
            assertTrue(tabControl("Unpin", false, 5_000));
            clickTabControl("Dismiss");
            clickPageMenu("Pinned answers");
            clickTabControl(title);
            assertTrue(tabControl("Unpin", false, 5_000));
            clickTabControl("Unpin");
            assertTrue(tabControl("Pin", false, 5_000));

            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.attach(activity, null));
            assertEquals(1, chat.getClosed().get());
            chat.answer(new org.lemma.browser.shell.ask.AskSayAnswer("Late fixture answer", List.of(), null));
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.assertPanelHidden(activity));
        });
    }

    public void testB18FailedAskKeepsTheOwnersDraft() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var chat = new Bf1AskFixtures.FakeChat();
            chat.getAcceptMessages().set(false);
            String question = "Which orchid is blue?";
            getInstrumentation().runOnMainSync(() -> {
                Bf1AskFixtures.attach(activity, chat);
                Bf1AskFixtures.edit(activity, question);
            });
            assertTrue("The attached Ask action did not finish loading", tabControl("Ask attached chat", false, 5_000));
            getInstrumentation().runOnMainSync(() -> {
                View send = activity.findViewById(org.lemma.browser.shell.R.id.ask_attached);
                assertNotNull(send);
                assertTrue(send.isShown());
                assertTrue("The attached Ask button must accept keyboard focus", send.requestFocusFromTouch());
                Bf1AskFixtures.assertDraft(activity, question);
            });
            clickTabControl("Ask attached chat");
            assertEquals(question, chat.takeMessage().getPayload().getText());
            assertTrue(tabControl("Could not send your question.", false, 5_000));
            getInstrumentation().runOnMainSync(() -> {
                Bf1AskFixtures.assertDraft(activity, question);
                View feedback = activity.findViewById(org.lemma.browser.shell.R.id.omnibox_ask_status);
                assertTrue("A retained draft needs visible, accessible error feedback", feedback.isShown());
            });
        });
    }

    public void testB18AskRetriesTheAnswerSubscription() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            var chat = new Bf1AskFixtures.FakeChat();
            chat.getFailNextSubscription().set(true);
            String question = "Which orchid is blue?";
            getInstrumentation().runOnMainSync(() -> {
                Bf1AskFixtures.attach(activity, chat);
                Bf1AskFixtures.edit(activity, question);
            });
            assertTrue(tabControl("The attached chat is unavailable.", false, 5_000));
            getInstrumentation().runOnMainSync(() -> assertTrue(
                    activity.findViewById(org.lemma.browser.shell.R.id.omnibox_ask_status).isShown()));
            clickTabControl("Ask attached chat");
            assertEquals(question, chat.takeMessage().getPayload().getText());
            String title = "Fixture reply after reconnecting";
            chat.answer(new org.lemma.browser.shell.ask.AskSayAnswer("Fixture answer", List.of(), title));
            assertTrue(tabControl(title, false, 10_000));
        });
    }

    public void testB18AnswerArrivingInFullscreenAppearsAfterExit() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b9-media.html");
            awaitManualTitle(activity, "Fixture browser media");
            assertTrue("The media page did not expose its fullscreen control before Ask opened",
                    tabControl("Open fixture full screen", false, 10_000));
            var chat = new Bf1AskFixtures.FakeChat(true);
            var fullscreen = new AtomicReference<B40MediaSurfaceFixture.FullscreenCheck>();
            getInstrumentation().runOnMainSync(() -> {
                fullscreen.set(new B40MediaSurfaceFixture.FullscreenCheck(activity));
                Bf1AskFixtures.attach(activity, chat);
                Bf1AskFixtures.edit(activity, "Which orchid is blue?");
            });
            clickTabControl("Ask attached chat");
            assertEquals("Which orchid is blue?", chat.takeMessage().getPayload().getText());
            // Receipt alone leaves the omnibox covering the page. Acceptance dismisses it and
            // starts an asynchronous IME transition before the owner can use the Gecko button.
            int overlayId = org.lemma.browser.shell.R.id.omnibox_overlay;
            getInstrumentation().runOnMainSync(() -> assertTrue("Ask must wait for acknowledgement",
                    activity.findViewById(overlayId).isShown()));
            chat.acknowledgeMessage();
            clickFullscreenPageControl(activity, fullscreen.get());
            assertTrue("The page did not enter full screen", tabControl("Exit full screen", false, 10_000));

            String title = "Fixture answer received in full screen";
            chat.answer(new org.lemma.browser.shell.ask.AskSayAnswer("Fixture answer", List.of(), title));
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> Bf1AskFixtures.assertPanelHidden(activity));

            clickTabControl("Exit full screen");
            assertTrue("The reply was lost after full screen", tabControl(title, false, 10_000));
        });
    }

    public void testB7SignInPopupReturnsToRetainedOpener() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            enterAddress(activity, CATALOGUE + "b7-opener.html");
            awaitManualTitle(activity, "Fixture sign-in opener");
            awaitAddress(activity, CATALOGUE + "b7-opener.html");
            List<String> before = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);

            clickTabControl("Open fixture sign-in");
            awaitManualTitle(activity, "Fixture sign-in window");
            assertTrue(tabControl("Close pop-up", false, 5_000));
            awaitAddress(activity, CATALOGUE + "b7-sign-in.html");
            assertEquals(before, Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8));

            clickTabControl("Complete fixture sign-in");
            awaitManualTitle(activity, "Fixture sign-in complete");
            assertTrue("The retained opener did not receive the sign-in result",
                    tabControl("Fixture sign-in received", false, 10_000));
            awaitAddress(activity, CATALOGUE + "b7-opener.html");
            assertFalse(tabControl("Close pop-up", false, 500));

            clickTabControl("Open fixture sign-in");
            awaitManualTitle(activity, "Fixture sign-in window");
            clickTabControl("Close pop-up");
            awaitManualTitle(activity, "Fixture sign-in complete");
            assertEquals(before, Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8));
            Log.i("LemmaB6", "B7 popup=opener_message restored_selection transient_window");
        });
    }

    public void testB7ToolbarActsOnTheSelectedPage() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            assertFalse(tabControl("Personal tab 1", false, 500));
            clickTabControl("1 tab");
            assertTrue(tabControl("Personal tab 1", false, 5_000));
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            assertFalse(tabControl("Personal tab 1", false, 500));

            String tools = CATALOGUE + "b7-tools.html";
            enterAddress(activity, tools);
            awaitManualTitle(activity, "Mobile fixture load 1");
            awaitAddress(activity, tools);
            clickPageMenu("Reload");
            awaitManualTitle(activity, "Mobile fixture load 2");
            clickPageMenu("Desktop site");
            awaitManualTitle(activity, "Desktop fixture load 3");

            var shared = new LinkedBlockingQueue<Intent>();
            var chooser = new Instrumentation.ActivityMonitor() {
                @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                    if (!Intent.ACTION_CHOOSER.equals(intent.getAction())) return null;
                    shared.add(intent);
                    return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
                }
            };
            getInstrumentation().addMonitor(chooser);
            try {
                clickPageMenu("Share…");
                clickTabControl("Share with Android");
                Intent chosen = shared.poll(5, TimeUnit.SECONDS);
                assertNotNull("Share did not launch the Android chooser", chosen);
                Intent send = chosen.getParcelableExtra(Intent.EXTRA_INTENT);
                assertNotNull("Share did not supply a target intent", send);
                assertEquals(Intent.ACTION_SEND, send.getAction());
                assertEquals("text/plain", send.getType());
                assertEquals(tools, send.getStringExtra(Intent.EXTRA_TEXT));
                assertTrue("Share launched more than one Android chooser", shared.isEmpty());
            } finally {
                getInstrumentation().removeMonitor(chooser);
            }

            clickPageMenu("Find in page");
            setFindQuery(activity, "Orchid");
            assertTrue("Gecko did not find the fixture text",
                    tabControl("1 of 2 matches", false, 5_000) || tabControl("Match found", false, 5_000));
            clickTabControl("Next");
            assertTrue("Gecko did not advance to the next match",
                    tabControl("2 of 2 matches", false, 5_000) || tabControl("Match found", false, 5_000));
            setFindQuery(activity, "no such fixture text");
            assertTrue(tabControl("No matches", false, 10_000));
            clickTabControl("Close find");

            clickTabControl("New tab");
            enterAddress(activity, tools);
            awaitManualTitle(activity, "Mobile fixture load 1");
        });
    }

    public void testB7AuthorizedAiTabsAndExplicitIsolatedAttachment() throws Exception {
        withFreshPersonalTabs((activity, context, snapshot) -> {
            assertEquals(-1, lookupPid(context));
            clickTabControl("Allow AI fixture tabs");
            clickTabControl("Attach AI");
            assertEquals("Unsupported selection started lookup", -1, lookupPid(context));
            assertFalse(tabControl("AI controls the isolated tab", false, 500));

            clickTabControl("New AI tab");
            assertTrue(tabControl("Isolated AI tab · read only", false, 40_000));
            assertTrue(tabControl("AI tab 1", false, 5_000));
            assertTrue(tabControl("B6:none", false, 20_000));
            assertTrue("AI tab did not use a separate process", lookupPid(context) > 0);

            enterAddress(activity, COOKIES + "seed-personal");
            awaitManualTitle(activity, "B6:seeded-personal");
            enterAddress(activity, COOKIES + "read");
            awaitManualTitle(activity, "B6:personal");
            awaitAddress(activity, COOKIES + "read");
            List<String> before = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);

            clickTabControl("Attach AI");
            assertTrue(tabControl("AI controls the isolated tab", false, 40_000));
            assertTrue(tabControl("AI tab 2", false, 5_000));
            clickTabControl("Follow fixture link");
            assertTrue("Transferred tab inherited the personal cookie or failed to act",
                    tabControl("B6:control-none", false, 20_000));
            clickTabControl("Take back");
            assertTrue(tabControl("Isolated AI tab · read only", false, 5_000));
            assertFalse(tabControl("Follow fixture link", false, 500));
            clickTabControl("AI tab 1");
            assertTrue(tabControl("B6:none", false, 5_000));
            clickTabControl("AI tab 2");
            assertTrue(tabControl("B6:control-none", false, 5_000));
            clickTabControl("Stop AI");
            awaitLookupExit(context);
            awaitManualTitle(activity, "B6:personal");
            assertEquals(before, Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8));
            Log.i("LemmaB6", "B7 ai=authorized_tabs isolated_transfer visible_controls take_back stop");
        });
    }

    private void withFreshPersonalTabs(PersonalTabsFixture.Check check) throws Exception {
        PersonalTabsFixture.withFreshTabs(getInstrumentation(), this::getActivity, check);
    }

    private MainActivity openFreshPersonalTabs() throws IOException {
        freshPersonalHost = PersonalTabsFixture.openFreshTabs(getInstrumentation(), this::getActivity);
        return freshPersonalHost;
    }

    private void withPageToolsCatalogue(PersonalTabsFixture.Check check) throws Exception {
        PersonalTabsFixture.withPageToolsCatalogue(getInstrumentation(), launchPageToolsHost(), (activity, context, snapshot) -> {
            // Numbered tab controls resolve the current test activity on the UI thread.
            setActivity(activity);
            try {
                check.run(activity, context, snapshot);
            } finally {
                setActivity(null);
            }
        });
    }

    private void enterAddress(MainActivity activity, String location) {
        getInstrumentation().runOnMainSync(() -> {
            personalBrowser(activity).openOmnibox();
            EditText field = activity.findViewById(org.lemma.browser.shell.R.id.browser_address);
            field.setText(location);
            field.onEditorAction(EditorInfo.IME_ACTION_GO);
        });
    }

    private void awaitAddress(MainActivity activity, String expected) {
        AtomicReference<String> actual = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 10_000;
        do {
            getInstrumentation().runOnMainSync(() -> {
                var shell = personalBrowser(activity);
                shell.openOmnibox();
                EditText field = activity.findViewById(org.lemma.browser.shell.R.id.browser_address);
                actual.set(field.getText().toString());
                shell.handleBack();
            });
            if (expected.equals(actual.get())) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals(expected, actual.get());
    }

    private ManualTabView personalBrowser(MainActivity activity) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        return ((CompanionBrowser) content.getChildAt(0)).getBrowser();
    }

    private void clickPageMenu(String item) {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            if (tabControl("Menu", true, 0)) {
                awaitFixtureIdle(getInstrumentation(), "open the menu for " + item);
                B30MenuFixture.clickPageMenuItem(getInstrumentation(), item);
                return;
            }
            // Scrolling a page or a Find match can collapse the toolbar. Its reveal button
            // stays in the accessibility tree until the owner restores the toolbar.
            tabControl("Show browser toolbar", true, 0);
        } while (SystemClock.elapsedRealtime() < deadline);
        Instrumentation instrumentation = getInstrumentation();
        fail("Could not open the toolbar Menu for " + item + " ("
                + fixtureWindowState(instrumentation.getTargetContext(), instrumentation) + ", visible controls="
                + B30MenuFixture.visibleControlLabels(instrumentation) + ")");
    }

    private void setFindQuery(MainActivity activity, String query) {
        getInstrumentation().runOnMainSync(() -> {
            EditText field = activity.findViewById(org.lemma.browser.shell.R.id.find_query);
            field.setText(query);
        });
    }

    private void verifyB7PersonalTray(MainActivity activity, Context context, File snapshot) throws Exception {
        List<String> original = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        String first = tabId(original.get(1));

        clickTabControl("New tab");
        enterAddress(activity, CATALOGUE);
        awaitCatalogueTitle(activity);
        List<String> samePage = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        assertEquals(3, samePage.size());
        String second = tabId(samePage.get(2));
        assertFalse(first.equals(second));
        assertEquals(first + "\t", samePage.get(1));
        assertEquals(second + "\t", samePage.get(2));
        assertEquals(second, selectedTab(samePage));

        clickTabControl("Read the sample book record");
        awaitManualTitle(activity, "Sample book record");
        clickTabControl("Set temporary tab marker");
        assertTrue("The owned page marker was not set", tabControl("Temporary marker set", false, 10_000));
        List<String> navigated = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        assertEquals(second + "\thttp://127.0.0.1:8765/book.html", navigated.get(2));
        clickTabControl("Personal tab 1");
        awaitCatalogueTitle(activity);
        assertEquals(first, selectedTab(Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8)));
        clickTabControl("Personal tab 2");
        awaitManualTitle(activity, "Sample book record");
        assertTrue("Switching back reloaded the document",
                tabControl("Temporary marker set", false, 10_000));

        PersonalTabsFixture.finishAndAwaitDestruction(activity);
        assertTrue("Original host did not finish", activity.isFinishing());
        MainActivity restarted = (MainActivity) getInstrumentation().startActivitySync(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClass(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        setActivity(restarted);
        awaitManualTitle(restarted, "Sample book record");
        List<String> restored = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        assertEquals(second, selectedTab(restored));
        assertEquals(navigated.subList(1, 3), restored.subList(1, 3));
        assertTrue("Restore replayed transient page state",
                tabControl("Temporary marker unset", false, 10_000));

        clickTabControl("Personal tab 1");
        awaitCatalogueTitle(restarted);
        clickTabControl("Close Personal tab 1");
        assertEquals(second, selectedTab(Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8)));
        awaitManualTitle(restarted, "Sample book record");

        clickTabControl("New tab");
        clickTabControl("Close Personal tab 2");
        assertEquals(second, selectedTab(Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8)));
        awaitManualTitle(restarted, "Sample book record");

        clickTabControl("New tab");
        String remaining = selectedTab(Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8));
        clickTabControl("Close Personal tab 1");
        List<String> afterBackgroundClose = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        assertEquals(2, afterBackgroundClose.size());
        assertEquals(remaining, selectedTab(afterBackgroundClose));

        clickTabControl("Close Personal tab 1");
        awaitCatalogueTitle(restarted);
        List<String> lastClosed = Files.readAllLines(snapshot.toPath(), StandardCharsets.UTF_8);
        assertEquals(2, lastClosed.size());
        assertFalse(remaining.equals(selectedTab(lastClosed)));
        assertEquals(selectedTab(lastClosed) + "\t", lastClosed.get(1));
        Log.i("LemmaB6", "B7 manual_personal=same_url_distinct_ids document_retained committed_restore"
                + " right_left_close background_close last_reset");
        Log.i("LemmaB6", "B7 installed_sample_apk_sha256=" + installedApkDigest(context));
    }

    private static String installedApkDigest(Context context) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream apk = Files.newInputStream(new File(context.getApplicationInfo().sourceDir).toPath())) {
            byte[] chunk = new byte[64 * 1024];
            for (int size; (size = apk.read(chunk)) != -1; ) digest.update(chunk, 0, size);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value & 0xF0) >>> 4, 16));
            hex.append(Character.forDigit(value & 0x0F, 16));
        }
        return hex.toString();
    }

    private static File personalTabSnapshot(Context context) {
        return PersonalTabsFixture.snapshot(context);
    }

    private static String tabId(String row) {
        return row.split("\t", -1)[0];
    }

    private static String selectedTab(List<String> snapshot) {
        return snapshot.get(0).split("\t", -1)[2];
    }

    private void awaitManualTitle(MainActivity activity, String expected) {
        AtomicReference<String> actual = new AtomicReference<>();
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        do {
            getInstrumentation().runOnMainSync(() -> actual.set(activity.getTitle().toString()));
            if (expected.equals(actual.get())) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertEquals(expected, actual.get());
    }

    private void clickTabControl(String label) {
        // Open the full switcher through the visible toolbar before selecting a tray control.
        boolean inTray = label.equals("New tab") || label.equals("Private tabs")
                || label.matches("(?:Close )?Personal tab [0-9]+");
        if (inTray && !tabControl(label, false, 100)) openTabTray();
        assertTrue("Could not select fixture control " + label, tabControl(label, true, 15_000));
        awaitFixtureIdle(getInstrumentation(), "select " + label);
        if (label.startsWith("Close Personal tab ")) {
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            awaitFixtureIdle(getInstrumentation(), "return after " + label);
        }
    }

    static void awaitFixtureIdle(Instrumentation instrumentation, String stage) {
        var idle = new CountDownLatch(1);
        instrumentation.waitForIdle(idle::countDown);
        try {
            if (idle.await(15, TimeUnit.SECONDS)) return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting to " + stage, interrupted);
        }
        var blocked = new AssertionError("Android's UI did not become idle after " + stage);
        var mainThread = new Throwable("Main thread at the idle deadline");
        mainThread.setStackTrace(Looper.getMainLooper().getThread().getStackTrace());
        blocked.addSuppressed(mainThread);
        throw blocked;
    }

    private void openTabTray() {
        openTabTray("from the browser toolbar");
    }

    private void openTabTray(String stage) {
        if (actOnBrowserWindowView(org.lemma.browser.shell.R.id.omnibox_close, 100,
                node -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK))) {
            getInstrumentation().waitForIdleSync();
        }
        assertTrue("Could not open the tab tray " + stage, actOnBrowserWindowView(
                org.lemma.browser.shell.R.id.browser_tabs, 15_000,
                node -> node.performAction(AccessibilityNodeInfo.ACTION_CLICK)));
        getInstrumentation().waitForIdleSync();
    }

    private void enterActiveAddress(String address) {
        var instrumentation = getInstrumentation();
        var arguments = new android.os.Bundle();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, address);
        assertTrue("The private omnibox did not accept the fixture address",
                actOnBrowserWindowView(org.lemma.browser.shell.R.id.browser_address, 15_000, field -> {
                    if (!field.isEditable() || !field.performAction(
                            AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) return false;
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !field.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) {
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
                    }
                    instrumentation.waitForIdleSync();
                    return true;
                }));
    }

    private boolean actOnBrowserWindowView(int id, long timeoutMs,
            java.util.function.Predicate<AccessibilityNodeInfo> action) {
        String viewId = getInstrumentation().getTargetContext().getResources().getResourceName(id);
        return actOnBrowserWindow(timeoutMs, root -> {
            var nodes = root.findAccessibilityNodeInfosByViewId(viewId);
            try {
                for (var node : nodes) {
                    if (node.isVisibleToUser() && action.test(node)) return true;
                }
                return false;
            } finally {
                nodes.forEach(AccessibilityNodeInfo::recycle);
            }
        });
    }

    private boolean actOnBrowserWindow(long timeoutMs, java.util.function.Predicate<AccessibilityNodeInfo> action) {
        // The Private window is in a different process and the IME may be the active window.
        var instrumentation = getInstrumentation();
        var automation = instrumentation.getUiAutomation();
        var context = instrumentation.getTargetContext();
        var info = automation.getServiceInfo();
        int savedFlags = info.flags;
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        try {
            do {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache();
                for (var window : automation.getWindows()) {
                    try {
                        if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                        var root = window.getRoot();
                        if (root == null) continue;
                        try {
                            if (!context.getPackageName().equals(String.valueOf(root.getPackageName()))) continue;
                            if (action.test(root)) return true;
                        } finally {
                            root.recycle();
                        }
                    } finally {
                        window.recycle();
                    }
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < deadline);
            return false;
        } finally {
            info.flags = savedFlags;
            automation.setServiceInfo(info);
        }
    }

    private void clickFullscreenPageControl(MainActivity activity, B40MediaSurfaceFixture.FullscreenCheck fullscreen) {
        var runner = getInstrumentation();
        var automation = runner.getUiAutomation();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        Rect target = null;
        String waitingFor = "active owner window";
        do {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache();
            var root = automation.getRootInActiveWindow();
            if (root != null) {
                try {
                    if (isOwnedFixtureWindow(root, activity)) {
                        int window = root.getWindowId();
                        var page = new AtomicReference<Rect>();
                        runner.runOnMainSync(() -> page.set(fullscreen.visiblePageBounds(window)));
                        waitingFor = page.get() == null ? "mounted page, dismissed omnibox and hidden IME" : "rendered button";
                        if (page.get() != null) target = pageButtonBounds(root, "Open fixture full screen", false, page.get());
                    }
                } finally {
                    root.recycle();
                }
            }
            if (target != null) break;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertNotNull("Could not activate the fullscreen control in the owner window after Ask dismissed the omnibox and IME. Waiting for "
                + waitingFor, target);
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            var event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, target.exactCenterX(), target.exactCenterY(), 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                runner.sendPointerSync(event);
            } finally {
                event.recycle();
            }
        }
        runner.waitForIdleSync();
    }

    private static Rect pageButtonBounds(AccessibilityNodeInfo node, String label, boolean clickable, Rect page) {
        if (node.isVisibleToUser() && node.isEnabled() && (node.isClickable() ||
                node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))) {
            clickable = true;
        }
        if (clickable && node.isVisibleToUser() && (label.equals(String.valueOf(node.getText()))
                || label.equals(String.valueOf(node.getContentDescription())))) {
            var bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (bounds.intersect(page)) return bounds;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child == null) continue;
            try {
                Rect bounds = pageButtonBounds(child, label, clickable, page);
                if (bounds != null) return bounds;
            }
            finally { child.recycle(); }
        }
        return null;
    }

    private void clickDialogButton(String displayedLabel) {
        // The sample's Material dialog buttons expose their all-caps display text to accessibility.
        assertTrue("Could not select dialog button " + displayedLabel,
                tabControl(displayedLabel, true, 15_000, Button.class));
        getInstrumentation().waitForIdleSync();
    }

    private boolean tabControl(String label, boolean click, long timeoutMs) {
        return tabControl(label, click, timeoutMs, null);
    }

    private boolean tabControl(String label, boolean click, long timeoutMs, Class<?> controlType) {
        if (label.matches("(?:Close )?Personal tab [0-9]+")) {
            return numberedTabControl(label, click, timeoutMs);
        }
        return PersonalTabsFixture.findControl(getInstrumentation(), label, click, timeoutMs, controlType);
    }

    private boolean numberedTabControl(String label, boolean click, long timeoutMs) {
        int ordinal = Integer.parseInt(label.substring(label.lastIndexOf(' ') + 1));
        int control = label.startsWith("Close ")
                ? org.lemma.browser.shell.R.id.tab_switcher_close_tab
                : org.lemma.browser.shell.R.id.tab_switcher_tab;
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AtomicReference<Boolean> found = new AtomicReference<>(false);
            getInstrumentation().runOnMainSync(() -> {
                if (!getActivity().hasWindowFocus()) return;
                try {
                    List<String> rows = Files.readAllLines(personalTabSnapshot(getActivity()).toPath(), StandardCharsets.UTF_8);
                    if (rows.size() <= ordinal) return;
                    String id = tabId(rows.get(ordinal));
                    View target = findTabView(getActivity().getWindow().getDecorView(), control, id);
                    found.set(target != null && target.isShown() && (!click || target.performClick()));
                } catch (java.io.IOException unavailable) {
                    // Wait for the same committed B7 snapshot the surrounding fixture asserts.
                }
            });
            if (found.get()) return true;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    private static View findTabView(View root, int control, String id) {
        if (root.getId() == control && id.equals(root.getTag())) return root;
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup parent = (android.view.ViewGroup) root;
            for (int index = 0; index < parent.getChildCount(); index++) {
                View found = findTabView(parent.getChildAt(index), control, id);
                if (found != null) return found;
            }
        }
        return null;
    }

    public void testB6PersonalUsesPinnedRecommendedTrackingDefaults() throws Exception {
        MainActivity activity = openFreshPersonalTabs();
        awaitCatalogueTitle(activity);
        CountDownLatch read = new CountDownLatch(1);
        AtomicReference<String> mismatch = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> PersonalTrackingFixture.checkConfiguredPreferences(detail -> {
            mismatch.set(detail);
            read.countDown();
            return Unit.INSTANCE;
        }));
        assertTrue("Timed out reading the personal Gecko policy", read.await(60, TimeUnit.SECONDS));
        assertNull(mismatch.get());

        var profiles = new ProfileManager(activity);
        PageOpener<BrowserPage> personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        closeOnMain(openAndExpect(personal, "social", "social-allowed"));
        assertEquals("Reading personal settings started AI lookup", -1, lookupPid(activity));
        Log.i("LemmaB6", "personal_recommended=effective_native_prefs social_cookies_classified social_script_allowed");
    }

    public void testB6ContextsKeepSeparateCookies() throws Exception {
        MainActivity activity = getActivity();
        ProfileManager profiles = new ProfileManager(activity, () -> true);
        PageOpener<BrowserPage> personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        var alpha = lookupOpener(profiles, "ai:alpha");
        var beta = lookupOpener(profiles, "ai:beta");
        var unused = lookupOpener(profiles, "ai:unused");

        // Keep the seed sessions alive while reading other jars, including Gecko's private jars.
        ArrayDeque<AutoCloseable> seeds = new ArrayDeque<>();
        long coldMs = 0;
        long warmMs = 0;
        long beforeKiB = 0;
        long personalWithKiB = 0;
        int lookupWithKiB = 0;
        int firstLookupPid = -1;
        String packageBefore = "unavailable";
        String packageWith = "unavailable";
        try {
            seeds.push(openAndExpect(personal, "seed-personal", "seeded-personal"));
            assertEquals("Lookup started before a request", -1, lookupPid(activity));
            beforeKiB = Debug.getPss();
            packageBefore = packagePss(activity);
            long start = SystemClock.elapsedRealtime();
            // The selected page URL crosses into a fresh AI tab. The seeded personal cookie stays put.
            seeds.push(openAndExpect(alpha, "read", "none"));
            coldMs = SystemClock.elapsedRealtime() - start;
            firstLookupPid = lookupPid(activity);
            assertTrue("Lookup did not get a separate PID", firstLookupPid > 0 && firstLookupPid != Process.myPid());
            start = SystemClock.elapsedRealtime();
            verifyCookie(alpha, "none");
            warmMs = SystemClock.elapsedRealtime() - start;
            personalWithKiB = Debug.getPss();
            lookupWithKiB = lookupPss(activity, firstLookupPid);
            packageWith = packagePss(activity);
            seeds.push(openAndExpect(alpha, "seed-alpha", "seeded-alpha"));
            seeds.push(openAndExpect(beta, "seed-beta", "seeded-beta"));

            verifyCookie(personal, "personal");
            verifyCookie(alpha, "alpha");
            verifyCookie(beta, "beta");
            verifyCookie(unused, "none");
            seeds.push(openAndExpect(personal, "social", "social-allowed"));
            closeOnMain(openUrlAndExpect(alpha, "http://localhost:8765/b6/social", "social-allowed"));
            closeOnMain(openAndExpect(alpha, "social", "social-blocked-by-gecko"));
            Log.i("LemmaB6", "tracking=personal_standard_allowed strict_first_party_allowed"
                    + " strict_third_party_BLOCKED_SOCIALTRACKING_CONTENT");
        } finally {
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            while (!seeds.isEmpty()) closeOnMain(seeds.pop());
            awaitLookupExit(activity);
        }
        verifyCookie(personal, "personal");
        long afterKiB = Debug.getPss();
        String packageAfter = packagePss(activity);
        File lookupStore = new File(activity.getNoBackupFilesDir(), "lemma-b6-lookup");
        assertTrue("Gecko did not populate the dedicated profile",
                new File(lookupStore, "prefs.js").isFile() || new File(lookupStore, "compatibility.ini").isFile());
        ProfileManager restarted = new ProfileManager(activity, () -> true);
        try {
            AutoCloseable fresh = openAndExpect(lookupOpener(restarted, "ai:alpha"), "read", "none");
            try {
                assertTrue("Expected a new lookup parent after Stop",
                        lookupPid(activity) > 0 && lookupPid(activity) != firstLookupPid);
                verifyCookie(personal, "personal");
            } finally {
                closeOnMain(fresh);
            }
        } finally {
            getInstrumentation().runOnMainSync(restarted::stopLookupPrototype);
            awaitLookupExit(activity);
        }
        Log.i("LemmaB6", "sdk=" + Build.VERSION.SDK_INT + " abi=" + Build.SUPPORTED_ABIS[0] + " build=debug"
                + " cold_first_title_ms=" + coldMs + " warm_first_title_ms=" + warmMs
                + " personal_only_pss_kib=" + beforeKiB
                + " personal_with_lookup_pss_kib=" + personalWithKiB
                + " lookup_parent_pss_kib=" + lookupWithKiB + " personal_after_stop_pss_kib=" + afterKiB
                + " package_before=" + packageBefore + " package_with=" + packageWith
                + " package_after=" + packageAfter);
    }

    public void testForegroundPrivateEntryUsesSeparateStrictRuntime() throws Exception {
        MainActivity activity = openFreshPersonalTabs();
        awaitCatalogueTitle(activity);
        ProfileManager profiles = new ProfileManager(activity, () -> true);
        PageOpener<BrowserPage> personal = (url, onTitle) ->
                show(activity, profiles.openPersonal(activity, url, onTitle));
        var lookup = lookupOpener(profiles, "ai:private-check");
        var originalContent = new AtomicReference<View>();
        var wrongProcess = new AtomicReference<IllegalStateException>();
        var legacyWrongProcess = new AtomicReference<IllegalStateException>();
        int privatePidBeforeRefusal = appProcessPid(activity, ":lemma_private");
        getInstrumentation().runOnMainSync(() -> {
            ViewGroup content = activity.findViewById(android.R.id.content);
            originalContent.set(content.getChildAt(0));
            try {
                profiles.openPrivate(activity, COOKIES + "read", title -> Unit.INSTANCE).close();
            } catch (IllegalStateException expected) {
                wrongProcess.set(expected);
            }
            try {
                new BrowserPage(activity, COOKIES + "read", title -> Unit.INSTANCE).close();
            } catch (IllegalStateException expected) {
                legacyWrongProcess.set(expected);
            }
        });
        assertNotNull("The personal process admitted a private page", wrongProcess.get());
        assertNotNull("The legacy constructor admitted a private page in the personal process", legacyWrongProcess.get());
        assertEquals(privatePidBeforeRefusal, appProcessPid(activity, ":lemma_private"));

        AutoCloseable aiSeed = null;
        boolean privateVisible = false;
        try {
            closeOnMain(openAndExpect(personal, "seed-personal", "seeded-personal"));
            aiSeed = openAndExpect(lookup, "seed-alpha", "seeded-alpha");
            getInstrumentation().runOnMainSync(() -> activity.setContentView(originalContent.get()));

            clickPrivateEntry(activity, originalContent.get());
            privateVisible = true;
            assertTrue("Private fixture did not open with a clean jar", fixtureView("B6:none", false, 75_000));
            int privatePid = appProcessPid(activity, ":lemma_private");
            int aiPid = lookupPid(activity);
            assertTrue("Private, personal and lookup runtimes must have distinct parents",
                    privatePid > 0 && aiPid > 0 && privatePid != Process.myPid() && privatePid != aiPid);

            clickPrivateFixture("Seed private cookie", "B6:seeded-private");
            clickPrivateFixture("Read private cookie", "B6:private");
            clickPrivateFixture("Check first-party script", "B6:social-allowed");
            clickPrivateFixture("Check third-party script", "B6:private-social-blocked-by-gecko");
            verifyCookie(lookup, "alpha");

            assertTrue("Private fixture could not close", fixtureView("Close private fixture", true, 10_000));
            privateVisible = false;
            clickPrivateEntry(activity, originalContent.get());
            privateVisible = true;
            assertTrue("Closing the last private page retained its cookie",
                    fixtureView("B6:none", false, 30_000));
            assertTrue("Reopened private fixture could not close", fixtureView("Close private fixture", true, 10_000));
            privateVisible = false;
            verifyCookie(personal, "personal");
            closeOnMain(openAndExpect(personal, "social", "social-allowed"));
            assertTrue("Missing the separate private Gecko profile", new File(activity.getNoBackupFilesDir(),
                    "lemma-b6-foreground-private/compatibility.ini").isFile()
                    || new File(activity.getNoBackupFilesDir(), "lemma-b6-foreground-private/prefs.js").isFile());
            Log.i("LemmaB6", "foreground_private=separate_parent first_party_allowed third_party_gecko_block"
                    + " cookie_jars_separate private_reopen_clean personal_standard_allowed");
        } finally {
            if (privateVisible) fixtureView("Close private fixture", true, 5_000);
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            if (aiSeed != null) closeOnMain(aiSeed);
            awaitLookupExit(activity);
        }

        // Reuse the verified foreground-private host process after the B6 cold-entry assertions.
        getInstrumentation().runOnMainSync(() -> activity.setContentView(originalContent.get()));
        verifyB7PrivateTray(activity);
    }

    private void verifyB7PrivateTray(MainActivity activity) throws Exception {
        File snapshot = personalTabSnapshot(activity);
        String before = new String(Files.readAllBytes(snapshot.toPath()), StandardCharsets.UTF_8);
        try {
            verifyB7PrivateTrayControls(snapshot, before);
        } finally {
            if (!activityHasFocus(activity)) {
                closePrivateFixtureTabs(activity);
            }
        }
    }

    private void verifyB7PrivateTrayControls(File snapshot, String before) throws Exception {
        enableSwitcherViewIds();
        clickTabControl("Private tabs");
        awaitPrivateCards(1);
        assertFalse("Personal tray appeared inside private host", tabControl("Personal tab 1", false, 500));
        clickActiveSwitcherView("tab_switcher_add", 0);
        enterActiveAddress(CATALOGUE);
        assertTrue("Private new tab did not render", tabControl("Lemma browser fixture", false, 15_000));
        openTabTray();
        awaitPrivateCards(2);
        clickActiveSwitcherView("tab_switcher_tab", 1);
        clickTabControl("Read the sample book record");
        assertTrue("Private book did not render", tabControl("Sample book record", false, 15_000));
        verifySecurePrivateChromeDialog(org.lemma.browser.shell.R.id.browser_back,
                AccessibilityNodeInfo.ACTION_LONG_CLICK, org.lemma.browser.shell.R.string.browser_back_history);
        verifySecurePrivateChromeDialog(org.lemma.browser.shell.R.id.browser_site_chip,
                AccessibilityNodeInfo.ACTION_CLICK, org.lemma.browser.shell.R.string.browser_site_info_title);
        openTabTray();
        clickActiveSwitcherView("tab_switcher_tab", 0);
        assertTrue("Private switch did not reattach the catalogue", tabControl("Lemma browser fixture", false, 15_000));
        assertTrue("Private tray did not report two tabs before close", tabControl("2 tabs", false, 15_000));
        openTabTray();
        clickActiveSwitcherView("tab_switcher_close_tab", 1);
        // The private activity renders in a different process from the instrumentation runner.
        awaitPrivateCards(1);
        clickActiveSwitcherView("tab_switcher_close_tab", 0);
        assertTrue("Last Private close must offer Undo before ending its host", tabControl("Undo", false, 2_000));
        assertTrue("Last private close did not return to personal after Undo expired",
                tabControl("Personal tab 1", false, 15_000));

        clickTabControl("Private tabs");
        awaitPrivateCards(1);
        clickTabControl("Personal tabs");
        assertTrue("Personal segment did not return to personal", tabControl("Personal tab 1", false, 15_000));
        clickTabControl("Private tabs");
        awaitPrivateCards(1);
        closePrivateFixtureTabs(getActivity());
        assertEquals("Private activity mutated the personal snapshot", before,
                new String(Files.readAllBytes(snapshot.toPath()), StandardCharsets.UTF_8));
        Log.i("LemmaB6", "B7 manual_private=separate_tray switch close_last_undo ephemeral_reopen personal_snapshot_unchanged");
    }

    private void verifySecurePrivateChromeDialog(int control, int action, int title) throws Exception {
        String browserWindow = focusedWindow();
        assertTrue("Private chrome did not open its dialog", actOnBrowserWindowView(control, 15_000,
                node -> node.performAction(action)));
        try {
            String label = getInstrumentation().getTargetContext().getString(title);
            assertTrue("The Private dialog title was missing", tabControl(label, false, 15_000));
            long deadline = SystemClock.elapsedRealtime() + 5_000;
            do {
                String dialog = focusedWindow();
                if (!browserWindow.equals(dialog)) {
                    String flags = windowFlags(dialog);
                    if (flags != null) {
                        assertTrue("Private dialog permits screen capture: " + label,
                                List.of(flags.split("\\s+")).contains("SECURE"));
                        return;
                    }
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < deadline);
            fail("Could not find the focused Private dialog for " + label);
        } finally {
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            getInstrumentation().waitForIdleSync();
        }
    }

    private String focusedWindow() throws IOException {
        String dump = windowDump("displays");
        String prefix = "mCurrentFocus=";
        int focus = dump.indexOf(prefix + "Window{");
        assertTrue("No focused window in the device fixture", focus >= 0);
        int start = focus + prefix.length();
        int end = dump.indexOf('}', start);
        assertTrue("The focused window record was incomplete", end > start);
        return dump.substring(start, end + 1);
    }

    private String windowFlags(String focusedWindow) throws IOException {
        boolean focused = false;
        for (String line : windowDump("windows").split("\n")) {
            String detail = line.trim();
            if (detail.startsWith("Window #")) {
                if (focused) return null;
                focused = detail.endsWith(" " + focusedWindow + ":");
            } else if (focused && detail.startsWith("fl=")) {
                return detail.substring(3);
            }
        }
        return null;
    }

    private String windowDump(String view) throws IOException {
        return windowDump(getInstrumentation(), view);
    }

    private static String windowDump(Instrumentation instrumentation, String view) throws IOException {
        try (var reader = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.getUiAutomation().executeShellCommand("dumpsys -t 4 window " + view)),
                StandardCharsets.UTF_8))) {
            var dump = new StringBuilder();
            for (String line; (line = reader.readLine()) != null;) dump.append(line).append('\n');
            return dump.toString();
        }
    }

    private void enableSwitcherViewIds() {
        var service = getInstrumentation().getUiAutomation().getServiceInfo();
        service.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        getInstrumentation().getUiAutomation().setServiceInfo(service);
    }

    private void closePrivateFixtureTabs(MainActivity personal) {
        enableSwitcherViewIds();
        AtomicReference<Boolean> focused = new AtomicReference<>(false);
        getInstrumentation().runOnMainSync(() -> focused.set(personal.hasWindowFocus()));
        if (focused.get()) {
            getInstrumentation().runOnMainSync(() ->
                    org.lemma.browser.shell.PrivateTabsActivity.Companion.openSwitcher(personal, CATALOGUE));
            awaitPrivateSwitcher();
        }
        if (activeSwitcherViews("tab_switcher_private").isEmpty()) openTabTray("during Private fixture cleanup");
        awaitPrivateSwitcher();
        clickActiveSwitcherView("tab_switcher_overflow", 0);
        clickTabControl("Close all tabs");
        awaitActivityFocus(personal, "Private fixture ends after its final Undo window");
    }

    private void awaitPrivateSwitcher() {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            List<AccessibilityNodeInfo> controls = activeSwitcherViews("tab_switcher_private");
            if (controls.size() == 1 && controls.get(0).isSelected()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Private fixture did not expose its selected switcher segment");
    }

    private void awaitPrivateCards(int expected) {
        var automation = getInstrumentation().getUiAutomation();
        int visibleTabs = -1;
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            // The count and row updates can reach UiAutomation's cache at different times.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) automation.clearCache();
            List<AccessibilityNodeInfo> privateSegment = activeSwitcherViews("tab_switcher_private");
            visibleTabs = activeSwitcherViews("tab_switcher_tab").size();
            if (privateSegment.size() == 1 && privateSegment.get(0).isSelected() && visibleTabs == expected) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Expected " + expected + " Private cards in the active switcher, found " + visibleTabs);
    }

    private void clickActiveSwitcherView(String id, int index) {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            List<AccessibilityNodeInfo> nodes = activeSwitcherViews(id);
            if (nodes.size() > index && nodes.get(index).performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                getInstrumentation().waitForIdleSync();
                return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Could not click active switcher control " + id + " at " + index);
    }

    private List<AccessibilityNodeInfo> activeSwitcherViews(String id) {
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
        if (root == null) return found;
        ArrayDeque<AccessibilityNodeInfo> queue = new ArrayDeque<>();
        queue.add(root);
        for (int visited = 0; visited < 512 && !queue.isEmpty(); visited++) {
            AccessibilityNodeInfo node = queue.removeFirst();
            String resource = node.getViewIdResourceName();
            if (node.isVisibleToUser() && resource != null && resource.endsWith("/" + id)) found.add(node);
            for (int index = 0; index < node.getChildCount(); index++) {
                AccessibilityNodeInfo child = node.getChild(index);
                if (child != null) queue.addLast(child);
            }
        }
        return found;
    }

    public void testStrictPrivateEntryConfirmsTheDedicatedRenderedHost() throws Exception {
        MainActivity activity = openFreshPersonalTabs();
        awaitCatalogueTitle(activity);
        awaitActivityFocus(activity, "Strict entry initial focus");
        var component = new ComponentName(activity.getPackageName(),
                "org.lemma.browser.core.StrictPrivateHostActivity");
        var info = activity.getPackageManager().getActivityInfo(component, 0);
        assertTrue(info.enabled);
        assertFalse(info.exported);
        assertEquals(activity.getPackageName() + ":lemma_private", info.processName);

        var results = new LinkedBlockingQueue<StrictPrivateResult>();
        var onMain = new AtomicBoolean();
        var pending = new AtomicReference<StrictPrivateRequest>();
        try (AutoCloseable cleanup = () -> cleanupStrictPrivateFixture(activity, pending)) {
            getInstrumentation().runOnMainSync(() -> pending.set(StrictPrivateEntry.openPrivate(activity, result -> {
                onMain.set(Looper.myLooper() == Looper.getMainLooper());
                results.add(result);
                return Unit.INSTANCE;
            })));
            assertEquals("Strict entry confirmation", StrictPrivateResult.OPENED_STRICT,
                    results.poll(35, TimeUnit.SECONDS));
            assertTrue("Strict entry confirmation callback ran outside the main thread", onMain.get());
            assertTrue("The installed private host was not rendered",
                    fixtureView(STRICT_PRIVATE_TITLE, false, 10_000));
            int privatePid = appProcessPid(activity, ":lemma_private");
            assertTrue("Expected a distinct private parent", privatePid > 0 && privatePid != Process.myPid());
            tapStrictPrivateClose(activity);
            awaitActivityFocus(activity, "Strict entry return focus after Close");
            awaitCatalogueTitle(activity);
            releaseStrictPrivateRequest(pending);
            assertNull("Closing the host delivered a second result", results.poll(250, TimeUnit.MILLISECONDS));
        }
        Log.i("LemmaB6", "strict_entry_dedicated_host=passed");
    }

    public void testStrictPrivateEntryRefusesOffMainAndCancelsOnce() throws Exception {
        MainActivity activity = openFreshPersonalTabs();
        awaitCatalogueTitle(activity);
        awaitActivityFocus(activity, "Refusal/cancellation initial focus");
        int before = appProcessPid(activity, ":lemma_private");
        var results = new LinkedBlockingQueue<StrictPrivateResult>();
        var onMain = new AtomicBoolean();
        Function1<StrictPrivateResult, Unit> callback = result -> {
            onMain.set(Looper.myLooper() == Looper.getMainLooper());
            results.add(result);
            return Unit.INSTANCE;
        };
        var pending = new AtomicReference<StrictPrivateRequest>();
        try (AutoCloseable cleanup = () -> cleanupStrictPrivateFixture(activity, pending)) {
            pending.set(StrictPrivateEntry.openPrivate(activity, callback));
            releaseStrictPrivateRequest(pending);
            assertEquals("Off-main refusal result", StrictPrivateResult.WRONG_THREAD,
                    results.poll(5, TimeUnit.SECONDS));
            assertTrue("Off-main refusal callback ran outside the main thread", onMain.get());
            assertEquals("Off-main refusal changed the private process", before,
                    appProcessPid(activity, ":lemma_private"));

            getInstrumentation().runOnMainSync(() -> {
                var request = StrictPrivateEntry.openPrivate(activity, callback);
                pending.set(request);
                request.close();
                request.close();
            });
            assertEquals("Cancellation result", StrictPrivateResult.CANCELLED, results.poll(10, TimeUnit.SECONDS));
            assertTrue("Cancellation callback ran outside the main thread", onMain.get());
            assertFalse("A cancelled request rendered a private page",
                    fixtureView(STRICT_PRIVATE_TITLE, false, 1_000));
            awaitActivityFocus(activity, "Cancellation return focus");
            assertNull("The cancelled request delivered another result", results.poll());
        }
        Log.i("LemmaB6", "strict_entry_refusal_and_cancellation=passed");
    }

    public void testStrictPrivateOriginDestroyCancelsPendingRequest() throws Exception {
        MainActivity activity = getActivity();
        awaitActivityFocus(activity, "Origin destruction initial focus");
        var results = new LinkedBlockingQueue<StrictPrivateResult>();
        var onMain = new AtomicBoolean();
        var pending = new AtomicReference<StrictPrivateRequest>();
        try (AutoCloseable release = () -> releaseStrictPrivateRequest(pending)) {
            getInstrumentation().runOnMainSync(() -> {
                pending.set(StrictPrivateLifecycleFixture.pendingRequest(activity, result -> {
                    onMain.set(Looper.myLooper() == Looper.getMainLooper());
                    results.add(result);
                    return Unit.INSTANCE;
                }));
                activity.finish();
            });
            assertEquals("Origin destruction cancellation result", StrictPrivateResult.CANCELLED,
                    results.poll(10, TimeUnit.SECONDS));
            assertTrue("The origin callback ran outside the main thread", onMain.get());
            assertNotNull("The origin destruction fixture did not create a request", pending.get());
            releaseStrictPrivateRequest(pending);
            getInstrumentation().waitForIdleSync();
            assertNull("Origin destruction and close delivered separate results", results.poll());
        }
        Log.i("LemmaB6", "strict_entry_origin_destruction=passed");
    }

    private void tapStrictPrivateClose(MainActivity activity) {
        var automation = getInstrumentation().getUiAutomation();
        var service = automation.getServiceInfo();
        service.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(service);
        String closeId = activity.getResources().getResourceName(
                org.lemma.browser.core.R.id.lemma_strict_private_close_button);
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        do {
            var root = automation.getRootInActiveWindow();
            if (isOwnedFixtureWindow(root, activity)) {
                var buttons = root.findAccessibilityNodeInfosByViewId(closeId).stream()
                        .filter(node -> node.isVisibleToUser() && node.isEnabled() && node.isClickable()
                                && Button.class.getName().equals(String.valueOf(node.getClassName())))
                        .toArray(AccessibilityNodeInfo[]::new);
                if (buttons.length == 1) {
                    var bounds = new Rect();
                    buttons[0].getBoundsInScreen(bounds);
                    var window = new Rect();
                    root.getBoundsInScreen(window);
                    assertTrue("Strict entry Close button has no usable on-screen bounds", bounds.intersect(window));
                    long now = SystemClock.uptimeMillis();
                    var down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, bounds.centerX(), bounds.centerY(), 0);
                    var up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, bounds.centerX(), bounds.centerY(), 0);
                    down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    try {
                        assertTrue("Strict entry Close touch-down was rejected", automation.injectInputEvent(down, false));
                        assertTrue("Strict entry Close touch-up was rejected", automation.injectInputEvent(up, false));
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                    return;
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Strict entry Close control missing or ambiguous: expected one visible, enabled Close button");
    }

    private static boolean isOwnedFixtureWindow(AccessibilityNodeInfo root, MainActivity activity) {
        return root != null && activity.getPackageName().equals(String.valueOf(root.getPackageName()));
    }

    private static void releaseStrictPrivateRequest(AtomicReference<StrictPrivateRequest> pending) {
        var request = pending.getAndSet(null);
        if (request != null) request.close();
    }

    private void cleanupStrictPrivateFixture(MainActivity activity, AtomicReference<StrictPrivateRequest> pending)
            throws Exception {
        // Recovery runs even if releasing the request fails. Back cannot satisfy the Close assertions.
        try (AutoCloseable recoverWindow = () -> recoverStrictPrivateWindow(activity)) {
            releaseStrictPrivateRequest(pending);
        }
    }

    private void recoverStrictPrivateWindow(MainActivity activity) {
        if (activityHasFocus(activity)) return;
        var automation = getInstrumentation().getUiAutomation();
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        do {
            if (activityHasFocus(activity)) return;
            var root = automation.getRootInActiveWindow();
            if (isOwnedFixtureWindow(root, activity)
                    && root.findAccessibilityNodeInfosByText(STRICT_PRIVATE_TITLE).stream()
                            .anyMatch(node -> node.isVisibleToUser()
                                    && STRICT_PRIVATE_TITLE.equals(String.valueOf(node.getText())))) {
                assertTrue("Strict fixture cleanup Back down was rejected",
                        automation.injectInputEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK), false));
                assertTrue("Strict fixture cleanup Back up was rejected",
                        automation.injectInputEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK), false));
                awaitActivityFocus(activity, "Strict fixture cleanup", 5_000);
                return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Strict fixture cleanup could not restore the catalogue window");
    }

    private boolean activityHasFocus(Activity activity) {
        var focused = new AtomicBoolean();
        getInstrumentation().runOnMainSync(() -> focused.set(activity.hasWindowFocus()));
        return focused.get();
    }

    static String fixtureWindowState(Context context, Instrumentation instrumentation) {
        return fixtureWindowState(context, instrumentation, ignored -> {});
    }

    static String fixtureWindowState(Context context, Instrumentation instrumentation,
            java.util.function.Consumer<String> partial) {
        var power = context.getSystemService(PowerManager.class);
        var keyguard = context.getSystemService(KeyguardManager.class);
        String display = "interactive=" + power.isInteractive();
        partial.accept(display);
        display += ", keyguardLocked=" + keyguard.isKeyguardLocked();
        partial.accept(display + ", activeWindow=pending");
        var root = instrumentation.getUiAutomation().getRootInActiveWindow();
        String active = root == null ? "none" : root.getPackageName() + "/" + root.getClassName();
        return display + ", activeWindow=" + active;
    }

    private void awaitActivityFocus(Activity activity, String stage) {
        awaitActivityFocus(activity, stage, 15_000);
    }

    private void awaitActivityFocus(Activity activity, String stage, long timeoutMs) {
        awaitActivityWindowFocus(activity, true, stage + " did not reach the foreground catalogue window", timeoutMs);
    }

    private void awaitActivityWindowFocus(Activity activity, boolean expected, String failure, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            if (activityHasFocus(activity) == expected) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(failure + " (" + fixtureWindowState(activity, getInstrumentation()) + ")");
    }

    private void clickPrivateFixture(String label, String expected) {
        assertTrue("Missing fixture control: " + label, fixtureView(label, true, 10_000));
        assertTrue("Missing fixture result: " + expected, fixtureView(expected, false, 30_000));
    }

    private void clickPrivateEntry(MainActivity activity, View browser) {
        var clicked = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            getInstrumentation().runOnMainSync(() -> {
                ViewGroup content = activity.findViewById(android.R.id.content);
                if (!activity.hasWindowFocus() || browser.getParent() != content || !browser.isAttachedToWindow()) return;
                var matches = new ArrayList<View>();
                String label = activity.getString(R.string.open_private_fixture);
                browser.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                for (View view : matches) {
                    if (view instanceof Button button && label.contentEquals(button.getText()) && button.isEnabled()
                            && button.isShown() && button.getGlobalVisibleRect(new Rect())) {
                        assertTrue("The restored private-entry button rejected the click", button.performClick());
                        clicked.set(true);
                        return;
                    }
                }
            });
            if (clicked.get()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("The focused Personal window did not show its restored private-entry button");
    }

    private boolean fixtureView(String text, boolean click, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        do {
            AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(text)) {
                    if (!node.isVisibleToUser() || !text.equals(String.valueOf(node.getText()))) continue;
                    if (click) {
                        if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                    } else if ("android.widget.TextView".equals(String.valueOf(node.getClassName()))) {
                        return true;
                    }
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    public void testB6LookupRejectsOtherProfiles() throws Throwable {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context, () -> true);
        runTestOnUiThread(() -> {
            for (String id : new String[]{"personal", "private", "ai:", "AI:alpha", "ai:../alpha", " ai:alpha"}) {
                try {
                    profiles.getLookupSessions().open(id, COOKIES + "read", result -> {}, title -> Unit.INSTANCE);
                    fail("Lookup accepted profile " + id);
                } catch (IllegalArgumentException expected) {
                    assertEquals("Expected an ai: profile ID", expected.getMessage());
                }
            }
        });
        assertEquals(-1, lookupPid(context));
    }

    public void testB6DisabledLookupDoesNotBind() {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context);
        AtomicReference<Exception> denied = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            try {
                profiles.getLookupSessions().open(
                        "ai:alpha", COOKIES + "read", result -> {}, title -> Unit.INSTANCE).close();
            } catch (IllegalStateException expected) {
                denied.set(expected);
            }
        });
        assertNotNull("Default-off gate allowed a lookup", denied.get());
        assertEquals("Lookup prototype is unavailable", denied.get().getMessage());
        assertEquals(-1, lookupPid(context));
    }

    public void testB6ControlAttachmentTakeBackAndStop() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        AtomicBoolean foregroundAndGuard = new AtomicBoolean(true);
        AtomicBoolean selectionConsent = new AtomicBoolean(false);
        ProfileManager profiles = new ProfileManager(context, foregroundAndGuard::get);
        LinkedBlockingQueue<String> titles = new LinkedBlockingQueue<>();
        AtomicReference<LookupPrototypeSession> selected = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> control = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> selected.set(lookupOpener(profiles, "ai:selected").open(
                COOKIES + "seed-alpha", title -> {
                    titles.add(title);
                    return Unit.INSTANCE;
                })));
        LookupPrototypeSession session = selected.get();
        LookupPrototypeSession sibling = null;
        try {
            assertEquals("B6:seeded-alpha", titles.poll(75, TimeUnit.SECONDS));
            sibling = openAndExpect(lookupOpener(profiles, "ai:sibling"), "read", "none");
            LookupPrototypeSession other = sibling;
            getInstrumentation().runOnMainSync(() -> control.set(
                    session.attachSyntheticControl(selectionConsent::get)));
            assertNull("An opened AI tab granted implicit control", control.get());
            selectionConsent.set(true);
            getInstrumentation().runOnMainSync(() -> control.set(
                    session.attachSyntheticControl(selectionConsent::get)));
            LookupPrototypeControl granted = control.get();
            assertNotNull(granted);
            AtomicReference<LookupPrototypeControl> competing = new AtomicReference<>();
            getInstrumentation().runOnMainSync(() -> competing.set(other.attachSyntheticControl(() -> true)));
            assertNull("An attachment already selected a different AI tab", competing.get());
            AtomicBoolean accepted = new AtomicBoolean(false);
            getInstrumentation().runOnMainSync(() -> accepted.set(granted.followSyntheticTarget()));
            assertTrue("Explicit attachment could not send the fixture action", accepted.get());
            assertEquals("B6:control-alpha", titles.poll(30, TimeUnit.SECONDS));

            closeOnMain(granted);
            getInstrumentation().runOnMainSync(() -> accepted.set(granted.followSyntheticTarget()));
            assertFalse("Take back left an active control handle", accepted.get());
            assertTrue("Take back should leave the selected tab alive", lookupPid(context) > 0);

            getInstrumentation().runOnMainSync(() -> control.set(session.attachSyntheticControl(selectionConsent::get)));
            assertNotNull("Could not attach to the selected AI tab again", control.get());
            foregroundAndGuard.set(false);
            getInstrumentation().runOnMainSync(() -> accepted.set(control.get().followSyntheticTarget()));
            assertFalse("Revoked foreground/guard permit still allowed control", accepted.get());
            awaitLookupExit(context);
            foregroundAndGuard.set(true);
            AtomicReference<Exception> reopen = new AtomicReference<>();
            getInstrumentation().runOnMainSync(() -> {
                try {
                    profiles.getLookupSessions().open(
                            "ai:new", COOKIES + "read", result -> {}, title -> Unit.INSTANCE).close();
                } catch (IllegalStateException expected) {
                    reopen.set(expected);
                }
            });
            assertNotNull("A revoked factory must require a new host grant", reopen.get());
            assertEquals(-1, lookupPid(context));
        } finally {
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            if (sibling != null) closeOnMain(sibling);
            closeOnMain(session);
            awaitLookupExit(context);
        }
    }

    public void testB6OpenRejectsAtCapacityAndReusesSlot() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        ProfileManager profiles = new ProfileManager(context, () -> true);
        ArrayDeque<LookupPrototypeSession> tabs = new ArrayDeque<>();
        LinkedBlockingQueue<LookupPrototypeOpenResult> results = new LinkedBlockingQueue<>();
        LinkedBlockingQueue<String> titles = new LinkedBlockingQueue<>();
        AtomicReference<LookupPrototypeControl> premature = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> afterRejection = new AtomicReference<>();
        AtomicReference<LookupPrototypeControl> recovered = new AtomicReference<>();
        AtomicReference<LookupPrototypeSession> candidate = new AtomicReference<>();
        AtomicBoolean followed = new AtomicBoolean();
        try {
            for (int i = 0; i < 6; i++) {
                tabs.push(openAndExpect(lookupOpener(profiles, "ai:slot-" + i), "read", "none"));
            }
            int openPid = lookupPid(context);
            assertTrue("The lookup process did not start", openPid > 0);
            getInstrumentation().runOnMainSync(() -> {
                LookupPrototypeSession pending = profiles.getLookupSessions().open(
                        "ai:recovery", COOKIES + "read", results::add, title -> {
                            titles.add(title);
                            return Unit.INSTANCE;
                        });
                candidate.set(pending);
                premature.set(pending.attachSyntheticControl(() -> true));
            });
            assertNull("A pending open granted control", premature.get());
            assertEquals(LookupPrototypeOpenResult.AT_CAPACITY, results.poll(35, TimeUnit.SECONDS));
            LookupPrototypeSession rejected = candidate.get();
            getInstrumentation().runOnMainSync(() -> afterRejection.set(rejected.attachSyntheticControl(() -> true)));
            assertNull("A rejected tab granted control", afterRejection.get());

            closeOnMain(tabs.pop());
            getInstrumentation().runOnMainSync(() -> candidate.set(profiles.getLookupSessions().open(
                    "ai:recovery", COOKIES + "read", results::add, title -> {
                        titles.add(title);
                        return Unit.INSTANCE;
                    })));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(35, TimeUnit.SECONDS));
            assertEquals("B6:none", titles.poll(30, TimeUnit.SECONDS));
            assertEquals("Recovery should reuse the running lookup process", openPid, lookupPid(context));
            getInstrumentation().runOnMainSync(() -> {
                LookupPrototypeControl control = candidate.get().attachSyntheticControl(() -> true);
                recovered.set(control);
                if (control != null) followed.set(control.followSyntheticTarget());
            });
            assertNotNull("The confirmed tab could not be attached", recovered.get());
            assertTrue("The confirmed tab did not accept the fixture action", followed.get());
            assertEquals("B6:control-none", titles.poll(30, TimeUnit.SECONDS));
            getInstrumentation().runOnMainSync(() -> profiles.getLookupSessions().open(
                    "ai:cancelled", COOKIES + "read", results::add, title -> {
                        titles.add(title);
                        return Unit.INSTANCE;
                    }).close());
            assertEquals(LookupPrototypeOpenResult.CANCELLED, results.poll(5, TimeUnit.SECONDS));
        } finally {
            // Stop before explicitly closing the remaining handles. A leaked rejection binding would keep the PID alive.
            getInstrumentation().runOnMainSync(profiles::stopLookupPrototype);
            awaitLookupExit(context);
        }
        assertTrue("A tab delivered a duplicate terminal result", results.isEmpty());
        assertTrue("An unexpected fixture title was delivered", titles.isEmpty());
        Log.i("LemmaB6", "open_capacity=6 rejected=AT_CAPACITY recovered=OPENED same_process=true cancelled=CANCELLED");
    }

    public void testB6LookupServiceRecreationKeepsProcessRetired() throws Throwable {
        var fixture = new LookupPrototypeLifecycleFixture(getInstrumentation().getTargetContext());
        runTestOnUiThread(() -> assertFalse("The recreated lookup service accepted a bind during process shutdown",
                fixture.acceptsBindingAfterServiceRecreation()));
    }

    public void testB6LookupServiceRetiresAfterBootstrapShutdownFailure() throws Throwable {
        var fixture = new LookupPrototypeLifecycleFixture(getInstrumentation().getTargetContext());
        runTestOnUiThread(() -> assertFalse("The retired lookup process accepted a bind after Gecko failed to shut down",
                fixture.acceptsBindingAfterBootstrapShutdownFailure()));
    }

    public void testB6GeckoLifecycleRetiresTabAndReusesSlot() throws Exception {
        var fixture = new LookupPrototypeLifecycleFixture(getInstrumentation().getTargetContext());
        var profiles = new ProfileManager(fixture, () -> true);
        var results = new LinkedBlockingQueue<LookupPrototypeOpenResult>();
        var bindingCount = new AtomicReference<Integer>();
        try {
            var pending = openLifecycleFixture(profiles, "ai:pending", results);
            getInstrumentation().runOnMainSync(() -> {
                fixture.reportKill("ai:pending");
                fixture.reportCrash("ai:pending");
                fixture.reportPageStart("ai:pending");
            });
            assertEquals(LookupPrototypeOpenResult.UNAVAILABLE, results.poll(5, TimeUnit.SECONDS));
            var attachment = new AtomicReference<LookupPrototypeControl>();
            getInstrumentation().runOnMainSync(() -> {
                attachment.set(pending.attachSyntheticControl(() -> true));
                bindingCount.set(fixture.bindingCount());
            });
            assertNull("A retired pending tab granted control", attachment.get());
            assertEquals(0, bindingCount.get().intValue());
            assertTrue("Pending retirement delivered more than one terminal result", results.isEmpty());

            var selected = openLifecycleFixture(profiles, "ai:selected", results);
            getInstrumentation().runOnMainSync(() -> fixture.reportPageStart("ai:selected"));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            for (int i = 0; i < 5; i++) {
                String profile = "ai:held-" + i;
                openLifecycleFixture(profiles, profile, results);
                getInstrumentation().runOnMainSync(() -> fixture.reportPageStart(profile));
                assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            }
            openLifecycleFixture(profiles, "ai:overflow", results);
            assertEquals(LookupPrototypeOpenResult.AT_CAPACITY, results.poll(5, TimeUnit.SECONDS));

            getInstrumentation().runOnMainSync(() -> attachment.set(selected.attachSyntheticControl(() -> true)));
            var oldControl = attachment.get();
            assertNotNull(oldControl);
            getInstrumentation().runOnMainSync(() -> {
                fixture.reportCrash("ai:selected");
                fixture.reportKill("ai:selected");
            });
            getInstrumentation().waitForIdleSync();
            var oldFollow = new AtomicBoolean(true);
            getInstrumentation().runOnMainSync(() -> {
                oldFollow.set(oldControl.followSyntheticTarget());
                attachment.set(selected.attachSyntheticControl(() -> true));
                bindingCount.set(fixture.bindingCount());
            });
            assertFalse("A retired tab's attachment could still follow", oldFollow.get());
            assertNull("A retired confirmed tab granted control again", attachment.get());
            assertEquals(5, bindingCount.get().intValue());
            assertTrue("Confirmed retirement delivered a second open result", results.isEmpty());

            var replacement = openLifecycleFixture(profiles, "ai:replacement", results);
            getInstrumentation().runOnMainSync(() -> fixture.reportPageStart("ai:replacement"));
            assertEquals(LookupPrototypeOpenResult.OPENED, results.poll(5, TimeUnit.SECONDS));
            getInstrumentation().runOnMainSync(() -> attachment.set(replacement.attachSyntheticControl(() -> true)));
            assertNotNull("The replacement could not take the freed attachment and slot", attachment.get());
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                profiles.stopLookupPrototype();
                bindingCount.set(fixture.bindingCount());
            });
        }
        assertEquals(0, bindingCount.get().intValue());
        assertTrue("Stop delivered another open result", results.isEmpty());
        Log.i("LemmaB6", "lifecycle_callbacks=pending_kill confirmed_crash duplicate_ignored slot_reused");
    }

    private LookupPrototypeSession openLifecycleFixture(ProfileManager profiles, String profile,
            LinkedBlockingQueue<LookupPrototypeOpenResult> results) {
        var session = new AtomicReference<LookupPrototypeSession>();
        getInstrumentation().runOnMainSync(() -> session.set(profiles.getLookupSessions().open(
                profile, COOKIES + "read", results::add, title -> Unit.INSTANCE)));
        getInstrumentation().waitForIdleSync();
        return session.get();
    }

    private static int lookupPid(Context context) {
        return appProcessPid(context, ":lemma_lookup");
    }

    private static int appProcessPid(Context context, String suffix) {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        var processes = manager.getRunningAppProcesses();
        if (processes != null) {
            for (ActivityManager.RunningAppProcessInfo process : processes) {
                if ((context.getPackageName() + suffix).equals(process.processName)) return process.pid;
            }
        }
        return -1;
    }

    private String packagePss(Context context) {
        Pattern heading = Pattern.compile("^\\*\\* MEMINFO in pid \\d+ \\[([^\\]]+)\\]");
        Pattern total = Pattern.compile("TOTAL PSS:\\s*(\\d+)");
        String packageName = context.getPackageName();
        long kib = 0;
        int measured = 0;
        boolean ownProcess = false;
        try (BufferedReader input = new BufferedReader(new InputStreamReader(
                new ParcelFileDescriptor.AutoCloseInputStream(getInstrumentation().getUiAutomation()
                        .executeShellCommand("dumpsys -t 4 meminfo " + packageName)), StandardCharsets.UTF_8))) {
            for (int i = 0; i < 2000; i++) {
                String line = input.readLine();
                if (line == null) break;
                Matcher process = heading.matcher(line);
                if (process.find()) {
                    String name = process.group(1);
                    ownProcess = name.equals(packageName) || name.startsWith(packageName + ":");
                }
                Matcher pss = total.matcher(line);
                if (ownProcess && pss.find()) {
                    kib += Long.parseLong(pss.group(1));
                    measured++;
                    ownProcess = false;
                }
            }
        } catch (Exception unavailable) {
            return "unavailable";
        }
        return measured == 0 ? "unavailable" : kib + "KiB/" + measured + "processes";
    }

    private static int lookupPss(Context context, int pid) {
        try {
            var info = context.getSystemService(ActivityManager.class).getProcessMemoryInfo(new int[]{pid});
            return info.length == 0 ? -1 : info[0].getTotalPss();
        } catch (SecurityException unavailable) {
            return -1;
        }
    }

    private static void awaitLookupExit(Context context) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        while (lookupPid(context) != -1 && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100);
        }
        assertEquals("Lookup process survived Stop", -1, lookupPid(context));
    }

    private interface PageOpener<T extends AutoCloseable> {
        T open(String url, Function1<String, Unit> onTitle);
    }

    private static PageOpener<LookupPrototypeSession> lookupOpener(ProfileManager profiles, String profile) {
        return (url, onTitle) -> profiles.getLookupSessions().open(profile, url, result -> {
            if (result != LookupPrototypeOpenResult.OPENED) onTitle.invoke("B6:open-" + result);
        }, onTitle);
    }

    private static BrowserPage show(MainActivity activity, BrowserPage page) {
        activity.setContentView(page.getView());
        return page;
    }

    private void verifyCookie(PageOpener<?> opener, String expected) throws Exception {
        closeOnMain(openAndExpect(opener, "read", expected));
    }

    private <T extends AutoCloseable> T openAndExpect(PageOpener<T> opener, String path, String expected)
            throws Exception {
        return openUrlAndExpect(opener, COOKIES + path, expected);
    }

    private <T extends AutoCloseable> T openUrlAndExpect(PageOpener<T> opener, String url, String expected)
            throws Exception {
        AtomicReference<T> page = new AtomicReference<>();
        AtomicReference<String> title = new AtomicReference<>();
        CountDownLatch received = new CountDownLatch(1);
        getInstrumentation().runOnMainSync(() -> page.set(opener.open(url, value -> {
            if (value.startsWith("B6:") && title.compareAndSet(null, value)) received.countDown();
            return Unit.INSTANCE;
        })));
        boolean matches = false;
        try {
            assertTrue("Timed out loading " + url, received.await(75, TimeUnit.SECONDS));
            assertEquals("B6:" + expected, title.get());
            matches = true;
            return page.get();
        } finally {
            if (!matches) closeOnMain(page.get());
        }
    }

    private void closeOnMain(AutoCloseable page) {
        getInstrumentation().runOnMainSync(() -> {
            try {
                page.close();
            } catch (Exception failure) {
                throw new AssertionError("Could not close the fixture session", failure);
            }
        });
    }
}

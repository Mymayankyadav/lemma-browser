// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import android.app.Instrumentation;
import java.util.function.Consumer;
import org.lemma.browser.shell.omnibox.BrowserChromePreferences;

/** Device entry points for the live site controls and Browser settings. */
@SuppressWarnings("deprecation")
public final class B32FixtureTest extends GuardedBrowserFixtureTest {
    public void testLineKeepsOutThreeTrackersAndChangesOnlyThatSite() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean oldLine = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            withFreshTabs(B32BrowserFixture::verifyKeptOut);
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(oldLine);
                preferences.setV12Look(oldLook);
            });
        }
    }

    public void testLinePermissionActivitySurvivesDeferredWindowAttachment() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyDeferredPermissionActivity);
    }

    public void testLineTakeBackStopsCameraAndPreservesDenials() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean oldLine = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            withFreshTabs(B32BrowserFixture::verifyTakeBack);
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(oldLine);
                preferences.setV12Look(oldLook);
            });
        }
    }

    public void testLineCameraLifetimeAcrossOriginAndReturn() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean oldLine = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            withFreshTabs(B32BrowserFixture::verifyPageCameraLifetime);
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(oldLine);
                preferences.setV12Look(oldLook);
            });
        }
    }

    public void testLinePageMessages() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean oldLine = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            withFreshTabs(B32BrowserFixture::verifyPageMessages);
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(oldLine);
                preferences.setV12Look(oldLook);
            });
        }
    }

    public void testLineWebsiteNotices() throws Exception {
        var instrumentation = getInstrumentation();
        var preferences = new BrowserChromePreferences(instrumentation.getTargetContext());
        boolean oldLook = preferences.getV12Look();
        instrumentation.runOnMainSync(() -> preferences.setV12Look(true));
        boolean oldLine = preferences.getLineLook();
        try {
            instrumentation.runOnMainSync(() -> preferences.setLineLook(true));
            withFreshTabs(B32BrowserFixture::verifyWebsiteNotices);
        } finally {
            instrumentation.runOnMainSync(() -> {
                preferences.setLineLook(oldLine);
                preferences.setV12Look(oldLook);
            });
        }
    }

    public void testB32CameraSettingDeniesLiveFixture() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyCamera);
    }

    public void testB32DetachedShellDoesNotApproveLocation() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyDetachedShellDoesNotApproveLocation);
    }

    public void testB32MicrophoneOffStopsExistingCapture() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyMicrophone);
    }

    public void testB32AutomaticDnsStartsAfterOffAndRestartsOnUndo() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAutomaticDns);
    }

    public void testB32AutoplayChangesReloadWithConfirmationAndUndo() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAutoplayReload);
    }

    public void testB32AutoplayFromNativeHomeConfirmsBeforeReloadingBackgroundTabs() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAutoplayFromNativeHome);
    }

    public void testB32SoundAskPromptsForShortTabMutedAudio() throws Exception {
        withFreshTabs(B32BrowserFixture::verifySoundAsk);
    }

    public void testB32ClearDataRemovesOnlyTheSelectedHostCookie() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyClearData);
    }

    public void testB32ClipboardAttributesOnKeepsAskAndHonoursOff() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyClipboard);
    }

    public void testB32HttpsExceptionsReconcileEngineUrlsAndUndo() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyHttpsExceptions);
    }

    public void testB32ResetIncludesJavascriptAndStorageExceptions() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyResetPermissions);
    }

    public void testB32SettingsRegisterPageToolsForTheSelectedDocument() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyPageToolSettings);
    }

    public void testB32ReadingLanguagesWorkWithoutTranslations() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyReadingLanguages);
    }

    public void testB32CaptionsApplyToAnExistingWebVttTrack() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyCaptions);
    }

    public void testB32PdfOpensInAndroidAfterOwnerConfirmation() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAndroidPdfViewer);
    }

    public void testB32AddressBarTopMovesThePill() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAddressBar);
    }

    public void testB32TabSwitcherSettingsSharesTheLiveAddressBarPreference() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyAddressBarFromTabSwitcherSettings);
    }

    public void testB32NewPersonalTabUsesTheSavedHomepage() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyHomepage);
    }

    public void testB32AskWhereToSaveOpensTheAndroidDocumentPicker() throws Exception {
        withFreshTabs(B32BrowserFixture::verifyDownloadPicker);
    }

    public void testB32BrowserControlsRemainAccessibleAtLargeText() throws Exception {
        try (var fontScale = B32BrowserFixture.useLargeText(getInstrumentation())) {
            withFreshTabs(B32BrowserFixture::verifyLargeText);
        }
    }

    private void withFreshTabs(Consumer<B32BrowserFixture> test) throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        PersonalTabsFixture.withFreshTabs(instrumentation, this::getActivity,
                (activity, context, snapshot) -> test.accept(new B32BrowserFixture(activity, instrumentation)));
    }
}

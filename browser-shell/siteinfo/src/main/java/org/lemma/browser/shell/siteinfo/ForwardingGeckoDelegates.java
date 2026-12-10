// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell.siteinfo;

import org.mozilla.geckoview.*;
import org.mozilla.geckoview.GeckoSession.*;

/**
 * Preserve the pinned engine's Java default callbacks when adding site policy.
 * Kotlin interface delegation does not forward Java defaults. Concrete methods
 * here keep existing popup, history, prompt, selection and media owners intact.
 */
public final class ForwardingGeckoDelegates {
    private ForwardingGeckoDelegates() {}
    public static class Navigation implements NavigationDelegate {
        private final NavigationDelegate delegate;

        public Navigation(NavigationDelegate delegate) { this.delegate = delegate; }

        @Override public void onLocationChange(GeckoSession argument0, String argument1, java.util.List<PermissionDelegate.ContentPermission> argument2, Boolean argument3) {
            if (delegate != null) delegate.onLocationChange(argument0, argument1, argument2, argument3);
        }

        @Override public void onCanGoBack(GeckoSession argument0, boolean argument1) {
            if (delegate != null) delegate.onCanGoBack(argument0, argument1);
        }

        @Override public void onCanGoForward(GeckoSession argument0, boolean argument1) {
            if (delegate != null) delegate.onCanGoForward(argument0, argument1);
        }

        @Override public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession argument0, NavigationDelegate.LoadRequest argument1) {
            return delegate == null ? null : delegate.onLoadRequest(argument0, argument1);
        }

        @Override public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession argument0, NavigationDelegate.LoadRequest argument1) {
            return delegate == null ? null : delegate.onSubframeLoadRequest(argument0, argument1);
        }

        @Override public GeckoResult<GeckoSession> onNewSession(GeckoSession argument0, String argument1) {
            return delegate == null ? null : delegate.onNewSession(argument0, argument1);
        }

        @Override public GeckoResult<String> onLoadError(GeckoSession argument0, String argument1, WebRequestError argument2) {
            return delegate == null ? null : delegate.onLoadError(argument0, argument1, argument2);
        }
    }

    public static class Progress implements ProgressDelegate {
        private final ProgressDelegate delegate;

        public Progress(ProgressDelegate delegate) { this.delegate = delegate; }

        @Override public void onPageStart(GeckoSession argument0, String argument1) {
            if (delegate != null) delegate.onPageStart(argument0, argument1);
        }

        @Override public void onPageStop(GeckoSession argument0, boolean argument1) {
            if (delegate != null) delegate.onPageStop(argument0, argument1);
        }

        @Override public void onProgressChange(GeckoSession argument0, int argument1) {
            if (delegate != null) delegate.onProgressChange(argument0, argument1);
        }

        @Override public void onSecurityChange(GeckoSession argument0, ProgressDelegate.SecurityInformation argument1) {
            if (delegate != null) delegate.onSecurityChange(argument0, argument1);
        }

        @Override public void onSessionStateChange(GeckoSession argument0, SessionState argument1) {
            if (delegate != null) delegate.onSessionStateChange(argument0, argument1);
        }
    }

    public static class Prompts implements PromptDelegate {
        private PromptDelegate delegate;

        public Prompts(PromptDelegate delegate) { this.delegate = delegate; }

        void setDelegate(PromptDelegate delegate) { this.delegate = delegate; }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onAlertPrompt(GeckoSession argument0, PromptDelegate.AlertPrompt argument1) {
            return delegate == null ? null : delegate.onAlertPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onBeforeUnloadPrompt(GeckoSession argument0, PromptDelegate.BeforeUnloadPrompt argument1) {
            return delegate == null ? null : delegate.onBeforeUnloadPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onRepostConfirmPrompt(GeckoSession argument0, PromptDelegate.RepostConfirmPrompt argument1) {
            return delegate == null ? null : delegate.onRepostConfirmPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onButtonPrompt(GeckoSession argument0, PromptDelegate.ButtonPrompt argument1) {
            return delegate == null ? null : delegate.onButtonPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onFolderUploadPrompt(GeckoSession argument0, PromptDelegate.FolderUploadPrompt argument1) {
            return delegate == null ? null : delegate.onFolderUploadPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onTextPrompt(GeckoSession argument0, PromptDelegate.TextPrompt argument1) {
            return delegate == null ? null : delegate.onTextPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onAuthPrompt(GeckoSession argument0, PromptDelegate.AuthPrompt argument1) {
            return delegate == null ? null : delegate.onAuthPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onChoicePrompt(GeckoSession argument0, PromptDelegate.ChoicePrompt argument1) {
            return delegate == null ? null : delegate.onChoicePrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onColorPrompt(GeckoSession argument0, PromptDelegate.ColorPrompt argument1) {
            return delegate == null ? null : delegate.onColorPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onDateTimePrompt(GeckoSession argument0, PromptDelegate.DateTimePrompt argument1) {
            return delegate == null ? null : delegate.onDateTimePrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onFilePrompt(GeckoSession argument0, PromptDelegate.FilePrompt argument1) {
            return delegate == null ? null : delegate.onFilePrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onPopupPrompt(GeckoSession argument0, PromptDelegate.PopupPrompt argument1) {
            return delegate == null ? null : delegate.onPopupPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onRedirectPrompt(GeckoSession argument0, PromptDelegate.RedirectPrompt argument1) {
            return delegate == null ? null : delegate.onRedirectPrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onSharePrompt(GeckoSession argument0, PromptDelegate.SharePrompt argument1) {
            return delegate == null ? null : delegate.onSharePrompt(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onLoginSave(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.LoginSaveOption> argument1) {
            return delegate == null ? null : delegate.onLoginSave(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onAddressSave(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.AddressSaveOption> argument1) {
            return delegate == null ? null : delegate.onAddressSave(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onRequestCertificate(GeckoSession argument0, PromptDelegate.CertificateRequest argument1) {
            return delegate == null ? null : delegate.onRequestCertificate(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onCreditCardSave(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSaveOption> argument1) {
            return delegate == null ? null : delegate.onCreditCardSave(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onLoginSelect(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.LoginSelectOption> argument1) {
            return delegate == null ? null : delegate.onLoginSelect(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onSelectIdentityCredentialProvider(GeckoSession argument0, PromptDelegate.IdentityCredential.ProviderSelectorPrompt argument1) {
            return delegate == null ? null : delegate.onSelectIdentityCredentialProvider(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onSelectIdentityCredentialAccount(GeckoSession argument0, PromptDelegate.IdentityCredential.AccountSelectorPrompt argument1) {
            return delegate == null ? null : delegate.onSelectIdentityCredentialAccount(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onShowPrivacyPolicyIdentityCredential(GeckoSession argument0, PromptDelegate.IdentityCredential.PrivacyPolicyPrompt argument1) {
            return delegate == null ? null : delegate.onShowPrivacyPolicyIdentityCredential(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onCreditCardSelect(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.CreditCardSelectOption> argument1) {
            return delegate == null ? null : delegate.onCreditCardSelect(argument0, argument1);
        }

        @Override public GeckoResult<PromptDelegate.PromptResponse> onAddressSelect(GeckoSession argument0, PromptDelegate.AutocompleteRequest<Autocomplete.AddressSelectOption> argument1) {
            return delegate == null ? null : delegate.onAddressSelect(argument0, argument1);
        }
    }

    public static class Selection implements SelectionActionDelegate {
        private final SelectionActionDelegate delegate;

        public Selection(SelectionActionDelegate delegate) { this.delegate = delegate; }

        @Override public void onShowActionRequest(GeckoSession argument0, SelectionActionDelegate.Selection argument1) {
            if (delegate != null) delegate.onShowActionRequest(argument0, argument1);
        }

        @Override public void onHideAction(GeckoSession argument0, int argument1) {
            if (delegate != null) delegate.onHideAction(argument0, argument1);
        }

        @Override public GeckoResult<AllowOrDeny> onShowClipboardPermissionRequest(GeckoSession argument0, SelectionActionDelegate.ClipboardPermission argument1) {
            return delegate == null ? null : delegate.onShowClipboardPermissionRequest(argument0, argument1);
        }

        @Override public void onDismissClipboardPermissionRequest(GeckoSession argument0) {
            if (delegate != null) delegate.onDismissClipboardPermissionRequest(argument0);
        }
    }

    public static class Media implements MediaSession.Delegate {
        private final MediaSession.Delegate delegate;

        public Media(MediaSession.Delegate delegate) { this.delegate = delegate; }

        @Override public void onActivated(GeckoSession argument0, MediaSession argument1) {
            if (delegate != null) delegate.onActivated(argument0, argument1);
        }

        @Override public void onDeactivated(GeckoSession argument0, MediaSession argument1) {
            if (delegate != null) delegate.onDeactivated(argument0, argument1);
        }

        @Override public void onMetadata(GeckoSession argument0, MediaSession argument1, MediaSession.Metadata argument2) {
            if (delegate != null) delegate.onMetadata(argument0, argument1, argument2);
        }

        @Override public void onFeatures(GeckoSession argument0, MediaSession argument1, long argument2) {
            if (delegate != null) delegate.onFeatures(argument0, argument1, argument2);
        }

        @Override public void onPlay(GeckoSession argument0, MediaSession argument1) {
            if (delegate != null) delegate.onPlay(argument0, argument1);
        }

        @Override public void onPause(GeckoSession argument0, MediaSession argument1) {
            if (delegate != null) delegate.onPause(argument0, argument1);
        }

        @Override public void onStop(GeckoSession argument0, MediaSession argument1) {
            if (delegate != null) delegate.onStop(argument0, argument1);
        }

        @Override public void onPositionState(GeckoSession argument0, MediaSession argument1, MediaSession.PositionState argument2) {
            if (delegate != null) delegate.onPositionState(argument0, argument1, argument2);
        }

        @Override public void onFullscreen(GeckoSession argument0, MediaSession argument1, boolean argument2, MediaSession.ElementMetadata argument3) {
            if (delegate != null) delegate.onFullscreen(argument0, argument1, argument2, argument3);
        }
    }

}

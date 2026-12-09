// SPDX-License-Identifier: MPL-2.0
// This API is available only to the packaged extension's parent process.
const { TranslationsParent } = ChromeUtils.importESModule("resource://gre/actors/TranslationsParent.sys.mjs");
const { PrivateBrowsingUtils } = ChromeUtils.importESModule("resource://gre/modules/PrivateBrowsingUtils.sys.mjs");

const RECENT_TARGETS = "browser.translations.mostRecentTargetLanguages";
const LANG_TAG = /^[a-z]{2,3}(?:-[A-Z][a-z]{3})?$/;
const translating = new WeakSet();
let privateHistoryGuard;

function webUrl(raw) {
  try {
    const uri = Services.io.newURI(raw);
    return (uri.schemeIs("https") || uri.schemeIs("http")) && !uri.userPass ? uri.spec : null;
  } catch (_) {
    return null;
  }
}

function currentDocument(sessionId, expectedUrl, privateMode) {
  if (!/^[0-9a-f]{32}$/.test(sessionId)) return null;
  const url = webUrl(expectedUrl);
  if (!url) return null;
  for (const window of Services.wm.getEnumerator("navigator:geckoview")) {
    if (window.name !== sessionId) continue;
    const browser = window.browser;
    if (!browser || PrivateBrowsingUtils.isBrowserPrivate(browser) !== privateMode ||
        webUrl(browser.currentURI?.spec) !== url) return null;
    const global = browser.browsingContext?.currentWindowGlobal;
    if (!global || !global.innerWindowId) return null;
    const actor = global.getActor("Translations");
    return actor ? { global, actor, id: String(global.innerWindowId) } : null;
  }
  return null;
}

function enablePrivateHistoryGuard() {
  // B6 gives Strict Private its own Gecko process and on-disk profile. Never touch a regular profile.
  if (Services.dirsvc.get("ProfD", Ci.nsIFile).leafName !== "lemma-b6-foreground-private" ||
      Services.prefs.prefIsLocked(RECENT_TARGETS)) return false;
  if (!privateHistoryGuard) {
    const clear = () => {
      if (Services.prefs.prefHasUserValue(RECENT_TARGETS)) Services.prefs.clearUserPref(RECENT_TARGETS);
    };
    clear();
    const observer = { observe: clear };
    // Gecko calls pref observers synchronously. The profile writer collects user prefs later
    // on the parent thread, after this observer has cleared the engine's temporary write.
    Services.prefs.addObserver(RECENT_TARGETS, observer);
    privateHistoryGuard = observer;
  }
  return true;
}

this.lemmaPageTranslations = class extends ExtensionAPI {
  getAPI() {
    return {
      lemmaPageTranslations: {
        async capture(sessionId, url, privateMode) {
          return currentDocument(sessionId, url, privateMode)?.id ?? "stale";
        },
        async translate(sessionId, url, privateMode, documentId, source, target, allowDownload) {
          if (!LANG_TAG.test(source) || !LANG_TAG.test(target) || source === target) return "unavailable";
          const document = currentDocument(sessionId, url, privateMode);
          if (!document || document.id !== documentId) return "stale";

          if (!allowDownload) {
            const bytes = await TranslationsParent.getExpectedTranslationDownloadSize(source, target);
            const latest = currentDocument(sessionId, url, privateMode);
            if (document.global !== latest?.global) return "stale";
            if (bytes !== 0) return "needs-model";
          }
          // Gecko restarts the page if translate() is called again on an already translated actor.
          if (translating.has(document.global) || document.actor.languageState.requestedLanguagePair) return "unavailable";
          if (privateMode && !enablePrivateHistoryGuard()) return "unavailable";
          translating.add(document.global);
          try {
            await document.actor.translate({ sourceLanguage: source, targetLanguage: target }, !allowDownload);
            return "started";
          } finally {
            translating.delete(document.global);
          }
        }
      }
    };
  }
};

// SPDX-License-Identifier: MPL-2.0
// This API is available only to the packaged extension's parent process.
const { TranslationsParent } = ChromeUtils.importESModule("resource://gre/actors/TranslationsParent.sys.mjs");
const { TranslationsUtils } = ChromeUtils.importESModule("chrome://global/content/translations/TranslationsUtils.mjs");
const { PrivateBrowsingUtils } = ChromeUtils.importESModule("resource://gre/modules/PrivateBrowsingUtils.sys.mjs");
const { RemoteSettings } = ChromeUtils.importESModule("resource://services-settings/remote-settings.sys.mjs");

const RECENT_TARGETS = "browser.translations.mostRecentTargetLanguages";
const PRIVATE_MODEL_CACHE_BYTES = 128 * 1024 * 1024;
const PIVOT_LANGUAGE = "en";
const LANG_TAG = /^[a-z]{2,3}(?:-[A-Z][a-z]{3})?$/;
const translating = new WeakSet();
let privateStorageGuard;
let downloadSelection;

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

function privateAttachments(client) {
  // Preserve Gecko's hash validation, version matching and retry policy. The pinned client exposes
  // its attachment downloader separately from the collection metadata database.
  const attachments = new client.attachments.constructor(client);
  const files = new Map();
  let bytes = 0;
  function remove(id) {
    const entry = files.get(id);
    if (!entry) return;
    bytes -= entry.blob.size;
    files.delete(id);
  }
  function store(id, entry) {
    remove(id);
    if (entry.blob.size > PRIVATE_MODEL_CACHE_BYTES) return;
    files.set(id, entry);
    bytes += entry.blob.size;
    for (const oldest of files.keys()) {
      if (bytes <= PRIVATE_MODEL_CACHE_BYTES) break;
      remove(oldest);
    }
  }
  Object.defineProperty(attachments, "cacheImpl", { value: {
    get: async id => files.get(id),
    set: async (id, entry) => store(id, entry),
    setMultiple: async entries => { for (const [id, entry] of entries) store(id, entry); },
    delete: async id => remove(id),
    prune: async ids => {
      const retained = new Set(ids);
      for (const id of files.keys()) if (!retained.has(id)) remove(id);
    },
    hasData: async () => files.size > 0,
  } });

  // The model URL itself contains the pair's attachment identity. Keep it out of the HTTP cache.
  const network = Cu.Sandbox(Services.scriptSecurityManager.getSystemPrincipal(), {
    sandboxName: "LemmaPrivateTranslationModels",
    wantGlobalProperties: ["fetch"],
  });
  attachments._fetchAttachment = async url => {
    if (!Services.io.newURI(url).schemeIs("https")) throw new Error("Invalid model URL");
    const response = await network.fetch(url, { cache: "no-store", credentials: "omit" });
    if (!response.ok) throw new Error(`Model download failed (${response.status})`);
    return response.arrayBuffer();
  };
  return attachments;
}

function cacheOnlyAttachments(client, privateMode) {
  const attachments = privateMode ? privateAttachments(client) : client.attachments;
  const download = attachments.download.bind(attachments);
  // Gecko resolves the engine payload after dispatch. Enforce consent at the actual read,
  // even if a cached attachment disappeared or failed validation after the size check.
  attachments.download = (record, options) => download(record, { ...options, avoidDownload: true });
  if (privateMode) Object.defineProperty(client, "attachments", { value: attachments });
  return async record => {
    const payload = await download(record, { cacheResult: false });
    if (payload._source === "remote_match") {
      // Gecko's default write is asynchronous. Commit before the actor's cache-only read or the receipt.
      await attachments.cacheImpl.set(record.id, { record: payload.record, blob: new Blob([payload.buffer]) });
    }
    return payload.buffer.byteLength;
  };
}

function prepareEngineDownloads(privateMode) {
  if (downloadSelection) return;
  Cu.importGlobalProperties(["Blob"]);
  const downloadModel = cacheOnlyAttachments(RemoteSettings("translations-models-v2"), privateMode);
  const wasmClient = RemoteSettings("translations-wasm-v2");
  const downloadWasm = cacheOnlyAttachments(wasmClient, privateMode);
  downloadSelection = async (source, target) => {
    // Gecko 145 uses English as the pivot when neither language is English.
    const pivot = PIVOT_LANGUAGE;
    const directions = source === pivot || target === pivot ? [[source, target]] : [[source, pivot], [pivot, target]];
    const modelRecords = await Promise.all(directions.map(async ([from, to]) => {
      const records = await TranslationsParent.getRecordsForTranslatingToAndFromPair(from, to, true);
      return [...records].filter(record => record.fileType !== "qualityModel" && record.variant === undefined &&
        TranslationsUtils.langTagsMatch(record.sourceLanguage, from) && TranslationsUtils.langTagsMatch(record.targetLanguage, to));
    }));
    if (modelRecords.some(records => !records.some(record => record.fileType === "model"))) return null;

    const version = TranslationsParent.BERGAMOT_MAJOR_VERSION;
    const wasmRecords = () => TranslationsParent.getMaxSupportedVersionRecords(wasmClient, {
      filters: { name: "bergamot-translator" }, minSupportedMajorVersion: version, maxSupportedMajorVersion: version,
    });
    let [wasm] = await wasmRecords();
    if (!wasm) {
      await wasmClient.sync();
      [wasm] = await wasmRecords();
    }
    if (!wasm) return null;
    const [, ...modelSizes] = await Promise.all([downloadWasm(wasm), ...modelRecords.flat().map(record => downloadModel(record))]);
    return modelSizes.reduce((total, bytes) => total + bytes, 0);
  };
}

function enablePrivateStorageGuard() {
  // B6 gives Strict Private its own Gecko process and on-disk profile. Never touch a regular profile.
  if (Services.dirsvc.get("ProfD", Ci.nsIFile).leafName !== "lemma-b6-foreground-private" ||
      Services.prefs.prefIsLocked(RECENT_TARGETS)) return false;
  if (!privateStorageGuard) {
    const clear = () => {
      if (Services.prefs.prefHasUserValue(RECENT_TARGETS)) Services.prefs.clearUserPref(RECENT_TARGETS);
    };
    clear();
    const observer = { observe: clear };
    // Gecko calls pref observers synchronously. The profile writer collects user prefs later
    // on the parent thread, after this observer has cleared the engine's temporary write.
    Services.prefs.addObserver(RECENT_TARGETS, observer);
    try {
      prepareEngineDownloads(true);
    } catch (error) {
      Services.prefs.removeObserver(RECENT_TARGETS, observer);
      throw error;
    }
    privateStorageGuard = observer;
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
          let modelBytes = 0;
          const reply = status => ({ status, modelBytes });
          if (!LANG_TAG.test(source) || !LANG_TAG.test(target) || source === target) return reply("unavailable");
          const document = currentDocument(sessionId, url, privateMode);
          if (!document || document.id !== documentId) return reply("stale");

          if (privateMode && !enablePrivateStorageGuard()) return reply("unavailable");
          prepareEngineDownloads(privateMode);
          // Gecko restarts the page if translate() is called again on an already translated actor.
          if (translating.has(document.global) || document.actor.languageState.requestedLanguagePair) return reply("unavailable");
          translating.add(document.global);
          try {
            const bytes = allowDownload ? await downloadSelection(source, target) : null;
            modelBytes = bytes ?? 0;
            const ready = allowDownload ? bytes !== null
              : 0 === await TranslationsParent.getExpectedTranslationDownloadSize(source, target);
            if (document.global !== currentDocument(sessionId, url, privateMode)?.global) return reply("stale");
            if (!ready) return reply("needs-model");
            await document.actor.translate({ sourceLanguage: source, targetLanguage: target }, !allowDownload);
            return reply("started");
          } catch (_) {
            return reply("unavailable");
          } finally {
            translating.delete(document.global);
          }
        }
      }
    };
  }
};

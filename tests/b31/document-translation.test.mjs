// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const assets = 'browser-shell/pagetools/src/main/assets/extensions/lemma-page-translations';
const sessionId = 'a'.repeat(32);
const url = 'https://books.example.test/hindi';
const recentTargets = 'browser.translations.mostRecentTargetLanguages';
const privateProfile = 'lemma-b6-foreground-private';
const attachmentOrigin = 'https://models.example.test';

function attachment(id, sourceLanguage, targetLanguage, fileType = 'model') {
  return { id, sourceLanguage, targetLanguage, fileType, attachment: { size: 12, hash: `${id}-v1` } };
}

function gecko({
  privateMode = false, profile = 'lemma-personal', locked = false, size,
  beforeTranslate = async () => {}, beforeFetch = async () => {}, withModel = false,
} = {}) {
  const calls = [];
  const preferences = new Map();
  const observers = new Map();
  const indexedDb = new Map();
  const httpCache = new Set();
  const modelDownloads = [];
  const model = attachment('hi-en', 'hi', 'en');
  const wasm = attachment('wasm');
  const records = [model, attachment('en-hi', 'en', 'hi'), attachment('en-fr', 'en', 'fr'),
    attachment('fr-en', 'fr', 'en'), attachment('hi-en-quality', 'hi', 'en', 'qualityModel')];
  const systemPrincipal = {};
  // Gecko's downloader receives the record, fetches bytes, and then uses its selected attachment cache.
  class Attachments {
    constructor(client) { this.client = client; }
    get cacheImpl() {
      const diskCache = {
        get: async id => this.client.store.get(id),
        set: async (id, entry) => { this.client.store.set(id, entry); },
      };
      Object.defineProperty(this, 'cacheImpl', { value: diskCache });
      return diskCache;
    }
    async isDownloaded(record) {
      const entry = await this.cacheImpl.get(record.id);
      return entry?.record.attachment.hash === record.attachment.hash;
    }
    async download(record, { avoidDownload = false, cacheResult = true } = {}) {
      if (await this.isDownloaded(record)) {
        const { blob } = await this.cacheImpl.get(record.id);
        return { record, buffer: await blob.arrayBuffer(), _source: 'cache_match' };
      }
      if (avoidDownload) throw new Error('The chosen model is no longer cached');
      const buffer = await this._fetchAttachment(`${attachmentOrigin}/${record.id}`);
      if (cacheResult) await this.cacheImpl.set(record.id, { record: structuredClone(record), blob: new Blob([buffer]) });
      return { record: structuredClone(record), buffer, _source: 'remote_match' };
    }
    async _fetchAttachment(address) {
      await beforeFetch(address);
      httpCache.add(address);
      return new ArrayBuffer(model.attachment.size);
    }
  }
  function client(store) {
    const remote = { store };
    const diskAttachments = new Attachments(remote);
    assert.ok(diskAttachments.cacheImpl.get);
    return Object.defineProperty(remote, 'attachments', { get: () => diskAttachments, configurable: true });
  }
  const modelClient = client(indexedDb);
  const wasmClient = client(new Map());
  const notify = name => observers.get(name)?.observe();
  const prefs = {
    prefIsLocked: () => locked,
    prefHasUserValue: name => preferences.has(name),
    clearUserPref(name) {
      if (preferences.delete(name)) notify(name);
    },
    setCharPref(name, value) {
      preferences.set(name, value);
      notify(name);
    },
    addObserver(name, observer) { observers.set(name, observer); },
    removeObserver(name, observer) { if (observers.get(name) === observer) observers.delete(name); },
  };
  const browser = { currentURI: { spec: url }, browsingContext: {} };
  function commit(innerWindowId, address = url) {
    const actor = {
      languageState: { requestedLanguagePair: null },
      async translate({ sourceLanguage, targetLanguage }, autoTranslate) {
        calls.push({ innerWindowId, sourceLanguage, targetLanguage, autoTranslate });
        await beforeTranslate();
        if (withModel) await Promise.all([wasmClient.attachments.download(wasm), modelClient.attachments.download(model)]);
        this.languageState.requestedLanguagePair = { sourceLanguage, targetLanguage };
        prefs.setCharPref(recentTargets, targetLanguage);
      },
    };
    browser.currentURI = { spec: address };
    browser.browsingContext.currentWindowGlobal = {
      innerWindowId,
      getActor(name) {
        assert.equal(name, 'Translations');
        return actor;
      },
    };
  }
  commit(101);

  const environment = vm.createContext({
    Blob,
    ExtensionAPI: class {},
    ChromeUtils: {
      importESModule(uri) {
        if (uri.endsWith('/TranslationsParent.sys.mjs')) {
          const estimate = async () => !withModel || await modelClient.attachments.isDownloaded(model) ? 0 : model.attachment.size;
          return { TranslationsParent: {
            getExpectedTranslationDownloadSize: size ?? estimate,
            getRecordsForTranslatingToAndFromPair: async () => new Set(records),
            BERGAMOT_MAJOR_VERSION: 4,
            async getMaxSupportedVersionRecords(remote, options) {
              assert.equal(remote, wasmClient);
              assert.equal(options.filters.name, 'bergamot-translator');
              return [wasm];
            },
          } };
        }
        if (uri.endsWith('/TranslationsUtils.mjs')) {
          return { TranslationsUtils: { langTagsMatch: (from, to) => from === to } };
        }
        if (uri.endsWith('/remote-settings.sys.mjs')) {
          return { RemoteSettings(name) {
            if (name === 'translations-models-v2') return modelClient;
            assert.equal(name, 'translations-wasm-v2');
            return wasmClient;
          } };
        }
        assert.ok(uri.endsWith('/PrivateBrowsingUtils.sys.mjs'));
        return { PrivateBrowsingUtils: { isBrowserPrivate: () => privateMode } };
      },
    },
    Ci: { nsIFile: {} },
    Cu: {
      importGlobalProperties(properties) { assert.ok(properties.includes('Blob')); },
      Sandbox(principal, options) {
        assert.equal(principal, systemPrincipal);
        assert.ok(options.wantGlobalProperties.includes('fetch'));
        return {
          async fetch(address, { cache, credentials }) {
            await beforeFetch(address);
            const fetched = [...records, wasm].find(record => address === `${attachmentOrigin}/${record.id}`);
            assert.ok(fetched);
            assert.equal(credentials, 'omit');
            if (cache !== 'no-store') httpCache.add(address);
            if (fetched !== wasm) modelDownloads.push(fetched.attachment.hash);
            return { ok: true, arrayBuffer: async () => new ArrayBuffer(fetched.attachment.size) };
          },
        };
      },
    },
    Services: {
      prefs,
      scriptSecurityManager: { getSystemPrincipal: () => systemPrincipal },
      wm: {
        getEnumerator(windowType) {
          assert.equal(windowType, 'navigator:geckoview');
          return [{ name: sessionId, browser }];
        },
      },
      dirsvc: { get: name => ({ leafName: name === 'ProfD' ? profile : '' }) },
      io: {
        newURI(raw) {
          const parsed = new URL(raw);
          return {
            schemeIs: scheme => parsed.protocol === `${scheme}:`,
            userPass: parsed.username || parsed.password,
            spec: parsed.href,
          };
        },
      },
    },
  });
  const execute = name => vm.runInContext(readFileSync(`${assets}/${name}`, 'utf8'), environment, { filename: name });
  execute('parent.js');

  let receive;
  let lastId = 0;
  const replies = new Map();
  environment.browser = {
    ...new environment.lemmaPageTranslations().getAPI(),
    runtime: {
      connectNative(name) {
        assert.equal(name, 'lemmaPageTranslations');
        return {
          onMessage: { addListener(listener) { receive = listener; } },
          postMessage(message) { replies.set(message.id, message); },
        };
      },
    },
  };
  execute('background.js');
  async function requestDetailed(action, fields) {
    const id = ++lastId;
    await receive({ id, sessionId, url, privateMode, action, ...fields });
    const reply = replies.get(id);
    assert.ok(reply);
    replies.delete(id);
    return reply;
  }
  const request = async (action, fields) => (await requestDetailed(action, fields)).status;
  return {
    calls, commit, request, requestDetailed, modelDownloads,
    capture: () => request('capture'),
    translate: (documentId, allowDownload = false) => request('translate', {
      documentId, source: 'hi', target: 'en', allowDownload,
    }),
    readProfileSnapshot: () => new Map(preferences),
    readNetworkSnapshot: () => ({ indexedDb: new Map(indexedDb), httpCache: new Set(httpCache) }),
    seedRecentTarget: value => prefs.setCharPref(recentTargets, value),
    updateModel: hash => { model.attachment.hash = hash; },
  };
}

test('the cached Gecko engine check cannot retarget an automatic request after a same-URL reload', async () => {
  let finishCheck;
  let startCheck;
  const checked = new Promise(resolve => { startCheck = resolve; });
  const engine = gecko({
    async size(source, target) {
      assert.equal(source, 'hi');
      assert.equal(target, 'en');
      startCheck();
      return new Promise(resolve => { finishCheck = resolve; });
    },
  });
  const oldDocument = await engine.capture();
  assert.equal(oldDocument, '101');
  const translating = engine.translate(oldDocument);
  await checked;
  engine.commit(102);
  finishCheck(0);
  assert.equal(await translating, 'stale');
  assert.equal(await engine.capture(), '102');
  assert.deepEqual(engine.calls, []);
});

test('only a cached or owner-authorized request reaches the bound translation actor', async () => {
  let bytes = 345;
  let sizeChecks = 0;
  const engine = gecko({ size: async () => { sizeChecks++; return bytes; } });
  const document = await engine.capture();
  assert.equal(sizeChecks, 0);
  assert.equal(await engine.translate(document), 'needs-model');
  assert.deepEqual(engine.calls, []);
  assert.equal(await engine.translate(document, true), 'started');
  assert.equal(sizeChecks, 1);
  bytes = 0;
  engine.commit(102);
  assert.equal(await engine.translate(document, true), 'stale');
  assert.equal(await engine.translate(await engine.capture()), 'started');
  assert.deepEqual(engine.calls, [
    { innerWindowId: 101, sourceLanguage: 'hi', targetLanguage: 'en', autoTranslate: false },
    { innerWindowId: 102, sourceLanguage: 'hi', targetLanguage: 'en', autoTranslate: true },
  ]);
  engine.commit(103, 'https://book.example.test/other');
  assert.equal(await engine.capture(), 'stale');
});

test('Private translation clears Gecko’s recent target before a profile snapshot', async () => {
  const engine = gecko({ privateMode: true, profile: privateProfile });
  engine.seedRecentTarget('de');
  assert.equal(await engine.translate(await engine.capture(), true), 'started');
  assert.equal(engine.calls.length, 1);
  assert.equal(engine.readProfileSnapshot().has(recentTargets), false);
  engine.seedRecentTarget('fr');
  assert.equal(engine.readProfileSnapshot().has(recentTargets), false);
});

test('Private model files remain usable in memory and leave no IndexedDB or HTTP cache entry', async () => {
  const engine = gecko({ privateMode: true, profile: privateProfile, withModel: true });
  assert.equal(await engine.translate(await engine.capture()), 'needs-model');
  assert.deepEqual(engine.modelDownloads, []);
  assert.equal(await engine.translate(await engine.capture(), true), 'started');
  engine.commit(102);
  assert.equal(await engine.translate(await engine.capture()), 'started');
  assert.deepEqual(engine.modelDownloads, ['hi-en-v1']);
  engine.updateModel('hi-en-v2');
  engine.commit(103);
  assert.equal(await engine.translate(await engine.capture()), 'needs-model');
  assert.deepEqual(engine.modelDownloads, ['hi-en-v1']);
  assert.equal(await engine.translate(await engine.capture(), true), 'started');
  assert.deepEqual(engine.modelDownloads, ['hi-en-v1', 'hi-en-v2']);
  assert.deepEqual(engine.readNetworkSnapshot(), { indexedDb: new Map(), httpCache: new Set() });
});

test('a model that changes after a cached size check cannot trigger a replacement download', async () => {
  for (const privateMode of [false, true]) {
    let actorCalls = 0;
    const engine = gecko({
      privateMode, profile: privateMode ? privateProfile : undefined, withModel: true,
      async beforeTranslate() {
        if (++actorCalls === 2) engine.updateModel('hi-en-v2');
      },
    });
    assert.equal(await engine.translate(await engine.capture(), true), 'started');
    engine.commit(102);
    assert.equal(await engine.translate(await engine.capture()), 'unavailable');
    assert.equal(engine.calls.length, 2);
    if (privateMode) assert.deepEqual(engine.modelDownloads, ['hi-en-v1']);
    else assert.equal(engine.readNetworkSnapshot().indexedDb.get('hi-en').record.attachment.hash, 'hi-en-v1');
    assert.equal(await engine.translate(await engine.capture(), true), 'started');
    if (privateMode) assert.deepEqual(engine.modelDownloads, ['hi-en-v1', 'hi-en-v2']);
    else assert.equal(engine.readNetworkSnapshot().indexedDb.get('hi-en').record.attachment.hash, 'hi-en-v2');
  }
});

test('the owner download selects the requested direction and the two limbs of a pivot', async () => {
  const engine = gecko();
  assert.equal(await engine.request('translate', {
    documentId: await engine.capture(), source: 'hi', target: 'fr', allowDownload: true,
  }), 'started');
  assert.deepEqual([...engine.readNetworkSnapshot().indexedDb.keys()].sort(), ['en-fr', 'hi-en']);
});

test('a completed Personal download returns its model size even if the page changed', async () => {
  let release;
  let began;
  const fetching = new Promise(resolve => { began = resolve; });
  const engine = gecko({
    async beforeFetch(address) {
      if (!address.endsWith('/hi-en')) return;
      began();
      await new Promise(resolve => { release = resolve; });
    },
  });
  const tapped = engine.requestDetailed('translate', {
    documentId: await engine.capture(), source: 'hi', target: 'en', allowDownload: true,
  });
  await fetching;
  engine.commit(102);
  release();
  const { status, modelBytes } = await tapped;
  assert.equal(status, 'stale');
  assert.equal(modelBytes, 12);
  assert.equal(engine.readNetworkSnapshot().indexedDb.get('hi-en').blob.size, modelBytes);
  assert.deepEqual(engine.calls, []);
});

test('duplicate requests cannot trigger Gecko’s translate-after-reload path', async () => {
  let began;
  let finish;
  const dispatched = new Promise(resolve => { began = resolve; });
  const engine = gecko({
    async beforeTranslate() {
      began();
      await new Promise(resolve => { finish = resolve; });
    },
  });
  const document = await engine.capture();
  const first = engine.translate(document, true);
  await dispatched;
  assert.equal(await engine.translate(document, true), 'unavailable');
  finish();
  assert.equal(await first, 'started');
  assert.equal(await engine.translate(document, true), 'unavailable');
  assert.equal(engine.calls.length, 1);
});

test('a missing or ineffective Private preference guard refuses the request without touching history', async () => {
  for (const engine of [gecko({ privateMode: true }), gecko({
    privateMode: true, profile: privateProfile, locked: true,
  })]) {
    engine.seedRecentTarget('de');
    assert.equal(await engine.translate(await engine.capture(), true), 'unavailable');
    assert.deepEqual(engine.calls, []);
    assert.equal(engine.readProfileSnapshot().get(recentTargets), 'de');
  }
  const regular = gecko({ withModel: true });
  assert.equal(await regular.request('capture', { privateMode: true }), 'stale');
  assert.equal(await regular.translate(await regular.capture(), true), 'started');
  assert.equal(regular.readProfileSnapshot().get(recentTargets), 'en');
  assert.equal(regular.readNetworkSnapshot().indexedDb.get('hi-en').record.targetLanguage, 'en');
});

test('the packaged translation bridge has no page permissions or content scripts', async () => {
  const manifest = JSON.parse(readFileSync(`${assets}/manifest.json`, 'utf8'));
  assert.equal(manifest.content_scripts, undefined);
  assert.equal(manifest.web_accessible_resources, undefined);
  assert.deepEqual(manifest.permissions, ['geckoViewAddons', 'nativeMessaging']);
  assert.deepEqual(Object.keys(manifest.experiment_apis.lemmaPageTranslations), ['schema', 'parent']);
  const engine = gecko();
  assert.equal(await engine.request('unknown'), 'unavailable');
  assert.equal(await engine.request('capture', { url: 'https://secret@books.example.test/hindi' }), 'stale');
});

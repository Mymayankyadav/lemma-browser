// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import vm from 'node:vm';
import { bridge } from '../guard/test-bridge.mjs';

const assets = new URL('../../lookups/src/document-reader/assets/lemma-lens-upload/', import.meta.url);
const [experiment, background] = await Promise.all(['upload-api.js', 'background.js'].map(file =>
  readFile(new URL(file, assets), 'utf8')));
const site = 'https://lens.google.com';
const endpoint = site + '/v3/upload';
const jpeg = Buffer.from([255, 216, 0, 142, 255, 217]);

function uri(value, _charset, base) {
  const url = new URL(value, base?.spec);
  return { spec: url.href, asciiHost: url.hostname, filePath: url.pathname, query: url.search.slice(1),
    scheme: url.protocol.slice(0, -1), userPass: url.username || url.password, hasRef: !!url.hash,
    port: url.port ? Number(url.port) : -1, QueryInterface() { return this; } };
}

// Only the XPCOM channel and Android native bridge are substituted. Both blocking WebExtension
// listeners and the multipart/receipt implementation are the ones shipped in the APK.
async function fixture({ allow = true, audit = true, observeByBf3 = true,
  status = 303, location = '/search?p=fixture', beforeNetwork } = {}) {
  let native, disconnected, localGuard, beforeConnect;
  let consent = true;
  const wire = [], observed = [], acks = [];
  const receipt = Promise.withResolvers();
  const nativeVote = Promise.withResolvers();
  const guard = bridge(async event => {
    observed.push(event);
    let decision = 'blocked';
    if (consent && allow && event.action === 'upload' && event.initiator === site && event.destination === site) {
      consent = false;
      await native({ type: 'grant' });
      if (await nativeVote.promise) decision = 'allow';
    }
    return { id: event.id, epoch: event.epoch, decision };
  }, { audit: message => ({ id: message.id, epoch: message.epoch, audited: audit }) });
  await guard.configure('drive', { site, safe: [], gatewayHosts: [],
    guarded: [{ method: 'POST', url: endpoint, action: 'upload' }] });

  const services = {
    io: { newURI: uri },
    scriptSecurityManager: { createContentPrincipal(target, attributes) {
      assert.equal(target.spec, endpoint);
      assert.equal(attributes.privateBrowsingId, 1);
      assert.equal(attributes.geckoViewSessionContextId, 'ai:public');
      return { URI: target };
    } },
    uuid: { generateUUID: () => '{fixture-boundary}' },
    obs: {
      addObserver(fn, topic) { assert.equal(topic, 'http-on-before-connect'); beforeConnect = fn; },
      removeObserver(fn) { assert.equal(beforeConnect, fn); beforeConnect = undefined; },
    },
  };

  function makeChannel(options) {
    assert.equal(options.uri.spec, endpoint);
    assert.equal(options.loadingPrincipal, options.triggeringPrincipal);
    assert.equal(options.contentPolicyType, 2);
    assert.equal(options.securityFlags, 7);
    return {
      channelId: 37, URI: options.uri, responseStatus: status, loadFlags: 0,
      QueryInterface() { return this; },
      explicitSetUploadStream(stream, mime, length, method, headers) {
        assert.match(mime, /^multipart\/form-data; boundary=lemma-/);
        assert.equal(stream.bytes.length, length);
        assert.equal(method, 'POST');
        assert.equal(headers, false);
        this.body = stream.bytes;
      },
      getResponseHeader(name) { assert.equal(name, 'Location'); return location; },
      cancel() { this.canceled = true; },
      asyncOpen(listener) {
        assert.equal(this.redirectionLimit, 0);
        assert.equal(this.blockAuthPrompt, true);
        assert.equal(this.loadFlags, 15);
        queueMicrotask(async () => {
          try {
            const event = { method: 'POST', url: endpoint, originUrl: site + '/', type: 'xmlhttprequest',
              tabId: -1, frameId: -1, requestId: '37' };
            if (beforeNetwork) beforeNetwork(localGuard, event);
            const preliminary = localGuard(event);
            const vote = observeByBf3 ? await guard.request(event) : {};
            if (!vote.cancel && !preliminary.cancel) {
              beforeConnect.observe(this);
              if (!this.canceled) wire.push(Buffer.from(this.body, 'latin1'));
            }
            if (wire.length) {
              // Even a redirect back to Lens is handed to a new, guarded read. Never send its POST body again.
              this.notificationCallbacks.asyncOnChannelRedirect(this, {}, 0, {
                onRedirectVerifyCallback: code => { assert.equal(code, -1); },
              });
            } else listener.onStopRequest(this);
          } catch (error) { receipt.reject(error); }
        });
      },
    };
  }

  const globals = vm.createContext({
    ChromeUtils: { importESModule: () => ({ NetUtil: { newChannel: makeChannel } }), generateQI: () => () => {} },
    Cc: { '@mozilla.org/io/string-input-stream;1': { createInstance: () =>
      ({ setByteStringData(bytes) { this.bytes = bytes; } }) } },
    Ci: { nsILoadInfo: { SEC_REQUIRE_SAME_ORIGIN_INHERITS_SEC_CONTEXT: 1, SEC_COOKIES_OMIT: 2, SEC_DONT_FOLLOW_REDIRECTS: 4 },
      nsIRequest: { LOAD_ANONYMOUS: 1, LOAD_BYPASS_CACHE: 2, INHIBIT_CACHING: 4 },
      nsIChannel: { LOAD_BYPASS_SERVICE_WORKER: 8 }, nsIContentPolicy: { TYPE_XMLHTTPREQUEST: 2 } },
    Cr: { NS_ERROR_ABORT: -1 }, ExtensionAPI: class {}, Services: services, atob, URL,
    // The fixture explicitly starts a new authority and never connects to a real native host.
    setTimeout() {},
  });
  vm.runInContext(experiment, globals);
  const api = new globals.lemmaLensUpload().getAPI({ callOnClose() {} }).lemmaLensUpload;
  const port = {
    onMessage: { addListener: fn => { native = fn; } },
    onDisconnect: { addListener: fn => { disconnected = fn; } },
    postMessage(message) {
      if (message.type === 'staging') queueMicrotask(() => native({ type: 'pixels', offset: 0, data: jpeg.toString('base64') }));
      if (message.type === 'accepted') acks.push(message.offset);
      if (message.type === 'granted') nativeVote.resolve(message.ok);
      if (message.type === 'result') receipt.resolve(message.location);
    },
    disconnect() { disconnected(); receipt.reject(new Error('Unexpected upload bridge disconnect')); },
  };
  globals.browser = { runtime: { connectNative: () => port }, lemmaLensUpload: api,
    webRequest: { onBeforeRequest: { addListener: listener => { localGuard = listener; } } } };
  vm.runInContext(background, globals);
  await native({ type: 'open', length: jpeg.length });
  return { receipt, wire, observed, acks, guard, localGuard, disconnect: async () => {
    disconnected();
    guard.disconnect();
    await new Promise(resolve => setImmediate(resolve));
  } };
}

test('the owner upload crosses BF3 once with only the JPEG and returns a read-only Lens receipt', async () => {
  const run = await fixture({ beforeNetwork: (listener, valid) => {
    for (const change of [{ method: 'GET' }, { url: endpoint + '?other=1' }, { url: site + '/other' },
      { originUrl: 'https://other.example.com' }, { tabId: 2 }]) {
      assert.equal(listener({ ...valid, ...change }).cancel, true);
    }
  } });
  assert.equal(await run.receipt.promise, site + '/search?p=fixture');
  assert.equal(run.observed.length, 1);
  assert.equal(run.guard.audits().filter(event => event.allow).length, 1);
  assert.deepEqual(run.acks, [jpeg.length]);
  const [body] = run.wire;
  assert.equal(run.wire.length, 1);
  assert.notEqual(body.indexOf(jpeg), -1);
  assert.match(body.toString('latin1'), /name="encoded_image"; filename="image.jpg"/);
  assert.equal(run.localGuard({ method: 'POST', url: endpoint, originUrl: site, type: 'xmlhttprequest',
    tabId: -1, requestId: '38' }).cancel, true);
  await run.disconnect();
  assert.equal(run.localGuard({ url: site + '/search' }), undefined);
});

test('site denial, unavailable audit and an unobserved channel each stop the POST before any bytes leave', async () => {
  for (const conditions of [{ allow: false }, { audit: false }, { observeByBf3: false }]) {
    const run = await fixture(conditions);
    assert.equal(await run.receipt.promise, null);
    assert.deepEqual(run.wire, []);
    await run.disconnect();
  }
});

test('a 307 or a redirect outside the authorized results never replays pixels or yields a receipt', async () => {
  for (const conditions of [{ status: 307 }, { location: site + '/account' }, { location: 'https://other.example.com/search' }]) {
    const run = await fixture(conditions);
    assert.equal(await run.receipt.promise, null);
    assert.equal(run.wire.length, 1);
    await run.disconnect();
  }
});

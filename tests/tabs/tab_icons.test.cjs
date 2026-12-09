// SPDX-License-Identifier: MPL-2.0
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const vm = require('node:vm');
const source = readFileSync(resolve(__dirname,
  '../../browser-shell/tabs/src/main/assets/lemma-tab-icons/icons.js'), 'utf8');

function documentReader(hrefs, fetch, baseURI) {
  let command;
  const replies = [];
  const listeners = {};
  let connections = 0;
  const port = {
    onMessage: { addListener(fn) { command = fn; } },
    onDisconnect: { addListener() {} },
    postMessage(message) { replies.push(JSON.parse(message)); },
    disconnect() {},
  };
  const page = 'https://fixture.example.invalid/document?synthetic=marker#chapter';
  vm.runInNewContext(source, {
    browser: { runtime: { connectNative(name) { connections++; assert.equal(name, 'lemma.tab_icons'); return port; } } },
    document: { baseURI: baseURI || page, head: { querySelectorAll() {
      return hrefs.map(href => ({ rel: 'shortcut icon', getAttribute() { return href; } }));
    } } },
    location: { href: page }, content: { fetch }, URL, AbortController,
    setTimeout, clearTimeout, addEventListener(name, listener) { listeners[name] = listener; },
    btoa(binary) { return Buffer.from(binary, 'binary').toString('base64'); },
  });
  return { command, replies, listeners, connections: () => connections };
}

function imageResponse(bytes = [137, 80, 78, 71]) {
  let read = false;
  return { ok: true, headers: { get(name) { return name === 'Content-Type' ? 'image/png' : String(bytes.length); } },
    body: { getReader() { return {
      async read() { if (read) return { done: true }; read = true; return { value: Uint8Array.from(bytes), done: false }; },
      async cancel() {},
    }; } },
  };
}

const settle = () => new Promise(resolve => setImmediate(resolve));

test('loads a declared icon in the page context without replaying the document', async () => {
  const requests = [];
  const reader = documentReader(['/icons/actual.png'], async (url, options) => {
    requests.push(url);
    assert.equal(options.credentials, 'omit');
    assert.equal(options.cache, 'no-store');
    assert.equal(options.redirect, 'error');
    assert.equal(options.mode, 'same-origin');
    assert.equal(options.referrerPolicy, 'no-referrer');
    return imageResponse();
  });
  reader.command({ type: 'read', epoch: 1 });
  await settle();
  assert.deepEqual(requests, ['https://fixture.example.invalid/icons/actual.png']);
  assert.equal(reader.replies.length, 1);
  assert.equal(reader.replies[0].data, Buffer.from([137, 80, 78, 71]).toString('base64'));
});

test('rejects page replay, credentials and foreign origins before the fallback request', async () => {
  const requests = [];
  const reader = documentReader(['/document?another=operation', 'https://foreign.example.invalid/icon.png',
    'https://owner:secret@fixture.example.invalid/icon.png'], async url => {
    requests.push(url);
    return imageResponse();
  });
  reader.command({ type: 'read', epoch: 2 });
  await settle();
  assert.deepEqual(requests, ['https://fixture.example.invalid/favicon.ico']);
  assert.equal(reader.replies.length, 1);
});

test('only applies a manifest icon to its live document and rejects a foreign candidate', async () => {
  const requests = [];
  const reader = documentReader(['/icons/standard.png'], async url => {
    requests.push(url);
    return imageResponse();
  });
  const live = 'https://fixture.example.invalid/document?synthetic=marker';
  reader.command({ type: 'read', epoch: 1, preferred: '/icons/manifest.png', document: live });
  await settle();
  reader.command({ type: 'read', epoch: 2, preferred: '/icons/stale.png', document: live + '2' });
  await settle();
  reader.command({ type: 'read', epoch: 3, preferred: 'https://foreign.example.invalid/icon.png', document: live });
  await settle();
  assert.deepEqual(requests, [
    'https://fixture.example.invalid/icons/manifest.png',
    'https://fixture.example.invalid/icons/standard.png',
    'https://fixture.example.invalid/icons/standard.png',
  ]);
});

test('Private lock aborts the request and suppresses a late response', async () => {
  let finish;
  let signal;
  const reader = documentReader(['/private-icon.png'], async (_, options) => {
    signal = options.signal;
    return new Promise(resolve => { finish = resolve; });
  });
  reader.command({ type: 'read', epoch: 3 });
  reader.command({ type: 'cancel' });
  assert.equal(signal.aborted, true);
  finish(imageResponse());
  await settle();
  assert.deepEqual(reader.replies, []);
});

test('streamed icon bytes are bounded even when Content-Length is absent', async () => {
  let cancellations = 0;
  const reader = documentReader(['/huge.png'], async () => ({
    ok: true, headers: { get(name) { return name === 'Content-Type' ? 'image/png' : null; } },
    body: { getReader() { return {
      async read() { return { value: new Uint8Array(65_537), done: false }; },
      async cancel() { cancellations++; },
    }; } },
  }));
  reader.command({ type: 'read', epoch: 4 });
  await settle();
  assert.equal(cancellations, 2);
  assert.deepEqual(reader.replies, []);
});

test('a document restored from back-forward cache reconnects its fixed reader', async () => {
  const reader = documentReader(['/icon.png'], async () => imageResponse());
  reader.listeners.pagehide();
  reader.listeners.pageshow({ persisted: true });
  assert.equal(reader.connections(), 2);
  reader.command({ type: 'read', epoch: 5 });
  await settle();
  assert.equal(reader.replies.length, 1);
});

test('fallback uses the document origin even with a foreign base element', async () => {
  const requests = [];
  const reader = documentReader(['relative.png'], async url => { requests.push(url); return imageResponse(); },
    'https://foreign.example.invalid/');
  reader.command({ type: 'read', epoch: 6 });
  await settle();
  assert.deepEqual(requests, ['https://fixture.example.invalid/favicon.ico']);
});

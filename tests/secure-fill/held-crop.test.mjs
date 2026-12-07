// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { setMaxListeners } from 'node:events';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext } from 'node:vm';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const overrides = JSON.parse(await readFile(new URL('../../secure-fill/page-map-overrides.json', import.meta.url), 'utf8'));
const scripts = await Promise.all(['page-capture.js', 'bridge.js'].map(async name => {
  let source = await readFile(new URL(name, assets), 'utf8');
  for (const [before, after] of Object.entries(overrides[name] ?? {})) {
    assert.equal(source.split(before).length, 2, name);
    source = source.replace(before, () => after);
  }
  return source;
}));

function heldCrop(maskAvailable = true) {
  const target = { ref: 'send', snapshot: 'read-1', name: 'Send write', rect: [20, 20, 180, 60] };
  const token = 'held-request';
  const location = new URL('https://fixture.invalid/form');
  const frames = [];
  const forwarded = [];
  const visualViewport = new EventTarget();
  const window = Object.assign(new EventTarget(), { visualViewport });
  const node = () => ({ isConnected: true, style: {}, setAttribute() {}, append() {},
    attachShadow: () => ({ append() {} }), remove() { this.isConnected = false; } });
  const document = Object.assign(new EventTarget(), {
    nodeType: 9, documentElement: node(), createElement: node, querySelectorAll: () => [],
    lemmaInputBoundary: { captures: () => true },
  });
  let receive;
  let response;
  let requestId = 0;
  const port = {
    onMessage: { addListener(listener) { receive = listener; } },
    onDisconnect: { addListener() {} },
    postMessage(message) { response = JSON.parse(message); },
  };
  async function send(operation, options) {
    const request = ++requestId;
    await receive({ request, operation, options });
    assert.equal(response.request, request);
    assert.equal(response.ok, true);
    return response.data;
  }
  const context = createContext({
    document, window, location, crypto: webcrypto, Node: { DOCUMENT_NODE: 9 },
    MutationObserver: class { observe() {} disconnect() {} },
    AbortController: class extends AbortController {
      constructor() { super(); setMaxListeners(0, this.signal); }
    },
    requestAnimationFrame: callback => frames.push(callback), setTimeout: () => 0, clearTimeout() {},
    browser: { runtime: {
      connectNative: () => port, onMessage: { addListener() {} },
      async sendMessage(message) { forwarded.push(message); return true; },
    } },
    pagePrivacy: { canInspectShadows: () => true, safeUrl: url => url },
    lemmaPageMap: {
      redactionSecrets: () => [],
      currentTarget: (ref, snapshot) => ref === target.ref && snapshot === target.snapshot && target,
      screenshotMask(crop, snapshot) {
        assert.equal(crop.ref, target.ref);
        assert.equal(crop.snapshot, target.snapshot);
        assert.equal(snapshot, target.snapshot);
        assert.deepEqual(crop.rect, target.rect);
        return maskAvailable ? { view: { width: 320, height: 480, scale: 1, pageLeft: 0, pageTop: 0 },
          rectangles: [], clip: target.rect } : null;
      },
    },
    lemmaPageInput: { handle(_operation, options, report) {
      report({ event: 'request-click', ref: options.ref, snapshot: options.snapshot, time: 1 });
      return true;
    } },
  });
  for (const script of scripts) runInContext(script, context);
  return {
    hold: () => send('hold-request', { token, target }),
    begin: changes => send('capture-begin', { requestCrop: true, crop: { ...target, ...changes } }),
    end: id => send('capture-end', { id }),
    click: changes => send('input-commit', { ...target, ...changes }),
    clicks: () => forwarded.filter(message => message.type === 'lemma-request-click').map(message => message.token),
    invalidate: () => visualViewport.dispatchEvent(new Event('resize')),
    paint() {
      for (let frame = 0; frame < 2; frame++) {
        assert.ok(frames.length);
        for (const callback of frames.splice(0)) callback();
      }
    },
  };
}

test('after a null begin the held crop still requires its exact target and a stable matching end', async () => {
  const page = heldCrop();
  assert.equal(await page.hold(), true);
  const first = page.begin();
  page.invalidate();
  page.paint();
  assert.equal(await first, null);
  await page.click();
  assert.deepEqual(page.clicks(), []);

  assert.equal(await page.begin({ ref: 'other-field' }), null);
  assert.equal(await page.begin({ snapshot: 'other-read' }), null);
  const fresh = page.begin();
  page.paint();
  const plan = await fresh;
  assert.ok(plan?.id);
  assert.equal(await page.end('other-id'), false);
  await page.click();
  assert.deepEqual(page.clicks(), []);

  assert.equal(await page.end(plan.id), true);
  await page.click({ snapshot: 'other-read' });
  assert.deepEqual(page.clicks(), []);
  await page.click();
  assert.deepEqual(page.clicks(), ['held-request']);
});

test('repeated absence of mask proof cannot verify a held crop', async () => {
  const page = heldCrop(false);
  assert.equal(await page.hold(), true);
  for (let attempt = 0; attempt < 3; attempt++) assert.equal(await page.begin(), null);
  assert.equal(await page.end('absent-id'), false);
  await page.click();
  assert.deepEqual(page.clicks(), []);
});

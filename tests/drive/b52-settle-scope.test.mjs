// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import vm from 'node:vm';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const script = name => readFile(new URL(name + '.js', assets), 'utf8');
const hub = await script('frame-hub');
const bridge = await script('bridge');
const top = 'https://shop.test', child = 'https://forms.test', nested = 'https://inner.test';

// Run the real top bridge and frame hub. Synthetic browser ports let us count requests
// before any child code runs, including settlement probes without a map payload.
function fixture() {
  let receive, send, connect, reply, time = 1000, stops = 0, expireOn;
  let notifyPending, releasePending;
  const pending = new Promise(resolve => { notifyPending = resolve; });
  const asks = [], frame = { matches: () => true };
  const DateClock = class extends Date { static now() { return time; } };
  const runtime = { id: 'fixture', onConnect: { addListener(fn) { connect = fn; } },
    onMessage: { addListener(fn) { send = fn; } } };
  vm.runInNewContext(hub, { browser: { runtime }, URL, Date: DateClock, setTimeout, clearTimeout });
  const issuer = { id: runtime.id, tab: { id: 2 } };
  for (const [id, origin] of [[7, child], [8, nested]]) {
    let respond;
    connect({ name: 'lemma-frame', sender: { ...issuer, frameId: id, url: origin + '/page' },
      onMessage: { addListener(fn) { respond = fn; } }, onDisconnect: { addListener() {} },
      postMessage({ op, request, options }) {
        asks.push([id, op, options.personalUntil]);
        if (expireOn === op) time += 60000;
        const data = op === 'settle' ? { mutationRevision: 1, frames: id === 7 ? [8] : [] } :
          { elements: [], embeddings: id === 7 ? [{ ref: 'e1', frameId: 8 }] : [] };
        const deliver = () => respond({ request, ok: true, documentId: 'd' + id, data });
        if (expireOn === 'hold' && id === 8 && op === 'content') {
          releasePending = deliver;
          notifyPending();
        } else queueMicrotask(deliver);
      } });
  }
  const location = new URL(top + '/page');
  vm.runInNewContext(bridge, { window: { addEventListener() {} }, location, Date: DateClock,
    document: { readyState: 'loading', addEventListener() {}, querySelectorAll: () => [frame] },
    pagePrivacy: { shadowTree: () => null }, lemmaFrameMaps: { withinDeadline: fn => fn() },
    lemmaPageSettle: { start: () => true, stop() { stops++; },
      sample: () => ({ opaqueFrames: [frame], mutationRevision: 1 }) },
    lemmaPageMap: { frameBoxes: () => [], retirePersonalReads() {}, read: () => ({ elements: [], url: location.href }) },
    setTimeout: (fn, delay) => setTimeout(fn, delay).unref(), clearTimeout,
    browser: { runtime: { id: runtime.id, getFrameId: () => 7, onMessage: { addListener() {} },
      sendMessage: body => send(body, { ...issuer, frameId: 0, url: location.href }),
      connectNative: () => ({ onMessage: { addListener(fn) { receive = fn; } },
        onDisconnect: { addListener() {} }, postMessage: wire => { reply = JSON.parse(wire); } }) } } });
  return { asks, stops: () => stops, expireDuring(op) { expireOn = op; },
    pending, release: () => releasePending(),
    revoke: () => receive({ type: 'drive-snapshot', snapshot: null }),
    async call(operation, origins, revision = '1') {
      reply = null;
      const options = origins ? { personalRead: { top, origins, revision, until: time + 60000 } } : {};
      await receive({ request: 1, operation, options });
      return reply;
    } };
}

test('Personal settlement asks only permitted frames at each depth', async () => {
  const f = fixture();
  const topOnly = await f.call('settle-start', [top]);
  assert.equal(topOnly.ok, true);
  assert.equal(topOnly.data.mutationRevision, undefined);
  assert.deepEqual(f.asks, []);
  const withoutNested = await f.call('settle-sample', [top, child]);
  assert.equal(withoutNested.ok, true);
  assert.equal(withoutNested.data.mutationRevision, undefined);
  assert.deepEqual(f.asks.map(([id, op]) => [id, op]), [[7, 'content'], [7, 'settle']]);
  assert.equal(f.asks[0][2], 61000);
  f.asks.length = 0;
  const full = await f.call('settle-sample', [top, child, nested]);
  assert.equal(full.ok, true);
  assert.ok(Number.isSafeInteger(full.data.mutationRevision));
  assert.deepEqual(f.asks.map(([id, op]) => id + op).sort(), ['7content', '7settle', '8content', '8settle']);
});

test('Personal expiry drops an outstanding settlement and does not obstruct stop', async () => {
  const f = fixture();
  f.expireDuring('content');
  const late = await f.call('settle-start', [top, child, nested]);
  assert.equal(late.ok, false);
  assert.equal(late.data, undefined);
  assert.ok(f.asks.every(([id]) => id !== 8));
  assert.equal((await f.call('settle-stop')).ok, true);
  assert.equal(f.stops(), 1);
});

test('Private settlement retains nested content and revision probes', async () => {
  const f = fixture();
  const result = await f.call('settle-start');
  assert.equal(result.ok, true);
  assert.ok(Number.isSafeInteger(result.data.mutationRevision));
  assert.deepEqual(f.asks.map(([id, op]) => id + op).sort(), ['7content', '7settle', '8content', '8settle']);
});

for (const change of ['revision', 'revocation']) {
  test('Personal ' + change + ' rejects a pending nested settlement reply', async () => {
    const f = fixture();
    f.expireDuring('hold');
    const origins = [top, child, nested];
    const pending = f.call('settle-start', origins);
    await f.pending;
    if (change === 'revision') {
      // A new native grant with the same origins must invalidate the old read.
      assert.equal((await f.call('frame-boxes', origins, '2')).ok, true);
    } else await f.revoke();
    f.release();
    const late = await pending;
    assert.equal(late.ok, false);
    assert.equal(late.data, undefined);
    assert.equal((await f.call('settle-stop')).ok, true);
    assert.equal(f.stops(), 1);
  });
}

test('a frame answers a settlement read with the digest of all its content', async () => {
  const elements = Array.from({ length: 200 }, (_, index) => ({ ref: 'e' + (index + 1), role: 'text', name: 'Row ' + index }));
  let deliver, answer;
  const window = { addEventListener() {}, top: {} };
  vm.runInNewContext(bridge, { window, location: new URL(child + '/page'), console, crypto: { randomUUID: () => 'child' },
    document: { readyState: 'loading', addEventListener() {}, querySelectorAll: () => [] },
    pagePrivacy: { shadowTree: () => null }, setTimeout, clearTimeout,
    lemmaPageSettle: { start: () => true, stop() {} },
    lemmaPageMap: { read: () => ({ id: 'child:1', elements }) },
    browser: { runtime: { id: 'fixture', getFrameId: () => -1, onMessage: { addListener() {} },
      connect: () => ({ onMessage: { addListener(fn) { deliver = fn; } }, onDisconnect: { addListener() {} },
        postMessage: message => answer(message) }) } } });
  const read = () => new Promise(resolve => { answer = resolve; deliver({ request: 1, op: 'content', options: {} }); });
  const before = await read();
  assert.equal(before.ok, true);
  assert.equal(before.data.elements.length, 150);
  elements[199].name = 'Changed';
  const after = await read();
  assert.notEqual(after.data.digest, before.data.digest);
  elements[199].name = 'Row 199';
  assert.equal((await read()).data.digest, before.data.digest);
});

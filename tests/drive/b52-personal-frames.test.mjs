// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const source = file => readFile(new URL(file + '.js', assets), 'utf8');
const top = 'https://shop.test';
const child = 'https://forms.test:8443';

// Exercise the installed top bridge, frame hub and map against an opaque sandboxed frame.
// The fixture runs over loopback. Its isolated extension world supplies two synthetic HTTPS
// locations and browser port identities. The frame element's own src grants no authority.
const scripts = [
  await source('input-boundary'),
  `if (window === window.top) {
    let time = Date.now();
    ((location, Date) => {
      const state = { asks: [], pins: [], expireOn: null };
      const issuer = { id: 'fixture', tab: { id: 4 } };
      let message, connect, receive, response, childReply;
      const hub = { runtime: { id: issuer.id,
        onConnect: { addListener(fn) { connect = fn; } },
        onMessage: { addListener(fn) { message = fn; } } } };
      ((browser) => {`,
  await source('frame-hub'),
  `})(hub);
      connect({ name: 'lemma-frame', sender: { ...issuer, frameId: 7, url: '${child}/form' },
        onMessage: { addListener(fn) { childReply = fn; } }, onDisconnect: { addListener() {} },
        postMessage({ op, request, options }) {
          if (op === 'read') state.asks.push(options);
          if (op === 'publication') state.pins.push(options.release);
          if (state.expireOn === op) time += 60_000;
          const report = { id: '111-222-333:1', elements: [
            { ref: 'e1', role: 'link', name: 'Child record', href: '${child}/child-record', rect: [2,2,110,28] },
            { ref: 'e2', role: 'combobox', name: 'Child list', value: 'Child value', rect: [4,35,120,65],
              options: [{ ref: 'e3', name: 'Child choice' }] },
          ] };
          queueMicrotask(() => childReply({ request, ok: true, documentId: 'child-document',
            data: op === 'read' ? report : true }));
        },
      });
      const browser = { dom: { openOrClosedShadowRoot: node => node.shadowRoot }, runtime: {
        id: issuer.id, getFrameId: node => node.id === 'embed' ? 7 : -1,
        onMessage: { addListener() {} },
        sendMessage: body => message(body, { ...issuer, frameId: 0, url: location.href }),
        connectNative(name) {
          return { onMessage: { addListener(fn) { if (name === 'lemma.page_map') receive = fn; } },
            onDisconnect: { addListener() {} }, disconnect() {},
            postMessage(wire) { const packet = JSON.parse(wire); if (packet.request === 1) response = packet; } };
        },
      } };`,
  ...await Promise.all(['privacy', 'frame-map', 'settle', 'page-map', 'page-capture', 'page-input', 'bridge'].map(source)),
  `globalThis.fixture = {
        state, map: lemmaPageMap,
        scope: (revision, ...origins) => ({ top: location.origin, revision, origins, until: time + 60_000 }),
        async request(operation, options) {
          response = null;
          await receive({ request: 1, operation, options });
          return response;
        },
        async commit(snapshot) {
          await receive({ type: 'drive-snapshot', snapshot, commit: true });
          await framePublication;
        },
      };
    })(new URL('${top}/application'), class extends Date { static now() { return time; } });
  }`,
];

async function run(t, testBody) {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><button>Top record</button><iframe id="embed" sandbox src="/frame" width="240" height="100" style="border:0"></iframe>',
    '/frame': '<!doctype html><button>Opaque frame</button>',
  }, scripts);
  await browser.load('/');
  return browser.evaluate(`(async ({ state, map, scope, request, commit }, top, child) => {
    const read = (personalRead, options = {}) => request('read', { scope: 'page', personalRead, ...options });
    ${testBody}
  })(fixture, '${top}', '${child}')`, true);
}

test('a Personal read only asks and pins authenticated children with a matching grant and retires old deltas', async t => {
  const result = await run(t, `
    const limited = scope('1', top, 'https://forms.test');
    const first = await read(limited, { screenshotMarks: true });
    const boxes = await request('frame-boxes', { personalRead: limited });
    const before = state.asks.length;
    const both = scope('2', top, child);
    const full = await read(both, { scope: 'viewport', screenshotMarks: true });
    const other = await read(both);
    const routes = map.publicationRoutes(full.data.id);
    const pinned = await request('read-publish', { snapshot: full.data.id });
    await commit(full.data.id);
    const again = await read(scope('3', top), { sinceLast: other.data.id });
    return { first, boxes, before, full, routes, pinned, again, state,
      pinnedGone: !map.hasSnapshot(full.data.id), ordinaryGone: !map.hasSnapshot(other.data.id),
      newRoutes: map.publicationRoutes(again.data.id) };
  `);
  const { first, boxes, before, full, routes, pinned, again, state } = result;
  assert.equal(before, 0);
  assert.equal(boxes.data[0].origin, null);
  assert.equal(first.data.frames[0].origin, null);
  for (const reply of [first, again]) {
    assert.equal(reply.ok, true);
    assert.equal(reply.data.sinceLast, null);
    assert.ok(reply.data.elements.some(e => e.name === 'Top record'));
    assert.ok(reply.data.elements.some(e => e.role === 'frame' && e.unreadable));
    assert.deepEqual(reply.data.removed, []);
    assert.doesNotMatch(JSON.stringify(reply.data), /Child|forms\.test|child-record/);
  }
  assert.equal(state.asks.length, 2);
  assert.equal(full.data.elements.find(e => e.name === 'Child record').frame, child);
  const list = full.data.elements.find(e => e.name === 'Child list');
  assert.equal(list.value, 'Child value');
  assert.equal(list.options[0].name, 'Child choice');
  assert.equal(routes.length, 1);
  assert.equal(routes[0].origin, child);
  assert.equal(pinned.data, true);
  assert.deepEqual(state.pins, [false, true]);
  assert.equal(result.pinnedGone, true);
  assert.equal(result.ordinaryGone, true);
  assert.deepEqual(result.newRoutes, []);
});

test('Personal grants fail closed at collection and while a child map or provisional pin is in flight', async t => {
  const result = await run(t, `
    const malformed = await read({ ...scope('1', top), origins: child });
    const missingTop = await read(scope('1', child));
    const expired = await read({ ...scope('2', top, child), until: 1 });
    const before = state.asks.length;
    state.expireOn = 'read';
    const late = await read(scope('3', top, child));
    state.expireOn = 'publication';
    const ok = await read(scope('4', top, child));
    const pin = await request('read-publish', { snapshot: ok.data.id });
    await commit(ok.data.id);
    return { malformed, missingTop, expired, before, late, pin, state,
      routes: map.publicationRoutes(ok.data.id) };
  `);
  assert.equal(result.before, 0);
  for (const reply of [result.malformed, result.missingTop, result.expired, result.late]) {
    assert.equal(reply.ok, false);
    assert.equal(reply.data, undefined);
  }
  assert.equal(result.pin.data, false);
  assert.equal(result.routes, null);
  assert.deepEqual(result.state.pins, [false, true]);
});

test('Private frame reads preserve the existing projection with no Personal authority', async t => {
  const result = await run(t, `
    const page = await request('read', { scope: 'page' });
    return { page, state, routes: map.publicationRoutes(page.data.id) };
  `);
  assert.equal(result.page.data.elements.find(e => e.name === 'Child record').frame, child);
  assert.deepEqual(result.state.asks, [{ scope: 'viewport' }]);
  assert.equal(result.routes[0].origin, child);
});

test('a local owner read sees the top once without collecting frames or retaining a map for actions', async t => {
  const result = await run(t, `
    const owner = await read({ ownerTop: true });
    const pin = await request('read-publish', { snapshot: owner.data.id });
    const noGrant = await request('read', { scope: 'page' });
    return { owner, state, pin, noGrant, retained: map.hasSnapshot(owner.data.id) };
  `);
  assert.ok(result.owner.data.elements.some(e => e.name === 'Top record'));
  assert.equal(result.state.asks.length, 0);
  assert.equal(result.pin.data, false);
  assert.equal(result.retained, false);
  assert.equal(result.noGrant.ok, false);
});

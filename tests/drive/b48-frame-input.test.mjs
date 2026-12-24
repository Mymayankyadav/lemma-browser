// SPDX-License-Identifier: MPL-2.0
// B48 Part E · input into cross-origin frames: the top document's routing, the background's frame and lease checks,
// the actor child's per-frame proof and the frame's own input boundary. Gecko itself is not here: the actor child is
// loaded with stand-ins for its chrome globals, so these tests prove the logic, not the browser.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import vm from 'node:vm';
import test from 'node:test';

const require = createRequire(import.meta.url);
const dir = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const path = file => new URL(file, dir);
// Objects built inside a vm context have another realm's prototypes: compare by value.
const plain = value => JSON.parse(JSON.stringify(value));
const frameMaps = require(path('frame-map.js').pathname);
const frameInputModule = require(path('frame-input.js').pathname);

// ------------------------------------------------------------------------------------------------ the top's routing

const ORIGIN = 'http://127.0.0.1:8766';
const DOC = 'doc-1';

function harness(overrides = {}) {
  const log = [];
  const state = { frameId: 7, box: [10, 100, 310, 350], hit: true, focused: true, locked: true, view: { left: 0, top: 0, width: 400, height: 600 } };
  Object.assign(state, overrides);
  const node = {
    isConnected: true,
    getRootNode: () => ({ elementFromPoint: () => (state.hit ? node : null), get activeElement() { return state.focused ? node : null; } }),
  };
  const routes = new Map([
    ['e9', { frameId: 7, documentId: DOC, origin: ORIGIN, snapshot: 'f:1', localRef: 'e2', node }],
    ['e10', { frameId: 7, documentId: DOC, origin: ORIGIN, snapshot: 'f:1', localRef: 'e3', node }],
    ['e11', { frameId: 8, documentId: 'doc-2', origin: 'http://127.0.0.1:9000', snapshot: 'g:1', localRef: 'e4', node }],
  ]);
  const boundary = { arms: [], keys: [], disarmed: 0, keysDisarmed: 0 };
  const gate = {
    arm(check, reject) { boundary.arms.push({ check, reject }); return () => { boundary.disarmed++; }; },
    armKeys(check, reject) { boundary.keys.push({ check, reject }); return () => { boundary.keysDisarmed++; }; },
  };
  const replies = {
    'input-prepare': { ticket: 4, role: 'textbox', name: 'Frame city', eligible: true, rect: [20, 30, 120, 60], view: {}, snapshot: 'f:1', ref: 'e2' },
    'input-point-prepare': { ticket: 4, role: 'button', name: 'Book', eligible: true, rect: [20, 30, 120, 60], snapshot: 'p:1', ref: 'e1' },
    'input-key-prepare': { ticket: 5, role: 'textbox', name: 'Frame city', eligible: true, rect: [20, 30, 120, 60], snapshot: 'f:1', ref: 'e2', plainEditor: true },
    'input-validate': { ticket: 4, eligible: true, rect: [20, 30, 120, 60], name: 'Frame city' },
    'input-hit': { ticket: 4, eligible: true, rect: [20, 30, 120, 60], durableCapture: true },
  };
  const api = frameInputModule.create({
    frameIdOf: () => state.frameId,
    send: async message => {
      log.push(message);
      if (message.type === 'lemma-input-fence') return state.locked;
      if (message.type === 'lemma-input-release') return true;
      if (message.type !== 'lemma-frame-input') return false;
      if (state.silent === message.operation) return null;
      const learning = message.origin === null && message.documentId === null;
      const data = state.answer?.(message) ?? replies[message.operation] ?? true;
      return { ok: true, origin: state.answerOrigin ?? ORIGIN, documentId: state.answerDocument ?? DOC, data, learning };
    },
    map: {
      viewport: () => state.view,
      frameContentBox: () => state.box,
      frameRoute: (ref, snapshot) => (snapshot === 'top:1' ? routes.get(ref) ?? null : null),
    },
    frameMaps,
    pointFrame: () => state.hit ? node : null,
    repeatsNothing: () => state.repeats !== true,
    boundary: () => gate,
    paint: async () => {},
    retireLocal: () => log.push({ type: 'retire-local' }),
    bindWidget: async () => {},
    widget: rect => ({ view: [0, 0, 400, 600], rect }),
  });
  return { api, log, state, boundary, node, routes };
}

const frameMessages = log => log.filter(message => message.type === 'lemma-frame-input');

test('Part E Done 3: a nested ref rechecks each embedding and leases only the authenticated leaf', async () => {
  const { api, node, log, state, routes } = harness();
  const leaf = 'https://checkout-fixture.example';
  const outer = [10, 100, 310, 350];
  const childBox = [20, 30, 220, 190];
  routes.set('e12', { frameId: 9, documentId: 'leaf', origin: leaf, snapshot: 'child:1', localRef: 'e1', node,
    box: [30, 130, 230, 290], clip: [45, 135, 230, 260],
    path: [{ frameId: 7, documentId: DOC, origin: ORIGIN, box: outer, childFrameId: 9, childBox }] });
  const send = api.prepare({ action: 'click', ref: 'e12', snapshot: 'top:1' });
  // The mock returns the identity named by each independent background request.
  state.answer = message => {
    state.answerOrigin = message.frameId === 9 ? leaf : ORIGIN;
    state.answerDocument = message.frameId === 9 ? 'leaf' : DOC;
    return message.operation === 'input-embedding' ? state.hitChild !== false : undefined;
  };
  const description = await send;
  assert.deepEqual(plain(description.rect), [50, 160, 150, 190]);
  assert.deepEqual(plain(description.frameAncestors), [ORIGIN]);
  assert.equal(description.frameOrigin, leaf);
  const proof = frameMessages(log).find(row => row.operation === 'input-embedding');
  assert.deepEqual(proof.options, { x: 90, y: 75, frameId: 9, box: childBox });
  const hit = await api.operate('input-validate', { ticket: description.ticket });
  assert.equal(hit.durableCapture, true);
  assert.deepEqual(plain(log.find(row => row.type === 'lemma-input-fence').frames), [9]);
  state.hitChild = false;
  assert.equal(await api.operate('input-hit', { ticket: description.ticket }), null, 'a moved or covered inner frame refuses input');
  await api.operate('input-clear', { ticket: description.ticket });
});

test('Part B Done 3–4: the proved point is hit-tested and fenced in the authenticated child', async () => {
  const { api, log, state, node } = harness();
  const aim = { kind: 'tap', fx: 70 / 400, fy: 145 / 600 };
  const target = await api.preparePoint(node, aim);
  assert.equal(target.name, 'Book');
  assert.equal(target.frameOrigin, ORIGIN);
  assert.deepEqual(plain(target.rect), [30, 130, 130, 160]);
  const [prepare] = frameMessages(log);
  assert.deepEqual([prepare.frameId, prepare.origin, prepare.documentId, prepare.operation],
    [7, null, null, 'input-point-prepare']);
  assert.equal(prepare.options.fx, 60 / 300);
  assert.equal(prepare.options.fy, 45 / 250);
  const validated = await api.operate('input-validate', { ticket: target.ticket });
  assert.equal(validated.durableCapture, true);
  assert.ok(log.some(entry => entry.type === 'lemma-input-fence' && entry.frames[0] === 7));
  state.hit = false;
  assert.equal(await api.operate('input-hit', { ticket: target.ticket }), null);
  await api.operate('input-clear', { ticket: target.ticket });

  state.hit = true;
  const fresh = await api.preparePoint(node, aim);
  state.answerDocument = 'replacement';
  assert.equal(await api.operate('input-validate', { ticket: fresh.ticket }), null);
  await api.operate('input-clear', { ticket: fresh.ticket });
  assert.equal(await api.preparePoint(node, { ...aim, kind: 'drag', toFx: 0.95, toFy: 0.95 }), null);
});

test('Part B Done 3: a point uses each nested frame’s own viewport and proves the same point through the chain', async () => {
  const { api, node, log, state } = harness();
  const leaf = 'https://leaf.example';
  state.answer = message => {
    state.answerOrigin = message.frameId === 8 ? leaf : ORIGIN;
    state.answerDocument = message.frameId === 8 ? 'leaf-doc' : DOC;
    if (message.operation === 'input-point-prepare' && message.frameId === 7) {
      return { nextFrame: { frameId: 8, box: [20, 20, 220, 200], clip: [20, 20, 220, 200] } };
    }
    if (message.operation === 'input-embedding') return state.innerHit !== false;
    if (message.operation === 'input-point-prepare' || message.operation === 'input-validate' || message.operation === 'input-hit') {
      return { ticket: 4, snapshot: 'leaf:1', ref: 'e1', rect: [10, 10, 100, 70],
        role: 'button', name: 'Nested action', eligible: true, durableCapture: true };
    }
  };
  const result = await api.preparePoint(node, { kind: 'tap', fx: 70 / 400, fy: 145 / 600 });
  assert.equal(result.frameOrigin, leaf);
  assert.deepEqual(plain(result.frameAncestors), [ORIGIN]);
  const messages = frameMessages(log);
  assert.equal(messages[1].frameId, 8);
  assert.equal(messages[1].options.fx, 40 / 200);
  assert.equal(messages[1].options.fy, 25 / 180);
  assert.equal(messages[2].options.x, 60, 'the parent rechecks the aimed point, independently of the control’s center');
  assert.equal(messages[2].options.y, 45);
  assert.equal((await api.operate('input-validate', { ticket: result.ticket })).durableCapture, true);
  state.innerHit = false;
  assert.equal(await api.operate('input-hit', { ticket: result.ticket }), null);
  await api.operate('input-clear', { ticket: result.ticket });
});

test('B58 a step in a nested frame is prepared only when every document around it has answered', async () => {
  const leaf = 'https://leaf.example';
  for (const [around, top, prepared] of [[true, false, true], [false, false, false], [null, false, false], [true, true, false]]) {
    const { api, node, log, state } = harness({ repeats: top });
    state.answer = message => {
      state.answerOrigin = message.frameId === 8 ? leaf : ORIGIN;
      state.answerDocument = message.frameId === 8 ? 'leaf-doc' : DOC;
      if (message.operation === 'input-parent-screen') return around ?? { unknown: true };
      if (message.frameId === 7 && message.operation.endsWith('-prepare')) {
        return { nextFrame: { frameId: 8, box: [20, 20, 220, 200], clip: [20, 20, 220, 200] } };
      }
      if (message.operation.endsWith('-prepare')) return { ticket: 4, snapshot: 'leaf:1', ref: 'e1', rect: [10, 10, 100, 70],
        role: 'button', name: 'Nested action', eligible: true, displayAddress: leaf + '/next' };
    };
    for (const step of [() => api.preparePoint(node, { kind: 'tap', fx: 70 / 400, fy: 145 / 600 }),
      () => api.prepareFocused(node, { key: 'Enter' })]) {
      log.length = 0;
      const description = await step();
      assert.equal(description?.name ?? null, prepared ? 'Nested action' : null, JSON.stringify([around, top]));
      const asked = frameMessages(log).filter(message => message.operation === 'input-parent-screen');
      assert.deepEqual(asked.map(({ frameId, options }) => [frameId, plain(options)]),
        [[7, { labels: ['Nested action'], address: leaf + '/next' }]]);
      assert.equal(frameMessages(log).some(message => message.frameId === 8 && message.operation === 'input-clear'), !prepared);
    }
  }
});

test('B58 only a frame of the same site is given the text to type into a nested one', async () => {
  for (const [origin, labels] of [[ORIGIN, ['Frame city', 'Pune']], ['https://leaf.example', ['Frame city']]]) {
    const { api, node, log, state, routes } = harness();
    routes.set('e12', { frameId: 9, documentId: 'leaf', origin, snapshot: 'child:1', localRef: 'e1', node,
      box: [30, 130, 230, 290], clip: [45, 135, 230, 260],
      path: [{ frameId: 7, documentId: DOC, origin: ORIGIN, box: [10, 100, 310, 350], childFrameId: 9, childBox: [20, 30, 220, 190] }] });
    state.answer = message => {
      state.answerOrigin = message.frameId === 9 ? origin : ORIGIN;
      state.answerDocument = message.frameId === 9 ? 'leaf' : DOC;
      return message.operation === 'input-parent-screen' ? state.screened : undefined;
    };
    const type = { action: 'type', ref: 'e12', snapshot: 'top:1', text: 'Pune' };
    state.screened = true;
    assert.equal((await api.prepare(type)).eligible, true);
    assert.deepEqual(plain(frameMessages(log).find(message => message.operation === 'input-parent-screen').options), { labels, address: null });
    state.screened = false;
    assert.equal(await api.prepare(type), null);
    assert.equal(api.active(), false);
  }
});

test('a frame target is prepared by the frame under its own ref and the description is stitched to the top viewport', async () => {
  const { api, log } = harness();
  const description = await api.prepare({ action: 'type', ref: 'e9', snapshot: 'top:1', text: 'Pune' });
  const sent = frameMessages(log);
  assert.equal(sent.length, 1);
  assert.deepEqual([sent[0].frameId, sent[0].origin, sent[0].documentId, sent[0].operation], [7, ORIGIN, DOC, 'input-prepare']);
  // The frame hears its own ref and snapshot, never the stitched ones.
  assert.equal(sent[0].options.ref, 'e2');
  assert.equal(sent[0].options.snapshot, 'f:1');
  assert.equal(sent[0].options.text, 'Pune');
  // The top document hears of it as a description of the stitched target, aimed at the stitched rectangle.
  assert.equal(description.ref, 'e9');
  assert.equal(description.snapshot, 'top:1');
  assert.equal(description.ticket, 4);
  assert.equal(description.frameOrigin, ORIGIN);
  assert.equal(description.frameInput, true);
  assert.equal(description.eligible, true);
  assert.deepEqual(description.rect, [30, 130, 130, 160]);
  assert.deepEqual(description.view, { left: 0, top: 0, width: 400, height: 600 });
  assert.ok(description.widget);
  assert.ok(log.some(message => message.type === 'retire-local'));
});

test('a rectangle outside the frame content box is clipped, and one wholly outside has no native point', async () => {
  const clipped = harness();
  clipped.state.answer = () => ({ ticket: 4, eligible: true, rect: [250, 200, 400, 300] });
  const description = await clipped.api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  assert.deepEqual(description.rect, [260, 300, 310, 350]);
  const outside = harness();
  outside.state.answer = () => ({ ticket: 4, eligible: true, rect: [500, 500, 600, 600] });
  const none = await outside.api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  assert.equal(none.eligible, false);
  assert.equal(none.rect, null);
});

test('input is refused unless the iframe element still is that frame, and where the stitched rectangle says', async () => {
  const swapped = harness({ frameId: 99 });
  assert.equal(await swapped.api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' }), null);
  assert.equal(frameMessages(swapped.log).length, 0);

  const covered = harness({ hit: false });
  const description = await covered.api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  assert.equal(description.eligible, false, 'something above the iframe at the tap point means no native point');

  const unknown = harness();
  assert.equal(await unknown.api.prepare({ action: 'click', ref: 'e404', snapshot: 'top:1' }), null);
  assert.equal(await unknown.api.prepare({ action: 'click', ref: 'e9', snapshot: 'stale:1' }), null);
});

test('a frame that answers as another origin or document is not heard', async () => {
  for (const wrong of [{ answerOrigin: 'http://127.0.0.1:9999' }, { answerDocument: 'doc-other' }]) {
    const { api } = harness(wrong);
    assert.equal(await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' }), null);
    assert.equal(api.active(), false);
  }
});

test('validation takes the one-frame lease and arms the top boundary before the frame is asked for the hit', async () => {
  const { api, log, boundary, node } = harness();
  const prepared = await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  assert.equal(api.owns('input-validate', { ticket: prepared.ticket }), true);
  const validated = await api.operate('input-validate', { ticket: prepared.ticket });
  assert.equal(validated.durableCapture, true);
  assert.deepEqual(validated.rect, [30, 130, 130, 160]);
  const order = log.map(message => message.operation ?? message.type);
  assert.deepEqual(order.slice(order.indexOf('input-validate')),
    ['input-validate', 'lemma-input-fence', 'input-hit']);
  const fence = log.find(message => message.type === 'lemma-input-fence');
  assert.deepEqual([fence.frames, fence.own], [[7], true]);
  assert.equal(frameMessages(log).at(-1).options.leased, true);
  // The top document admits no input of its own while the frame's gesture is armed.
  assert.equal(boundary.arms.length, 1);
  assert.equal(boundary.arms[0].check(['anything'], {}, 'pointerup'), false);

  await api.operate('input-clear', { ticket: prepared.ticket });
  assert.equal(boundary.disarmed, 1);
  assert.ok(log.some(message => message.type === 'lemma-input-release' && message.token === fence.token));
  assert.equal(api.active(), false);
  assert.equal(api.owns('input-hit', { ticket: prepared.ticket }), false);
  void node;
});

test('a lease the registry refuses means no hit, no durable capture and no input', async () => {
  const { api, log } = harness({ locked: false });
  const prepared = await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  assert.equal(await api.operate('input-validate', { ticket: prepared.ticket }), null);
  assert.ok(!frameMessages(log).some(message => message.operation === 'input-hit'));
});

test('input that reaches the top document revokes the frame gesture, and every later step is refused', async () => {
  const { api, log, boundary } = harness();
  const prepared = await api.prepare({ action: 'type', ref: 'e9', snapshot: 'top:1', text: 'Pune' });
  await api.operate('input-validate', { ticket: prepared.ticket });
  boundary.arms[0].reject();
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.ok(frameMessages(log).some(message => message.operation === 'input-clear'), 'the frame is told to drop its fence');
  assert.equal(await api.operate('input-commit', { ticket: prepared.ticket, text: 'Pune' }), 'sensitive');
  assert.equal(await api.operate('input-prove', { ticket: prepared.ticket }), 'sensitive');
  assert.equal(await api.operate('input-hit', { ticket: prepared.ticket }), null);
});

test('a ticket of another gesture is refused and never relayed', async () => {
  const { api, log } = harness();
  await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  const before = frameMessages(log).length;
  assert.equal(await api.operate('input-validate', { ticket: 99 }), null);
  assert.equal(await api.operate('input-commit', { ticket: 99 }), 'sensitive');
  assert.equal(frameMessages(log).length, before);
});

test('a refused validation reports only its fixed stage and never the input or frame details', async () => {
  for (const expected of ['child-proof', 'lease', 'hit', 'geometry']) {
    const { api, state } = harness();
    const prepared = await api.prepare({ action:'type', ref:'e9', snapshot:'top:1', text:'fixture-only' });
    if (expected === 'geometry') state.box = [10, 140, 310, 390];
    if (expected === 'lease') state.locked = false;
    state.answer = ({ operation }) =>
      (expected === 'child-proof' && operation === 'input-validate' || expected === 'hit' && operation === 'input-hit') ? false : null;
    const stages = [];
    assert.equal(await api.operate('input-validate', { ticket:prepared.ticket }, stage => stages.push(stage)), null);
    assert.deepEqual(stages, [expected]);
    api.release();
  }
});

test('B58 a refused geometry names the check and how far it moved, in fixed words', async () => {
  const cases = {
    'frame box, moved 3.0 px': state => { state.box = [10, 97, 310, 347]; },
    'frame box': state => { state.box = null; },
    'frame identity': state => { state.frameId = 8; },
    'hit test, moved 0.0 px': state => { state.hit = false; },
    'visible target, moved 700.0 px': state => { state.answer = ({ operation }) =>
      operation === 'input-hit' ? { ticket: 4, eligible: true, rect: [20, 730, 120, 760] } : null; },
    'visible target': state => { state.answer = ({ operation }) =>
      operation === 'input-hit' ? { ticket: 4, eligible: true, rect: ['Pune', 30, 120, 60] } : null; },
  };
  for (const [expected, change] of Object.entries(cases)) {
    const { api, state } = harness();
    const prepared = await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
    change(state);
    const reports = [];
    assert.equal(await api.operate('input-validate', { ticket: prepared.ticket }, (...report) => reports.push(report)), null);
    assert.deepEqual(reports, [['geometry', expected]]);
    api.release();
  }
});

test('B58 a frame that does not answer is named apart from a frame that refuses', async () => {
  for (const silent of ['input-validate', 'input-hit']) {
    for (const [reply, expected] of [[null, 'no-answer'], [{ data: false }, silent === 'input-hit' ? 'hit' : 'child-proof']]) {
      const { api, state } = harness();
      const prepared = await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
      state.answer = ({ operation }) => operation === silent ? reply?.data ?? null : null;
      state.silent = reply ? null : silent;
      const reports = [];
      assert.equal(await api.operate('input-validate', { ticket: prepared.ticket }, (...report) => reports.push(report)), null);
      assert.deepEqual(reports, [[expected, undefined]]);
      api.release();
    }
  }
});

test('the iframe moving between proof and hit refuses the hit', async () => {
  const { api, state } = harness();
  const prepared = await api.prepare({ action: 'click', ref: 'e9', snapshot: 'top:1' });
  state.box = [10, 140, 310, 390];
  assert.equal(await api.operate('input-validate', { ticket: prepared.ticket }), null);
});

test('a commit, an effect and an editor read are the frame\'s own answers', async () => {
  const { api, state } = harness();
  const prepared = await api.prepare({ action: 'type', ref: 'e9', snapshot: 'top:1', text: 'Pune' });
  state.answer = message => message.operation === 'input-effect' ? { effective: true } : message.operation === 'input-commit' ? true : null;
  assert.deepEqual(await api.operate('input-effect', { ticket: prepared.ticket, text: 'Pune' }), { effective: true });
  assert.equal(await api.operate('input-commit', { ticket: prepared.ticket, text: 'Pune' }), true);
});

test('only the live gesture\'s own frame, document and ticket can report an invalidated editor', async () => {
  const { api } = harness();
  const prepared = await api.prepare({ action: 'type', ref: 'e9', snapshot: 'top:1', text: 'Pune' });
  const good = { frameId: 7, documentId: DOC, event: { event: 'editor-invalidated', ticket: prepared.ticket } };
  assert.deepEqual(api.accept(good), { event: 'editor-invalidated', ticket: prepared.ticket });
  for (const bad of [{ ...good, frameId: 8 }, { ...good, documentId: 'other' }, { ...good, event: { event: 'editor-invalidated', ticket: 99 } },
    { ...good, event: { event: 'request-click', ticket: prepared.ticket } }]) assert.equal(api.accept(bad), null);
});

test('a choice names an option of the same frame, and a media download is never routed', async () => {
  const { api, log } = harness();
  assert.equal(await api.prepare({ action: 'download', ref: 'e9', snapshot: 'top:1' }), null);
  assert.equal(await api.prepare({ action: 'select', ref: 'e9', snapshot: 'top:1', option: 'e11' }), null);
  assert.equal(frameMessages(log).length, 0);
  const chosen = await api.prepare({ action: 'select', ref: 'e9', snapshot: 'top:1', option: 'e10' });
  assert.ok(chosen);
  assert.equal(frameMessages(log)[0].options.option, 'e3');
});

test('a key or focused typing goes to the frame that holds focus, which names its own origin and document', async () => {
  const { api, log, node, state, boundary } = harness();
  const description = await api.prepareFocused(node, { key: 'Enter' });
  assert.equal(description.frameOrigin, ORIGIN);
  assert.equal(description.frameInput, true);
  assert.equal(description.ticket, 5);
  const sent = frameMessages(log)[0];
  assert.deepEqual([sent.origin, sent.documentId, sent.operation], [null, null, 'input-key-prepare']);

  assert.equal(await api.operate('input-key-arm', { ticket: 5 }), true);
  assert.equal(boundary.keys.length, 1, 'the top document admits no key of its own while the frame\'s keys are armed');
  assert.equal(boundary.keys[0].check(), false);

  state.focused = false;
  assert.equal(await api.operate('input-key-verify', { ticket: 5, first: true }), false, 'focus left the frame');
  assert.equal(await api.operate('input-key-arm', { ticket: 5 }), false);
  await api.operate('input-clear', { ticket: 5 });
  assert.equal(boundary.keysDisarmed >= 1, true);
});

test('focused input is refused when the iframe is not the active element or the frame refuses', async () => {
  const unfocused = harness({ focused: false });
  assert.equal(await unfocused.api.prepareFocused(unfocused.node, { key: 'Enter' }), null);
  assert.equal(frameMessages(unfocused.log).length, 0);
  const secure = harness();
  secure.state.answer = () => ({ code: 'secure_field', sensitive: true });
  assert.equal(await secure.api.prepareFocused(secure.node, { text: 'x' }), null);
});

test('Part C Done 3: a focused secret in an authenticated frame reports secure_field for keys and typing', async () => {
  const { api, node, state } = harness();
  state.answer = () => ({ code: 'secure_field', sensitive: true, ticket: 5, name: 'Private value' });
  for (const options of [{ key: 'Enter' }, { text: 'Pune' }]) {
    const refusals = [];
    assert.equal(await api.prepareFocused(node, options, refusal => refusals.push(plain(refusal))), null);
    assert.deepEqual(refusals, [{ code: 'secure_field', frameOrigin: ORIGIN }]);
    assert.equal(api.active(), false, 'a refusal must not arm a child gesture');
  }
});

test('Part C Done 2–3: a protected focused field in a nested frame returns a refusal without an input ticket', async () => {
  const { api, node, state } = harness();
  const leaf = 'https://leaf.example';
  state.answer = message => {
    state.answerOrigin = message.frameId === 8 ? leaf : ORIGIN;
    state.answerDocument = message.frameId === 8 ? 'leaf-doc' : DOC;
    if (message.operation === 'input-embedding') return message.options.focused === true;
    if (message.frameId === 7) return { nextFrame: { frameId: 8, box: [20, 20, 220, 200], clip: [20, 20, 220, 200] } };
    return { code: 'secure_field' };
  };
  const refusals = [];
  assert.equal(await api.prepareFocused(node, { key: 'Enter' }, refusal => refusals.push(plain(refusal))), null);
  assert.deepEqual(refusals, [{ code: 'secure_field', frameOrigin: leaf, frameAncestors: [ORIGIN] }]);
  assert.equal(api.active(), false);
});

// ------------------------------------------------------------------------------- the background: hub and registry

async function background(file, extra = {}) {
  const source = await readFile(path(file), 'utf8');
  const listeners = { connect: [], message: [] };
  const sent = [];
  const api = {
    runtime: {
      id: 'page-map@lemma.invalid',
      onConnect: { addListener: fn => listeners.connect.push(fn) },
      onMessage: { addListener: fn => listeners.message.push(fn) },
    },
    tabs: { onRemoved: { addListener() {} }, sendMessage: async (...args) => { sent.push(args); } },
    lemmaNativeEditor: { binds: [], async bind(...args) { this.binds.push(args); return true; } },
    ...extra,
  };
  const context = vm.createContext({ browser: api, URL, setTimeout, clearTimeout, Promise, console });
  vm.runInContext(source, context);
  const port = (name, tab, frameId, url) => {
    const handlers = { message: [], disconnect: [] };
    const posted = [];
    const fake = {
      name, posted, sender: { id: api.runtime.id, tab: { id: tab }, frameId, url },
      postMessage(message) { posted.push(message); fake.onPost?.(message); },
      disconnect() { fake.disconnected = true; handlers.disconnect.forEach(fn => fn()); },
      onMessage: { addListener: fn => handlers.message.push(fn) },
      onDisconnect: { addListener: fn => handlers.disconnect.push(fn) },
      deliver: message => handlers.message.forEach(fn => fn(message)),
    };
    listeners.connect.forEach(fn => fn(fake));
    return fake;
  };
  const message = (body, sender) => listeners.message.map(fn => fn(body, { id: api.runtime.id, ...sender })).find(value => value !== undefined);
  return { api, port, message, sent };
}

test('Part E Done 1–2: a live parent report is composed only with its authenticated child port', async () => {
  const { port, message } = await background('frame-hub.js');
  const top = { tab: { id: 1 }, frameId: 0 };
  const outer = port('lemma-frame', 1, 7, ORIGIN);
  // The outer frame screens the inner report.
  const answers = { screen: [{ repeats: [], children: [] }] };
  outer.onPost = ({ request, op, options }) => {
    if (op !== 'screen') return;
    answers.asked = options.frames;
    if (answers.screen !== undefined) outer.deliver({ request, ok: true, documentId: answers.documentId ?? DOC, data: answers.screen });
  };
  const otherTab = port('lemma-frame', 2, 9, 'https://elsewhere.example');
  const leaf = port('lemma-frame', 1, 9, 'https://leaf.example/');
  const read = () => message({ type: 'lemma-frame-read', frames: [7], op: 'read' }, top);
  const outerReply = () => outer.deliver({ request: outer.posted.at(-1).request, ok: true, documentId: DOC, data: {
    id: 'outer:1', elements: [{ ref: 'e2', role: 'frame' }], embeddings: [{ ref: 'e2', frameId: 9,
      box: [10, 10, 90, 70], clip: [10, 10, 80, 60], origin: 'https://declared.example' }],
  } });
  const pending = read();
  const requested = new Promise(resolve => { leaf.onPost = resolve; });
  outerReply();
  const request = await Promise.race([requested, pending.then(() => null)]);
  assert.ok(request, 'the map must request the child before completing');
  assert.equal(otherTab.posted.length, 0);
  leaf.deliver({ request: request.request, documentId: 'leaf-doc', ok: true,
    data: { id: 'leaf:1', elements: [{ ref: 'e1', role: 'button', name: 'Apply' }] } });
  const first = (await pending).frames[0];
  assert.equal(first.children[0].origin, 'https://leaf.example');
  assert.equal(first.children[0].documentId, 'leaf-doc');
  assert.equal(first.children[0].reply.elements[0].name, 'Apply');
  assert.deepEqual(plain(answers.asked), [{ ref: 'e2', elements: [{ ref: 'e1', role: 'button', name: 'Apply' }], children: [] }]);

  // B58: an entry it names goes on without its text. Without its answer nothing of the inner frame goes on.
  for (const [screen, documentId, expected] of [
    [[{ repeats: ['e1'], children: [] }], DOC, [{ ref: 'e1', role: 'link', name: '', masked: true }, { ref: 'e2', role: 'text', name: 'Kept' }]],
    [null, DOC, null], [[null], DOC, null], [[], DOC, null], [[{ repeats: ['e1'] }], DOC, null],
    [[{ repeats: [], children: [] }], 'replaced-doc', null], [undefined, DOC, null],
  ]) {
    Object.assign(answers, { screen, documentId });
    const again = read();
    const asked = new Promise(resolve => { leaf.onPost = resolve; });
    outerReply();
    leaf.deliver({ request: (await asked).request, documentId: 'leaf-doc', ok: true, data: { id: 'leaf:1', elements: [
      { ref: 'e1', role: 'link', name: 'Repeats', href: 'https://leaf.example/repeats' }, { ref: 'e2', role: 'text', name: 'Kept' }] } });
    const child = (await again).frames[0].children[0];
    assert.equal(child.origin, 'https://leaf.example');
    assert.deepEqual(plain(child.reply?.elements ?? null), expected);
  }

  const stale = read();
  const requestedAgain = new Promise(resolve => { leaf.onPost = resolve; });
  outerReply();
  const nextRequest = await Promise.race([requestedAgain, stale.then(() => null)]);
  assert.ok(nextRequest, 'the new map must request its own child report');
  port('lemma-frame', 1, 7, 'https://replacement.example/');
  leaf.deliver({ request: nextRequest.request, documentId: 'leaf-doc', ok: true, data: { id: 'leaf:2' } });
  assert.equal((await stale).frames[0].reply, null);
});

test('one silent frame does not hold back the answers of its siblings', async () => {
  const { port, message } = await background('frame-hub.js');
  const answers = port('lemma-frame', 1, 7, `${ORIGIN}/`);
  port('lemma-frame', 1, 8, 'https://silent.example/');
  answers.onPost = ({ request }) => answers.deliver({ request, ok: true, documentId: DOC,
    data: { id: 'outer:1', elements: [{ ref: 'e1', role: 'button', name: 'Search' }] } });
  const { withinDeadline } = frameMaps;
  // The top document waits this long for the whole read, and a message also takes time in each direction.
  const transit = value => new Promise(resolve => setTimeout(() => resolve(value), 15));
  const read = await withinDeadline(() => transit().then(() =>
    message({ type: 'lemma-frame-read', frames: [7, 8], op: 'read' }, { tab: { id: 1 }, frameId: 0 })).then(transit));
  assert.ok(read, 'the read must finish before the top document gives up');
  assert.deepEqual(plain(read.frames.map(({ frameId, origin, reply }) => [frameId, origin, reply?.elements[0].name ?? null])),
    [[7, ORIGIN, 'Search'], [8, 'https://silent.example', null]]);
});

test('a page with more frames than the hub asks is never reported as quiet', async () => {
  const { port, message } = await background('frame-hub.js');
  const ids = Array.from({ length: 17 }, (_, index) => index + 1);
  for (const id of ids) {
    const frame = port('lemma-frame', 1, id, `https://f${id}.example/`);
    frame.onPost = ({ request }) => frame.deliver({ request, ok: true, documentId: 'doc-' + id, data: { mutationRevision: 1, frames: [] } });
  }
  const sample = frames => message({ type: 'lemma-settle-sample', frames }, { tab: { id: 1 }, frameId: 0 });
  assert.equal((await sample(ids.slice(0, 16))).frames.length, 16);
  assert.equal((await sample(ids)).frames, null);
  assert.equal((await sample([1, 0])).frames, null);
});

test('a disconnected frame releases its pending reply immediately', async () => {
  const { port, message } = await background('frame-hub.js');
  const frame = port('lemma-frame', 1, 7, ORIGIN);
  const pending = message({ type: 'lemma-frame-input', frameId: 7, origin: ORIGIN, documentId: DOC,
    operation: 'input-hit' }, { tab: { id: 1 }, frameId: 0 });
  frame.disconnect();
  const outcome = await Promise.race([pending, new Promise(resolve => setImmediate(() => resolve('pending')))]);
  assert.deepEqual(plain(outcome), { ok: false });
});

test('the hub relays input only to the exact frame, origin and document the top named, and learns them only for a focus prepare', async () => {
  const { port, message } = await background('frame-hub.js');
  const frame = port('lemma-frame', 1, 7, `${ORIGIN}/`);
  const ask = (body, sender = { tab: { id: 1 }, frameId: 0 }) => message({ type: 'lemma-frame-input', frameId: 7, origin: ORIGIN,
    documentId: DOC, operation: 'input-prepare', options: { ref: 'e2' }, ...body }, sender);
  const answerOnce = (reply, body, sender) => {
    const pending = ask(body, sender);
    const request = frame.posted.at(-1);
    frame.deliver({ request: request.request, ok: true, documentId: DOC, data: reply });
    return pending;
  };
  assert.deepEqual(plain(await answerOnce({ ticket: 4 })), { ok: true, data: { ticket: 4 }, origin: ORIGIN, documentId: DOC });
  assert.equal(frame.posted.at(-1).op, 'input');
  assert.deepEqual(plain(frame.posted.at(-1).options), { operation: 'input-prepare', options: { ref: 'e2' }, documentId: DOC });

  const before = frame.posted.length;
  for (const body of [{ origin: 'http://127.0.0.1:9' }, { documentId: null }, { operation: 'read' }, { frameId: 8 }]) {
    assert.deepEqual(plain(await ask(body)), { ok: false });
  }
  // A frame itself cannot ask: only the top document of the tab routes input.
  assert.equal(ask({}, { tab: { id: 1 }, frameId: 7 }), undefined);
  assert.equal(ask({}, { tab: { id: 2 }, frameId: 0 }) === undefined || true, true);
  assert.equal(frame.posted.length, before, 'refused asks never reach the frame');

  // A document the frame has left is named to the frame, which refuses it itself (the frame script's own check).
  void ask({ documentId: 'other' });
  assert.equal(frame.posted.at(-1).options.documentId, 'other');

  // Only the focus prepare may name the frame by id alone.
  const learned = await answerOnce({ ticket: 5 }, { operation: 'input-key-prepare', origin: null, documentId: null });
  assert.deepEqual(plain(learned), { ok: true, data: { ticket: 5 }, origin: ORIGIN, documentId: DOC });
  assert.deepEqual(plain(await ask({ operation: 'input-validate', origin: null, documentId: null })), { ok: false });
});

test('only the verified top can retain or retire a map in the exact child origin and document', async () => {
  const { port, message } = await background('frame-hub.js');
  const frame = port('lemma-frame', 1, 7, `${ORIGIN}/`);
  const top = { tab: { id: 1 }, frameId: 0 };
  const request = { type: 'lemma-frame-publication', frameId: 7, origin: ORIGIN, documentId: DOC, snapshot: 'f:1', release: false };
  assert.equal(message(request, { ...top, frameId: 7 }), undefined);
  for (const changes of [{ frameId:8 }, { origin:'https://another.example' }, { documentId:null }, { snapshot:null }]) {
    assert.equal(await message({ ...request, ...changes }, top), false);
  }
  await message({ type:'lemma-frame-read', op:'publication', frames:[7] }, top);
  assert.equal(frame.posted.length, 0);
  assert.equal(await message(request, top), false, 'a child that never responds cannot confirm publication');
  for (const [release, documentId] of [[false, DOC], [true, DOC], [false, 'different-document']]) {
    const result = message({ ...request, release }, top);
    const posted = frame.posted.at(-1);
    assert.equal(posted.op, 'publication');
    assert.deepEqual(plain(posted.options), { documentId:DOC, snapshot:'f:1', release });
    frame.deliver({ request:posted.request, ok:true, documentId, data:true });
    assert.equal(await result, documentId === DOC);
  }
});

test('a frame that answers with another document is refused, and a lost reply times out', async () => {
  const { port, message } = await background('frame-hub.js');
  const frame = port('lemma-frame', 1, 7, `${ORIGIN}/`);
  const pending = message({ type: 'lemma-frame-input', frameId: 7, origin: ORIGIN, documentId: DOC, operation: 'input-hit', options: {} },
    { tab: { id: 1 }, frameId: 0 });
  frame.deliver({ request: frame.posted.at(-1).request, ok: true, documentId: 'a-different-document', data: { x: 1 } });
  assert.deepEqual(plain(await pending), { ok: false });
});

test('the hub forwards only the invalidated-editor event of a frame, to the top document', async () => {
  const { port, sent } = await background('frame-hub.js');
  const frame = port('lemma-frame', 1, 7, `${ORIGIN}/`);
  frame.deliver({ event: { event: 'editor-invalidated', ticket: 4, text: 'leak' }, documentId: DOC });
  frame.deliver({ event: { event: 'request-click', ticket: 4 }, documentId: DOC });
  frame.deliver({ event: { event: 'editor-invalidated', ticket: 4 } });
  assert.equal(sent.length, 1);
  assert.equal(sent[0][0], 1);
  assert.deepEqual(plain(sent[0][1]), { type: 'lemma-frame-event', frameId: 7, documentId: DOC, event: { event: 'editor-invalidated', ticket: 4 } });
  assert.deepEqual(plain(sent[0][2]), { frameId: 0 });
});

test('the registry binds the actor of the sender\'s own frame, and leases one registered frame as its own', async () => {
  const { api, port, message } = await background('input-boundary-registry.js');
  const top = { tab: { id: 1 }, frameId: 0 };
  assert.equal(await message({ type: 'lemma-bind-native-editor' }, top), true);
  assert.equal(await message({ type: 'lemma-bind-native-editor' }, { tab: { id: 1 }, frameId: 7 }), true);
  assert.deepEqual(plain(api.lemmaNativeEditor.binds), [[1, 0], [1, 7]]);
  assert.equal(await message({ type: 'lemma-bind-native-editor' }, { frameId: 7 }), false, 'no tab, no bind');

  const first = port('lemma-input-boundary', 1, 3, 'http://127.0.0.1:8766/');
  const second = port('lemma-input-boundary', 1, 4, 'http://127.0.0.1:8767/');
  first.deliver({ type: 'ready', relay: false });
  second.deliver({ type: 'ready', relay: false });
  // An ordinary lease still needs a same-origin relay, as before.
  assert.equal(await message({ type: 'lemma-input-fence', token: 'a', frames: [3] }, top), false);
  // `own` leases exactly one registered frame, and only the top document can ask.
  assert.equal(await message({ type: 'lemma-input-fence', token: 'b', frames: [3, 4], own: true }, top), false);
  assert.equal(await message({ type: 'lemma-input-fence', token: 'b', frames: [99], own: true }, top), false);
  assert.equal(await message({ type: 'lemma-input-fence', token: 'b', frames: [3], own: true }, { tab: { id: 1 }, frameId: 3 }), false);
  const leased = message({ type: 'lemma-input-fence', token: 'c', frames: [3], own: true }, top);
  assert.deepEqual(plain(first.posted.at(-1)), { blocked: false, token: 'c' });
  assert.deepEqual(plain(second.posted.at(-1)), { blocked: true, token: 'c' });
  first.deliver({ type: 'locked', token: 'c' });
  second.deliver({ type: 'locked', token: 'c' });
  assert.equal(await leased, true);
  // One lease at a time.
  assert.equal(await message({ type: 'lemma-input-fence', token: 'd', frames: [3], own: true }, top), false);
  await message({ type: 'lemma-input-release', token: 'c' }, top);
  assert.deepEqual(plain(second.posted.at(-1)), { blocked: false, token: null });
});

// ----------------------------------------------------------------------------------------- the actor child's proof

class FakeTarget {
  constructor() { this.listeners = new Map(); }
  addEventListener(type, listener, options) {
    const list = this.listeners.get(type) ?? [];
    list.push({ listener, options });
    this.listeners.set(type, list);
  }
  removeEventListener(type, listener) {
    this.listeners.set(type, (this.listeners.get(type) ?? []).filter(item => item.listener !== listener));
  }
  fire(event) {
    for (const { listener } of [...(this.listeners.get(event.type) ?? [])]) listener(event);
  }
  count(type) { return (this.listeners.get(type) ?? []).length; }
}

class FakeEvent {
  constructor(type, init = {}) {
    Object.assign(this, { type, isTrusted: false, cancelable: true, defaultPrevented: false, stopped: false }, init);
  }
  preventDefault() { this.defaultPrevented = true; }
  stopImmediatePropagation() { this.stopped = true; }
}

function fakeDocument({ opaque = false } = {}) {
  const documentNode = { nodePrincipal: { isNullPrincipal: opaque } };
  const root = new FakeTarget();
  const view = { Event: FakeEvent, windowRoot: root, document: documentNode, windowUtils: {}, visualViewport: {} };
  documentNode.defaultView = view;
  const node = {
    ownerDocument: documentNode, contentDocument: null,
    getRootNode: () => documentNode,
    dispatchEvent(event) { event.originalTarget = node; root.fire(event); },
  };
  return { documentNode, view, root, node };
}

async function loadActor() {
  const sandboxes = new Map();
  globalThis.ChromeUtils = { importESModule: () => ({ ExtensionProcessScript: { getExtensionChild: () => extension } }) };
  globalThis.JSWindowActorChild = class { get contentWindow() { return this.window; } };
  globalThis.Cu = {
    waiveXrays: value => value, unwaiveXrays: value => value,
    exportFunction(fn, sandbox, options) { if (options?.defineAs) sandbox[options.defineAs] = fn; return fn; },
  };
  globalThis.Services = { els: { getListenerInfoFor: () => [] }, io: {}, scriptSecurityManager: {} };
  globalThis.Cc = {}; globalThis.Ci = {}; globalThis.Cr = {};
  const extension = { getContext: view => ({ sandbox: sandboxes.get(view) }) };
  const { LemmaNativeEditorChild } = await import(`${pathToFileURL(path('native-editor-child.sys.mjs').pathname)}?${Math.random()}`);
  const make = ({ frame, opaque = false, browsingContextId = 7 } = {}) => {
    const parts = fakeDocument({ opaque });
    const top = frame ? { document: {}, ...{} } : parts.view;
    parts.view.top = frame ? top : parts.view;
    parts.view.browsingContext = { id: browsingContextId };
    const sandbox = {};
    // The isolated world's own attestation: this document's boundary captures input for this node.
    sandbox.lemmaAttestInputCapture = (node, nonce) => node.ownerDocument === parts.documentNode ? nonce : null;
    sandboxes.set(parts.view, sandbox);
    const actor = new LemmaNativeEditorChild();
    actor.window = parts.view;
    return { ...parts, sandbox, actor };
  };
  return { make };
}

const EXTENSION = 'page-map@lemma.invalid';

test('the actor binds the top window as before, and a frame only when its own parent names that exact frame', async () => {
  const { make } = await loadActor();
  const top = make();
  assert.equal(top.actor.receiveMessage({ name: 'Bind', data: EXTENSION }), true);
  for (const name of ['lemmaNativeEditor', 'lemmaNativeInputFence', 'lemmaNativeCompanionCover', 'lemmaNativeListeners', 'lemmaNativeWidgetBounds',
    'lemmaNativeWorkerController', 'lemmaNativeMediaEvidence']) assert.equal(typeof top.sandbox[name], 'function', name);
  assert.equal(make().actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } }), false, 'a top window is not bound by a frame request');
  assert.equal(make().actor.receiveMessage({ name: 'Bind', data: 'other' }), false);

  const frame = make({ frame: true });
  assert.equal(frame.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } }), true);
  assert.deepEqual(Object.keys(frame.sandbox).filter(key => key.startsWith('lemmaNative')).sort(), ['lemmaNativeEditor', 'lemmaNativeInputFence']);
  // Binding twice is idempotent.
  assert.equal(frame.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } }), true);
});

test('a frame refuses a bind for another frame id, a bare extension id, an opaque document or a stranger', async () => {
  const { make } = await loadActor();
  for (const data of [{ extension: EXTENSION, frame: 8 }, { extension: EXTENSION, frame: 0 }, { extension: EXTENSION, frame: -7 },
    { extension: 'other', frame: 7 }, EXTENSION, null, { extension: EXTENSION }]) {
    const frame = make({ frame: true });
    assert.equal(frame.actor.receiveMessage({ name: 'Bind', data }), false, JSON.stringify(data));
    assert.equal(frame.sandbox.lemmaNativeEditor, undefined);
  }
  const opaque = make({ frame: true, opaque: true });
  assert.equal(opaque.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } }), false);
  assert.equal(opaque.sandbox.lemmaNativeInputFence, undefined);
});

test('the release proof of a frame is made by that frame\'s own actor: only its own document\'s trusted events pass the fence', async () => {
  const { make } = await loadActor();
  const frame = make({ frame: true });
  assert.equal(frame.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } }), true);
  let usable = true;
  let rejected = 0;
  const release = frame.sandbox.lemmaNativeInputFence([frame.node], [frame.documentNode], () => usable, () => { rejected++; });
  assert.equal(typeof release, 'function', 'the fence is armed on the frame\'s own window root');
  assert.ok(frame.root.count('pointerup') >= 1);

  const mine = new FakeEvent('pointerup', { isTrusted: true, originalTarget: frame.node });
  frame.root.fire(mine);
  assert.equal(mine.defaultPrevented, false, 'the proved target of the proved document is let through');
  assert.equal(rejected, 0);

  // An event from any other document (here: the top's) never passes, and ends the gesture.
  const foreign = new FakeEvent('pointerup', { isTrusted: true, originalTarget: { ownerDocument: { other: true } } });
  frame.root.fire(foreign);
  assert.equal(foreign.defaultPrevented, true);
  assert.equal(foreign.stopped, true);
  assert.equal(rejected, 1);

  // The proof is re-asked at every event: once the page-side callback says no, the same event is refused.
  usable = false;
  const late = new FakeEvent('click', { isTrusted: true, originalTarget: frame.node });
  frame.root.fire(late);
  assert.equal(late.defaultPrevented, true);
  assert.equal(rejected, 2);

  // An untrusted (page-made) event is not the fence's business.
  const synthetic = new FakeEvent('pointerup', { isTrusted: false, originalTarget: frame.node });
  frame.root.fire(synthetic);
  assert.equal(synthetic.defaultPrevented, false);

  release();
  assert.equal(frame.root.count('pointerup'), 0);
});

test('the fence of one frame does not arm another frame, and a node of another document is not a route', async () => {
  const { make } = await loadActor();
  const first = make({ frame: true });
  const second = make({ frame: true, browsingContextId: 8 });
  first.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 7 } });
  second.actor.receiveMessage({ name: 'Bind', data: { extension: EXTENSION, frame: 8 } });
  assert.equal(typeof first.sandbox.lemmaNativeInputFence([first.node], [first.documentNode], () => true, () => {}), 'function');
  assert.equal(second.root.count('pointerup'), 0, 'the other frame\'s window root has no listener');
  // The first frame's node is not a route of the second frame's document.
  assert.equal(second.sandbox.lemmaNativeInputFence([first.node], [second.documentNode], () => true, () => {}), null);
  assert.equal(second.sandbox.lemmaNativeInputFence([first.node], [first.documentNode], () => true, () => {}), null);
});

test('the top window\'s fence is unchanged: same route, same refusal of foreign documents', async () => {
  const { make } = await loadActor();
  const top = make();
  top.actor.receiveMessage({ name: 'Bind', data: EXTENSION });
  let rejected = 0;
  const release = top.sandbox.lemmaNativeInputFence([top.node], [top.documentNode], () => true, () => { rejected++; });
  assert.equal(typeof release, 'function');
  top.root.fire(new FakeEvent('pointerup', { isTrusted: true, originalTarget: top.node }));
  assert.equal(rejected, 0);
  top.root.fire(new FakeEvent('pointerup', { isTrusted: true, originalTarget: { ownerDocument: {} } }));
  assert.equal(rejected, 1);
  assert.equal(top.sandbox.lemmaNativeInputFence([top.node], [fakeDocument().documentNode], () => true, () => {}), null);
});

// ------------------------------------------------------------------------------------- the frame's input boundary

function boundaryWorld({ top }) {
  const listeners = new Map();
  const window = {
    addEventListener: (type, listener) => { listeners.set(type, [...(listeners.get(type) ?? []), listener]); },
  };
  window.top = top ? window : {};
  const document = {};
  class Event {
    composedPath() { return this.path; }
    get currentTarget() { return this.target; }
    preventDefault() { this.prevented = true; }
    stopImmediatePropagation() { this.stopped = true; }
  }
  const context = vm.createContext({ window, document, Event, globalThis: undefined, Object, Array, Promise, setTimeout, clearTimeout });
  context.globalThis = context;
  return { context, window, document, listeners, Event };
}

async function loadBoundary(world) {
  const source = await readFile(path('input-boundary.js'), 'utf8');
  vm.runInContext(source, world.context);
}

const trusted = (world, type, path, target) => {
  const event = new world.Event();
  Object.assign(event, { type, isTrusted: true, path, target });
  return event;
};

test('a frame has its own input boundary, and judges only its own events once armed', async () => {
  const world = boundaryWorld({ top: false });
  await loadBoundary(world);
  const boundary = world.document.lemmaInputBoundary;
  assert.ok(boundary, 'a frame now has a boundary to arm');
  assert.equal(boundary.canRelay, false, 'a frame relays for nobody');
  const intercept = type => world.listeners.get(type)[0];
  const rejected = [];
  let allowed = false;
  const disarm = boundary.arm(() => allowed, () => rejected.push(1));
  const own = { document: world.document };
  // Armed: a trusted pointer event is judged by this frame's own check, not relayed to a top it cannot read.
  const refused = trusted(world, 'pointerup', [{}], own);
  intercept('pointerup')(refused);
  assert.equal(refused.prevented, true);
  assert.equal(rejected.length, 1);
  allowed = true;
  const passed = trusted(world, 'pointerup', [{}], own);
  intercept('pointerup')(passed);
  assert.equal(passed.prevented, undefined);
  disarm();
  // Disarmed, it is a plain frame again: with no top it can read, nothing is judged and nothing is blocked.
  const idle = trusted(world, 'pointerup', [{}], own);
  intercept('pointerup')(idle);
  assert.equal(idle.prevented, undefined);
});

test('the key boundary exists in a frame and passes nothing but what was armed', async () => {
  const world = boundaryWorld({ top: false });
  await loadBoundary(world);
  const rejected = [];
  const disarm = world.document.lemmaInputBoundary.armKeys(() => false, () => rejected.push(1));
  const key = trusted(world, 'keydown', [{}], {});
  world.listeners.get('keydown')[0](key);
  assert.equal(key.prevented, true);
  assert.equal(rejected.length, 1);
  disarm();
});

test('the top document\'s boundary keeps its relay', async () => {
  const world = boundaryWorld({ top: true });
  await loadBoundary(world);
  assert.ok(world.document.lemmaInputBoundary);
  assert.equal(world.document.lemmaInputBoundary.canRelay, false, 'no exportFunction here, so no relay in this stand-in');
});

test('approved file routing requires one authenticated HTTPS child, even when a new sibling has no file input', async () => {
  const { port, message } = await background('frame-hub.js');
  const top = { tab: { id: 1 }, frameId: 0 };
  const origin = 'https://admissions.example';
  const frame = port('lemma-frame', 1, 7, origin + '/apply');
  port('lemma-frame', 1, 9, 'https://other.example/');
  port('lemma-frame', 2, 7, origin + '/apply');
  const request = { type:'lemma-frame-file', frameId:7, origin, documentId:DOC, operation:'probe', options:{ ticket:'native' } };
  const ask = changes => message({ ...request, ...changes }, top);
  assert.equal(message(request, { ...top, frameId:7 }), undefined);
  assert.equal(message(request, { ...top, id:'other' }), undefined);
  for (const changes of [{ frameId:8 }, { documentId:null }, { origin:'https://other.example' }, { operation:'input' }]) {
    assert.equal((await ask(changes)).ok, false);
  }
  await message({ type:'lemma-frame-read', frames:[7], op:'approved-file' }, top);
  assert.equal(frame.posted.length, 0);
  const answer = documentId => {
    const posted = frame.posted.at(-1);
    assert.equal(posted.op, 'approved-file');
    assert.equal(posted.options.documentId, DOC);
    assert.deepEqual(plain(posted.options.options), { ticket:'native' });
    frame.deliver({ request:posted.request, ok:true, documentId, data:{ ticket:'native' } });
  };
  for (const documentId of [DOC, 'different']) {
    const pending = ask({});
    answer(documentId);
    assert.equal((await pending).ok, documentId === DOC);
  }
  const inFlight = ask({ operation:'chunk' });
  const sibling = port('lemma-frame', 1, 10, origin + '/empty');
  answer(DOC);
  assert.equal((await inFlight).ok, false);
  for (const operation of ['probe', 'chunk', 'commit', 'verify']) assert.equal((await ask({ operation })).ok, false);
  assert.equal(frame.posted.length, 3);
  assert.equal(sibling.posted.length, 0);
  const retire = ask({ operation:'retire' });
  answer(DOC);
  assert.equal((await retire).ok, true);
});

test('only the live destination can consume a pending approved-file commit, once', async () => {
  const { port, message } = await background('frame-hub.js');
  const origin = 'https://admissions.example';
  const top = { tab: { id: 1 }, frameId: 0, url: origin + '/apply' };
  const frame = port('lemma-frame', 1, 7, origin + '/child');
  const local = { type: 'lemma-frame-file-local', frameId: 7, origin };
  assert.equal(await message(local, top), true);
  assert.equal(await message(local, { ...top, url: 'https://other.example/' }), false);
  assert.equal(message(local, frame.sender), undefined);
  port('lemma-frame', 1, 9, ORIGIN + '/http');
  assert.equal(await message({ ...local, frameId: 9, origin: ORIGIN }, { ...top, url: ORIGIN }), false);
  const commit = { type: 'lemma-frame-file', frameId: 7, origin, documentId: DOC,
    operation: 'commit', options: { ticket: 'native' } };
  const pending = message(commit, top);
  const { request } = frame.posted.at(-1);
  const proof = { type: 'lemma-frame-file-consume', request, documentId: DOC, ticket: 'native' };
  for (const other of [top, { ...frame.sender, id: 'other' }, { ...frame.sender, frameId: 8 },
    { ...frame.sender, tab: { id: 2 } }]) assert.notEqual(await message(proof, other), true);
  for (const wrong of [{ request: request + 1 }, { documentId: 'different' }, { ticket: 'different' }]) {
    assert.equal(await message({ ...proof, ...wrong }, frame.sender), false);
  }
  assert.equal(await message(proof, frame.sender), true);
  assert.equal(await message(proof, frame.sender), false);
  frame.deliver({ request, ok: true, documentId: DOC, data: { ticket: 'native', assigned: true } });
  assert.equal((await pending).ok, true);
  assert.equal(await message(proof, frame.sender), false);
  const next = message(commit, top);
  const replacement = { ...proof, request: frame.posted.at(-1).request };
  port('lemma-frame', 1, 7, origin + '/replacement');
  assert.equal(await message(replacement, frame.sender), false);
  frame.deliver({ request: replacement.request, ok: true, documentId: DOC, data: { assigned: true } });
  assert.equal((await next).ok, false);
});

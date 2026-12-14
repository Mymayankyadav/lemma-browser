// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const module = { exports: {} };
const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/frame-map.js', import.meta.url), 'utf8');
runInNewContext(source, { module, URL, Set, Map, setTimeout, clearTimeout });
const { stageFrame, offsetRect, unreadable, withinDeadline } = module.exports;
// JSON round trip normalizes arrays and records from the isolated script realm.
const plain = value => JSON.parse(JSON.stringify(value));

const origin = 'https://widget.example';
const base = {
  origin, frameId: 7, documentId: 'document-a', snapshot: 'snapshot-a',
  contentBox: [100, 200, 300, 400],
  elements: [{ ref: 'e1', role: 'button', name: 'Search', rect: [10, 20, 80, 40] },
    { ref: 'e2', role: 'select', name: 'Day', options: [{ ref: 'e3', name: 'Monday' }] }],
};

test('frame refs and option refs share the top allocator, with projected rectangles', () => {
  let next = 2;
  const reserved = new Set(['e1', 'e2']);
  const allocate = () => 'e' + (++next);
  const a = stageFrame({ ...base, allocate, reserved });
  assert.ok(a);
  for (const ref of a.bindings.keys()) reserved.add(ref);
  const b = stageFrame({ ...base, frameId: 8, documentId: 'document-b', allocate, reserved });
  assert.ok(b);
  assert.deepEqual(plain(a.entries), [
    { ref: 'e3', role: 'button', name: 'Search', rect: [110, 220, 180, 240], frame: origin },
    { ref: 'e4', role: 'select', name: 'Day', options: [{ ref: 'e5', name: 'Monday' }], frame: origin },
  ]);
  assert.deepEqual([...b.bindings.keys()], ['e6', 'e7', 'e8']);
  assert.deepEqual(plain(a.bindings.get('e5')), {
    frameId: 7, documentId: 'document-a', origin, snapshot: 'snapshot-a', localRef: 'e3',
  });
  assert.equal(base.elements[0].ref, 'e1');
  assert.deepEqual(base.elements[0].rect, [10, 20, 80, 40]);
});

test('projection clips at the proven content edge and omits wholly hidden targets', () => {
  assert.deepEqual(plain(offsetRect([-20, 10, 20, 250], base.contentBox)), [100, 210, 120, 400]);
  assert.equal(offsetRect([201, 5, 250, 20], base.contentBox), null);
  assert.equal(offsetRect([0, 0, Infinity, 20], base.contentBox), null);
  assert.equal(offsetRect([0, 0, 20, 20], [100, 200, 99, 400]), null);
});

test('ambiguous refs, nested origins and unproved origins refuse the entire subtree', () => {
  let next = 10;
  const options = { ...base, allocate: () => 'e' + (++next), reserved: new Set(['e1']) };
  assert.equal(stageFrame({ ...options, allocate: () => 'e1' }), null);
  assert.equal(stageFrame({ ...options, elements: [{ ref: 'e1' }, { ref: 'e1' }] }), null);
  assert.equal(stageFrame({ ...options, elements: [{ ref: 'e1', role: 'frame' }] }), null);
  assert.equal(stageFrame({ ...options, origin: 'https://widget.example/secret' }), null);
  assert.equal(stageFrame({ ...options, frameId: 0 }), null);
});

test('unreadable frame has no children or ref and never exposes an unproved address', async () => {
  assert.equal(await withinDeadline(() => new Promise(() => {}), 5), null);
  assert.equal(await withinDeadline(() => { throw new Error('disconnected'); }), null);
  assert.equal(await withinDeadline(() => 1, 301), null);
  assert.equal(await withinDeadline(() => Promise.resolve('screened')), 'screened');
  assert.deepEqual(plain(unreadable(origin)), {
    kind: 'frame', role: 'frame', label: origin + ' (not readable)', name: origin + ' (not readable)',
  });
  assert.equal(unreadable('https://widget.example/secret').label, 'Frame (not readable)');
});

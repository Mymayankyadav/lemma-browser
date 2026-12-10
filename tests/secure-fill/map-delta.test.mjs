// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext } from 'node:vm';

const source = path => readFile(new URL(path, import.meta.url), 'utf8');
const [originalMap, fields, secureInput, overrides] = await Promise.all([
  source('../../guard-extension/pagemap/lemma-page-map/page-map.js'),
  source('../../secure-fill/web/fill-fields.js'),
  source('../../secure-fill/web/secure-input.js'),
  source('../../secure-fill/page-map-overrides.json').then(JSON.parse),
]);
let bundledMap = originalMap;
for (const [before, after] of Object.entries(overrides['page-map.js'])) {
  assert.equal(bundledMap.split(before).length, 2);
  bundledMap = bundledMap.replace(before, () => after);
}
// Use the production snapshot builder and serializer. Only DOM/paint discovery
// is supplied by the fixture; classification, snapshots and deltas run unchanged.
const readMap = bundledMap.slice(bundledMap.indexOf('  function readMap('),
  bundledMap.indexOf('  function matchesCredentialSnapshot('));
const tokens = bundledMap.slice(bundledMap.indexOf('  function tokens('),
  bundledMap.indexOf('  function isHidden('));

function fixture(asynchronous = false) {
  const field = {
    localName: 'input', type: 'password', inputMode: 'numeric', pattern: '', maxLength: -1,
    labels: [], getAttribute: name => name === 'aria-label' ? 'Verification code' : null,
  };
  const item = { node: field, role: 'textbox', frames: [] };
  const snapshots = new Map();
  const location = new URL('https://fixture.invalid/sign-in');
  const pagePrivacy = {
    MASK: '••••', sensitive: () => true, declaredAutocomplete: () => [], referencedLabels: () => [],
    plain: value => value ?? '', safeUrl: value => value, clean: value => value,
  };
  const context = createContext({
    crypto: webcrypto, TextEncoder, Node: { TEXT_NODE: 3 }, location, pagePrivacy,
    document: { documentElement: field, title: 'Synthetic sign-in' },
    glyphInk: new Map(), snapshots, MAX_SNAPSHOTS: 8, MAX_TOKENS: 6000,
    currentTarget: (ref, id) => snapshots.get(id)?.targets.get(ref),
    credentialState: () => ({ secrets: [], historyRevision: 0, liveRevision: 0 }),
    scan: () => ({ nodes: [item], hiddenTextRemoved: true, limited: false }),
    renderedRuns: () => ({}), viewport: () => ({}), mappedItems: nodes => nodes,
    visiblePageRect: () => [0, 0, 80, 32], viewportRect: () => [0, 0, 80, 32],
    describe: () => ({ ref: 'e1', role: 'textbox', type: 'password', name: 'Sensitive field', value: '••••' }),
    lemmaPageInput: { handle() {}, retire() {} },
  });
  runInContext(`${fields}\n${tokens}\n${readMap}
    const encoder = new TextEncoder();
    const documentId = 'fixture-map';
    let sequence = 0;
    const lemmaPageMap = { currentTarget, read: ${asynchronous
      ? 'options => Promise.resolve().then(() => readMap(options))' : 'readMap'} };
    ${secureInput}
  `, context);
  return {
    field,
    read: options => runInContext(`lemmaPageMap.read(${JSON.stringify({ scope: 'page', secureFill: true, ...options })})`, context)
      .then(map => JSON.parse(JSON.stringify(map))),
  };
}

for (const asynchronous of [false, true]) {
  test(`secure classification changes survive snapshot deltas (${asynchronous ? 'async' : 'sync'} map)`, async () => {
    const { field, read } = fixture(asynchronous);
    let previous = await read();
    assert.equal(previous.elements[0].name, 'One-time code');
    for (const [mode, name] of [['text', 'Password field'], ['numeric', 'One-time code']]) {
      field.inputMode = mode;
      const delta = await read({ sinceLast: previous.id });
      assert.equal(delta.sinceLast, previous.id);
      assert.equal(delta.elements.length, 1, 'the changed credential must appear in the delta');
      assert.equal(delta.elements[0].name, name);
      assert.equal(delta.elements[0].value, '••••');
      assert.deepEqual(delta.elements, (await read()).elements);
      const unchanged = await read({ sinceLast: delta.id });
      assert.deepEqual(unchanged.elements, [], 'the stored baseline contains the published label');
      previous = unchanged;
    }
  });
}

test('secure classification remains opt-in when snapshots switch read modes', async () => {
  const { read } = fixture();
  const ordinary = await read({ secureFill: false });
  assert.equal(ordinary.elements[0].name, 'Sensitive field');
  const enabled = await read({ sinceLast: ordinary.id });
  assert.equal(enabled.elements[0]?.name, 'One-time code');
  const disabled = await read({ secureFill: false, sinceLast: enabled.id });
  assert.equal(disabled.elements[0]?.name, 'Sensitive field');
});

// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/privacy.js', import.meta.url), 'utf8');
class Node { get ownerDocument() { return null; } }
class Element {}
const privacy = runInNewContext(source + '\npagePrivacy', { Node, Element, URL });
const knownCode = new Set(privacy.secretValues({ localName: 'input', type: 'text', value: '381642' }));

test('known numeric credentials match display spaces, dashes and compatibility digits', () => {
  for (const display of ['381642', '381 642', '381\u202f642', '381\u2009642', '381-642',
    '381\u2011642', '381\u2013642', '381\u2212642', '３８１－６４２', '𝟛𝟠𝟙‑𝟞𝟜𝟚', '38\u200d1-642', '3-81 – 64-2']) {
    const value = `Café ${display} → next`;
    assert.equal(privacy.clean(value, knownCode), 'Café •••• → next', display);
    assert.equal(privacy.containsCredential(value, knownCode), true, display);
  }
});

test('a grouped discovered PIN matches compact digits while unrelated short numbers stay visible', () => {
  const pins = new Set(privacy.secretValues({ localName: 'input', type: 'text', value: '38\u202f1642' }));
  assert.equal(privacy.clean('Order 12 381642 uses 42', pins), 'Order 12 •••• uses 42');
  assert.equal(privacy.containsCredential('381642', pins), true);
  for (const value of ['381', '642', '381-643', '381/642', '351642', 'Section 5 · Shelf 900']) {
    assert.equal(privacy.clean(value, pins), value);
    assert.equal(privacy.containsCredential(value, pins), false);
  }
  assert.equal(privacy.clean('381 642', ['']), '381 642');
  assert.equal(privacy.containsCredential('381 642', ['']), false);
  assert.equal(privacy.containsCredential('', ['']), false);
});

test('grouped numeric masks preserve exact password matching and cover overlaps', () => {
  const secrets = ['Forest-Key', 'prefix381', '381642'];
  assert.equal(privacy.clean('Forest Key forest-key 381-643', secrets), 'Forest Key forest-key 381-643');
  assert.equal(privacy.containsCredential('Forest Key forest-key 381-643', secrets), false);
  assert.equal(privacy.containsCredential('381642', ['381642-']), false);
  assert.equal(privacy.containsCredential('381642-', ['381642-']), true);
  assert.equal(privacy.clean('Forest-Key and prefix381 642', secrets), '•••• and ••••');
  assert.equal(privacy.containsCredential('Forest-Key', secrets), true);
  assert.equal(privacy.clean('1111 381 642 2222', secrets), '••••');
});

test('credential URL screening refuses display grouping after percent decoding', () => {
  assert.equal(privacy.safeUrl('https://fixture.test/items/381%E2%80%91642', null, knownCode), null);
  assert.equal(privacy.safeUrl('https://fixture.test/items/381-643', null, knownCode), 'https://fixture.test/items/381-643');
});

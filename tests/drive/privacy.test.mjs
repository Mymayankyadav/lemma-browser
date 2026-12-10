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

test('known codes match decimal values across scripts and mask the original display span', () => {
  const adlamCode = '\u{1e951}\u{1e952}–\u{1e953}\u{1e954}–\u{1e955}\u{1e956}';
  const nearby = '١٢–٣٤–٥٧';
  for (const discovered of ['123456', '١٢ ٣٤–٥٦', adlamCode]) {
    const secrets = new Set(privacy.secretValues({ localName: 'input', type: 'text', value: discovered }));
    for (const display of ['123456', '١٢–٣٤–٥٦', '۱۲‑۳۴‑۵۶', '१२ ३४ ५६', '১২—৩৪—৫৬', adlamCode,
      '١2\u202f३４‑𝟝6', '⑫–٣٤–٥٦']) {
      const text = `Café ${display} · Shelf ${nearby}`;
      assert.equal(privacy.clean(text, secrets), `Café •••• · Shelf ${nearby}`, `${discovered} → ${display}`);
      assert.equal(privacy.containsCredential(text, secrets), true, `${discovered} → ${display}`);
    }
    for (const ordinary of [nearby, '١٢٣', '١٢/٣٤/٥٦']) {
      assert.equal(privacy.clean(ordinary, secrets), ordinary);
      assert.equal(privacy.containsCredential(ordinary, secrets), false);
    }
  }
  assert.equal(privacy.clean(`Shelf \u{1e959}${adlamCode}\u{1e958}`, ['123456']), 'Shelf \u{1e959}••••\u{1e958}');
  assert.equal(privacy.clean('Shelf ١٢–٣٤–٥٦'), 'Shelf ١٢–٣٤–٥٦');
  assert.equal(privacy.containsCredential('١٢–٣٤–٥٦', []), false);
  assert.equal(privacy.clean('Forest-١٢٣٤٥٦', ['Forest-123456']), 'Forest-١٢٣٤٥٦');
  assert.equal(privacy.containsCredential('Forest-١٢٣٤٥٦', ['Forest-123456']), false);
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

test('overlapping exact credentials are fully masked in either discovery order', () => {
  for (const secrets of [['OrchidGlass', 'GlassCanary'], ['GlassCanary', 'OrchidGlass']]) {
    assert.equal(privacy.clean('Catalogue OrchidGlassCanary · Keep Orchid', secrets), 'Catalogue •••• · Keep Orchid');
    assert.equal(privacy.clean('OrchidGlassGlassCanary', secrets), '••••••••');
    assert.equal(privacy.clean('orchidglasscanary', secrets), 'orchidglasscanary');
    assert.equal(privacy.clean('A OrchidGlassCanary B', secrets, 4), 'A ••');
  }
  assert.equal(privacy.clean('OrchidGlassCanaryMap', ['GlassCanary', 'CanaryMap', 'OrchidGlass']), '••••');
  assert.equal(privacy.clean('ababa', ['aba', '']), '••••');
  assert.equal(privacy.clean('Public catalogue', ['']), 'Public catalogue');
});

test('short known credentials remain masked inside labels until a different disclosure policy is approved', () => {
  assert.equal(privacy.clean('Catalogue', ['a']), 'C••••t••••logue');
  assert.equal(privacy.containsCredential('Catalogue', ['a']), true);
  assert.equal(privacy.clean('Public list', ['a']), 'Public list');
});

test('variation selectors disappear from public text and cannot split a known credential', () => {
  const secrets = ['Forest-Key', '381642'];
  for (const selector of ['\u180b', '\u180c', '\u180d', '\u180f', '\ufe00', '\ufe0f', '\u{e0100}', '\u{e01ef}']) {
    const password = `For${selector}est-Key`;
    const code = `381${selector}642`;
    assert.equal(privacy.plain(`Café${selector} shelf`), 'Café shelf');
    assert.equal(privacy.clean(`${password} and ${code}`, secrets), '•••• and ••••');
    assert.equal(privacy.containsCredential(password, secrets), true);
    assert.equal(privacy.containsCredential(code, secrets), true);
    const ordinary = `forest${selector}-key and 381${selector}643`;
    assert.equal(privacy.clean(ordinary, secrets), 'forest-key and 381643');
    assert.equal(privacy.containsCredential(ordinary, secrets), false);
  }
  const discovered = new Set(privacy.secretValues({ localName: 'input', type: 'password', value: 'Fore\u{e0100}st-Key' }));
  assert.equal(privacy.clean('Forest-Key', discovered), '••••');
  assert.equal(privacy.clean('forest-key', discovered), 'forest-key');
});

test('credential URL screening refuses display grouping after percent decoding', () => {
  assert.equal(privacy.safeUrl('https://fixture.test/items/381%E2%80%91642', null, knownCode), null);
  assert.equal(privacy.safeUrl(`https://fixture.test/items/${encodeURIComponent('٣٨١–٦٤٢')}`, null, knownCode), null);
  assert.equal(privacy.safeUrl('https://fixture.test/items/381-643', null, knownCode), 'https://fixture.test/items/381-643');
});

test('unproved internationalized hostnames are withheld in each URL representation', () => {
  const unicode = 'https://shelf.café.fixture.test/catalogue';
  const ascii = new URL(unicode).href;
  const known = ['café'];
  assert.match(ascii, /\.xn--/);
  for (const url of [unicode, ascii, 'https://shelf.caf%C3%A9.fixture.test/catalogue']) {
    assert.equal(privacy.safeUrl(url, null, known), null);
  }
  assert.equal(privacy.safeUrl('/catalogue', ascii, known), null);
  assert.equal(privacy.safeUrl(ascii, null, []), null);
  const ordinary = 'https://fixture-xn--shelf.test/catalogue';
  assert.equal(privacy.safeUrl(ordinary, null, known), ordinary);
});

test('generic card screening folds Unicode digits and separators without a discovered secret', () => {
  for (const card of ['0000-0000-0000-0000', '0000\u20110000\u20110000\u20110000', '0000 \u2011 0000 \u2011 0000 \u2011 0000',
    '0000\u202f0000\u22120000\u20090000', '００００－００００－００００－００００',
    '𝟘𝟘𝟘𝟘 𝟘𝟘𝟘𝟘 𝟘𝟘𝟘𝟘 𝟘𝟘𝟘𝟘', '0000\u200d000000000000']) {
    const displayed = `Café ${card} → next`;
    assert.equal(privacy.clean(displayed), 'Café •••• → next', card);
    assert.equal(privacy.containsCredential(displayed, []), true, card);
    assert.equal(privacy.safeUrl(`https://fixture.test/items/${encodeURIComponent(card)}`, null, []), null, card);
  }
});

test('card screening covers overlapping candidates beside numeric metadata', () => {
  const compact = '4111111111111111';
  const grouped = '4111 1111 1111 1111';
  const ordinary = '12345678901234567890';
  for (const [display, masked] of [
    [`Card ${compact} 2026`, 'Card •••• 2026'],
    [`Card 2026 ${compact}`, 'Card 2026 ••••'],
    [`Card ${grouped} 2026`, 'Card ••••'],
    [`Card 2026 ${grouped}`, 'Card ••••'],
    ['Card ４１１１ ‑ １１１１ ‑ １１１１ ‑ １１１１\u202f２０２６', 'Card ••••'],
    [`Card ${compact} ${ordinary}`, `Card •••• ${ordinary}`],
  ]) {
    assert.equal(privacy.clean(display), masked, display);
    assert.equal(privacy.containsCredential(display, []), true, display);
    assert.equal(privacy.safeUrl(`https://fixture.test/${encodeURIComponent(display)}`, null, []), null, display);
  }
  assert.equal(privacy.clean(`Shelf ${ordinary} 2026`), `Shelf ${ordinary} 2026`);
  assert.equal(privacy.containsCredential(`Shelf ${ordinary} 2026`, []), false);
});

test('generic card screening preserves the 13 to 19 digit boundaries', () => {
  const supplementaryZero = '\u{1e950}';
  for (const digits of ['0'.repeat(13), '０'.repeat(19), supplementaryZero.repeat(16)]) {
    assert.equal(privacy.clean(`Item ${digits}`), 'Item ••••');
    assert.equal(privacy.containsCredential(digits, []), true);
  }
  for (const digits of ['0'.repeat(12), '０'.repeat(12), '0'.repeat(20), '０'.repeat(20),
    supplementaryZero.repeat(20), '0000/0000/0000/0000']) {
    assert.equal(privacy.clean(`Item ${digits}`), `Item ${digits}`);
    assert.equal(privacy.containsCredential(digits, []), false);
  }
});

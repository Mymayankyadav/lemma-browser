// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/page-map.js', import.meta.url), 'utf8');
const privacySource = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/privacy.js', import.meta.url), 'utf8');
class Node { get ownerDocument() { return this.document; } }
class Element {}
const privacy = runInNewContext(privacySource + '\npagePrivacy', { Node, Element, URL });
const start = source.includes('  function captureInkBoundsFit(') ? '  function captureInkBoundsFit(' : '  function glyphInkHidden(';
const production = source.slice(source.indexOf(start), source.indexOf('  function glyphColor('));
const { checkInk, checkFormatting } = runInNewContext(`
  const inkContexts = new WeakMap(), glyphInk = new Map();
  let inkContextSequence = 0;
  ${production}
  ({ checkInk: inkHidden, checkFormatting: typeof formattingChangesFont === 'function' ? formattingChangesFont : () => false });
`, { pagePrivacy: privacy, parentOf: node => node.parent, formattingPseudos: ['::first-line', '::first-letter'] });

function fixture(outline) {
  const canvas = { width: 128, height: 160 };
  const context = {
    canvas, font: '16px sans-serif', clearRect() {}, fillText() {},
    measureText(text) {
      const size = Number(this.font.match(/([\d.]+)px/)[1]);
      return { width: text.length * size / 2, fontBoundingBoxAscent: size * .8, fontBoundingBoxDescent: size * .2,
        actualBoundingBoxLeft: 0, actualBoundingBoxRight: text.length * size / 2,
        actualBoundingBoxAscent: size * .7, actualBoundingBoxDescent: 0, ...outline(size, text) };
    },
    getImageData() {
      const data = new Uint8ClampedArray(canvas.width * canvas.height * 4);
      // The finite raster has ordinary ink. Any distant contour is outside it.
      data[(80 * canvas.width + 33) * 4 + 3] = 255;
      return { data };
    },
  };
  canvas.getContext = () => context;
  return { createElement: () => canvas, fonts: new Set() };
}

const style = { fontSize: '96px', fontFamily: 'Fixture', fontStyle: 'normal', fontWeight: '400',
  fontFeatureSettings: 'normal', fontVariationSettings: 'normal', textTransform: 'none', direction: 'ltr' };

test('capture refuses a distant contour even when ordinary ink survives inside the finite probe', () => {
  const doc = fixture(() => ({ actualBoundingBoxLeft: 625 }));
  assert.equal(checkInk(doc, style, 'A'), false, 'map visibility alone sees ordinary ink');
  assert.equal(checkInk(doc, style, 'A', true), true, 'capture must account for the distant contour');
});

test('capture uses rendered-size bounds rather than the map visibility tolerance', () => {
  const doc = fixture(size => ({ actualBoundingBoxLeft: size / 16 }));
  assert.equal(checkInk(doc, style, 'A'), false);
  assert.equal(checkInk(doc, style, 'A', true), true, 'six CSS pixels escape the capture padding');
});

test('capture checks shaped-run bounds as well as its individual glyphs', () => {
  const doc = fixture((_size, text) => text.length > 1 ? { actualBoundingBoxLeft: 200 } : {});
  assert.equal(checkInk(doc, style, 'AA', true), true);
});

test('ordinary contained glyphs pass while unavailable outline bounds refuse capture', () => {
  assert.equal(checkInk(fixture(() => ({})), style, 'AA', true), false);
  assert.equal(checkInk(fixture(() => ({ actualBoundingBoxLeft: undefined })), style, 'AA', true), true);
});

test('capture refuses ink after the redaction prefix and unsupported variation shaping', () => {
  assert.equal(checkInk(fixture(() => ({})), style, ' '.repeat(8192) + 'A', true), true);
  assert.equal(checkInk(fixture(() => ({})), style, 'A\ufe0f', true), true);
});

test('capture measures the actual whitespace run instead of display-normalizing it', () => {
  const observed = [];
  const doc = fixture((_size, text) => { observed.push(text); return {}; });
  assert.equal(checkInk(doc, style, ' A  A ', true), false);
  assert.ok(observed.includes(' A  A '));
});

test('capture refuses an ancestor formatting font even when the text parent font is ordinary', () => {
  const ancestor = { parent: null }, child = { parent: ancestor };
  const document = { defaultView: { getComputedStyle: (node, pseudo) =>
    ({ ...style, fontFamily: node === ancestor && pseudo === '::first-line' ? 'Displaced' : 'Ordinary' }) } };
  ancestor.document = child.document = document;
  assert.equal(checkFormatting(child, new WeakMap()), true);
});

test('unchanged formatting fonts preserve the ordinary capture path', () => {
  const node = { parent: null, document: { defaultView: { getComputedStyle: () => style } } };
  assert.equal(checkFormatting(node, new WeakMap()), false);
});

test('capture refuses font and layout settings that its probe does not reproduce', () => {
  for (const [key, value] of Object.entries({ fontStretch: 'condensed', fontVariantCaps: 'small-caps',
    fontVariantLigatures: 'discretionary-ligatures', fontSizeAdjust: '0.5', fontOpticalSizing: 'none',
    letterSpacing: '-2px', wordSpacing: '4px', writingMode: 'vertical-rl' })) {
    assert.equal(checkInk(fixture(() => ({})), { ...style, [key]: value }, 'AA', true), true, key);
  }
});

test('capture cannot certify author-shaped clusters from singleton or whole-node probes', () => {
  const doc = fixture(() => ({}));
  doc.fonts.add({ family: 'Fixture' });
  assert.equal(checkInk(doc, style, 'AA', true), true);
  assert.equal(checkInk(doc, { ...style, fontFamily: '"Fixture", sans-serif' }, 'AA', true), true);
  assert.equal(checkInk(doc, { ...style, fontFamily: 'sans-serif' }, 'AA', true), false);
  assert.equal(checkInk(doc, { ...style, fontFamily: 'UnrelatedSystemFamily' }, 'AA', true), false);
});

test('a native search value cannot use an authored blank-ligature visibility proof', () => {
  const node = { type: 'search', value: 'AB', scrollLeft: 0,
    getBoundingClientRect: () => ({ left: 0, top: 0, right: 200, bottom: 40 }) };
  const fontStyle = { ...style, textIndent: '0px', borderLeftWidth: '0px', borderTopWidth: '0px',
    borderRightWidth: '0px', borderBottomWidth: '0px', paddingLeft: '0px', paddingTop: '0px',
    paddingRight: '0px', paddingBottom: '0px' };
  const doc = { fonts: new Set([{ family: 'Fixture' }]), defaultView: { getComputedStyle: () => fontStyle } };
  const authorCheck = source.slice(source.indexOf('  function authoredFontMayShape('),
    source.indexOf('  function formattingChangesFont('));
  const nativeValue = source.slice(source.indexOf('  function nativeInputValue('), source.indexOf('  function captionFits('));
  const readValue = runInNewContext(authorCheck + nativeValue + '\nnativeInputValue;', {
    pagePrivacy: { ownerDocument: () => doc }, embeddingFrames: () => [], visiblePageRect: () => true,
    hiddenTextPaint: () => false, captionFits: () => true,
  });
  assert.equal(readValue(node), null, 'individual ink and fitting advances do not prove a shaped query');
  doc.fonts.clear();
  assert.equal(readValue(node), 'AB', 'ordinary visible native text remains available');
});

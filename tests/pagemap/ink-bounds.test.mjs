// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/page-map.js', import.meta.url), 'utf8');
const start = source.includes('  function captureInkBoundsFit(') ? '  function captureInkBoundsFit(' : '  function glyphInkHidden(';
const production = source.slice(source.indexOf(start), source.indexOf('  function glyphColor('));
const checkInk = runInNewContext(`
  const pagePrivacy = { plain: value => String(value).trim() };
  const inkContexts = new WeakMap(), glyphInk = new Map();
  let inkContextSequence = 0;
  ${production}
  inkHidden;
`);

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
  return { createElement: () => canvas };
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

// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../../tests/browser-fixture.mjs';

const root = new URL('../../', import.meta.url);
const read = path => readFile(new URL(path, root), 'utf8');
const map = 'guard-extension/pagemap/lemma-page-map/';
const scripts = [
  'const browser = { dom: { openOrClosedShadowRoot(element) { return element.shadowRoot; } } };',
  ...await Promise.all([map + 'input-boundary.js', map + 'privacy.js', 'secure-fill/web/fill-fields.js', map + 'page-map.js'].map(read)),
];

test('B35 drawing fixture exercises B34 classification for every credential and autofill surface', async t => {
  const page = await read('testing/fixtures/b35-drawing.html');
  const browser = await fixtureBrowser(t, { '/': page }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(() => {
    lemmaFillFields.enableDetection();
    const ids = ['password', 'otp', 'pin', 'card', 'payment', 'suggestion', 'editor'];
    const fields = ids.map(id => {
      const box = document.getElementById(id).getBoundingClientRect();
      return [box.left, box.top, box.right, box.bottom];
    });
    const original = document.documentElement.outerHTML;
    const plan = lemmaPageMap.companionPlan({});
    return { fields, plan, unchanged: original === document.documentElement.outerHTML };
  })()`, true);
  assert.ok(result.plan, 'The drawing fixture must have a provable B34 capture');
  const reasons = ['password', 'otp', 'pin', 'card', 'payment', 'card', null];
  for (const [index, [left, top, right, bottom]] of result.fields.entries()) {
    assert.ok(result.plan.rectangles.some(([x1, y1, x2, y2], rect) => x1 <= left && y1 <= top && x2 >= right && y2 >= bottom &&
      result.plan.reasons[rect] === reasons[index]), `B34 did not cover drawing field ${index} with the expected reason`);
  }
  assert.equal(result.unchanged, true);
  assert.doesNotMatch(JSON.stringify(result.plan), /SyntheticPassword|489266|1579|4111111111111111|Synthetic ordinary field/);
});

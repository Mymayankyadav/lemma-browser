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

const template = await read('testing/fixtures/b35-drawn-fields.html');
for (const [name, source, reasons] of [
  ['login', 'testing/fixtures/b10-login.html', ['password']],
  ['secure-fill', 'tests/secure-fill/fixtures/fill.html', ['otp', 'otp', 'card', 'pin', 'card', 'payment', 'card', null]],
]) {
  test('B35 device drawing template classifies the ' + name + ' fields individually', async t => {
    const browser = await fixtureBrowser(t, { '/': await read(source) + template }, scripts);
    await browser.load('/');
    const result = await browser.evaluate(`(() => {
      lemmaFillFields.enableDetection();
      const plan = lemmaPageMap.companionPlan({});
      const targets = [...document.querySelectorAll('.drawing-field input, .drawing-field [role=listbox]')];
      return { plan, colors: targets.map(element => getComputedStyle(element).backgroundColor),
        publicColor: getComputedStyle(document.querySelector('#drawing-reference')).backgroundColor,
        fields: targets.map(element => {
        const box = element.getBoundingClientRect();
        return [box.left, box.top, box.right, box.bottom];
      }) };
    })()`, true);
    assert.equal(result.fields.length, reasons.length);
    assert.deepEqual(result.colors, reasons.map(() => 'rgb(244, 34, 84)'));
    assert.equal(result.publicColor, 'rgb(0, 207, 84)');
    for (const [i, [left, top, right, bottom]] of result.fields.entries()) {
      assert.ok(result.plan.rectangles.some(([x1, y1, x2, y2], r) =>
        result.plan.reasons[r] === reasons[i] && x1 <= left && y1 <= top && x2 >= right && y2 >= bottom),
      `Missing ${name} field ${i}`);
    }
  });
}

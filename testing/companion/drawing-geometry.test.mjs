// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { fixtureBrowser } from '../../tests/browser-fixture.mjs';

// Use the same assembled BF2/B23/B34 map that Gecko installs on the production tab.
const assets = process.env.B35_PAGE_MAP_DIR ?? fileURLToPath(
  new URL('../../browser-core/build/generated/assets/secureFillPageMapAssets/lemma-page-map/', import.meta.url));
const scripts = [
  'const browser = { dom: { openOrClosedShadowRoot(element) { return element.shadowRoot; } } };',
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'fill-fields.js', 'page-map.js']
    .map(name => readFile(join(assets, name), 'utf8'))),
];
const html = await readFile(new URL('../fixtures/b35-drawing.html', import.meta.url), 'utf8');

test('a frozen capture survives a docked composer only when the full-width page returns to the same layout', async t => {
  const results = await readFile(new URL('../fixtures/b35-live-results.html', import.meta.url), 'utf8');
  const browser = await fixtureBrowser(t, { '/': results }, scripts);
  await browser.load('/');
  async function geometry(width) {
    await browser.command('Emulation.setDeviceMetricsOverride', { width, height: 510, deviceScaleFactor: 1, mobile: true });
    return browser.evaluate(`(async () => {
      await document.fonts.ready;
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      return lemmaPageMap.drawingGeometry(() => {});
    })()`, true);
  }
  const frozen = await geometry(920);
  const docked = await geometry(560);
  assert.equal(frozen.viewport[2], 920);
  assert.equal(docked.viewport[2], 560);
  assert.notEqual(docked.layoutId, frozen.layoutId);
  const restored = await geometry(920);
  assert.equal(restored.layoutId, frozen.layoutId);
  assert.deepEqual(restored.entries, frozen.entries);
  await geometry(560);
  await browser.evaluate("document.querySelector('h2').style.marginLeft = '38px'");
  const moved = await geometry(920);
  assert.notEqual(moved.layoutId, frozen.layoutId);
});

test('Live can affect a public thumbnail card while its screenshot and the adjacent credential stay protected', async t => {
  const results = await readFile(new URL('../fixtures/b35-live-results.html', import.meta.url), 'utf8');
  const browser = await fixtureBrowser(t, { '/': results }, scripts);
  await browser.load('/');
  const data = await browser.evaluate(`(async () => {
    lemmaFillFields.enableDetection();
    await document.fonts.ready;
    const bounds = selector => {
      const {left, top, right, bottom} = document.querySelector(selector).getBoundingClientRect();
      return [left, top, right, bottom];
    };
    return { thumbnail: bounds('img'), field: bounds('input'), card: bounds('article'),
      screenshot: lemmaPageMap.companionPlan({}).rectangles,
      placement: (await lemmaPageMap.drawingGeometry(() => {})).secureRegions };
  })()`, true);
  const overlaps = ([l,t,r,b], [x,y,u,v]) => l < u && x < r && t < v && y < b;
  const covers = (masks, [x,y,u,v]) => masks.some(([l,t,r,b]) => l <= x && t <= y && r >= u && b >= v);
  assert.ok(covers(data.screenshot, data.thumbnail));
  assert.ok(covers(data.screenshot, data.field));
  assert.ok(covers(data.placement, data.field));
  assert.ok(data.placement.every(region => !overlaps(region, data.card)));
});

test('the circled Live headings clear the painted guards only when separated from their protected siblings', async t => {
  const results = await readFile(new URL('../fixtures/b35-live-results.html', import.meta.url), 'utf8');
  const bridge = await readFile(join(assets, 'bridge.js'), 'utf8');
  const host = `
    const listener = { addListener() {} };
    browser.runtime = { onMessage: listener, connectNative: () => ({
      onMessage: listener, onDisconnect: listener, postMessage() {},
    }) };
    globalThis.lemmaNativeCompanionCover = () => () => true;
  `;
  const browser = await fixtureBrowser(t, { '/': results }, [...scripts, host, bridge]);
  await browser.command('Emulation.setDeviceMetricsOverride', { width: 740, height: 255, deviceScaleFactor: 2.625, mobile: true });
  await browser.load('/');
  for (const adjacent of [false, true]) {
    if (adjacent) await browser.evaluate("document.querySelectorAll('article > img, article > input').forEach(node => node.style.marginBlock = '0')");
    const { entries, rectangles, opaque } = await browser.evaluate(`(async () => {
      lemmaFillFields.enableDetection();
      await document.fonts.ready;
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      const { entries } = await lemmaPageMap.drawingGeometry(() => {});
      const { rectangles, opaque, proof } = await beginCompanionCapture({ address: location.href }, () => null);
      endCompanionCapture(proof, () => false);
      return { entries, rectangles, opaque };
    })()`, true);
    for (const name of ['Desk lamp', 'Reading chair']) {
      const { bounds: [left, top, right, bottom], secure } = entries.find(entry => entry.name === name);
      const overlaps = ([l, t, r, b]) => l < right && left < r && t < bottom && top < b;
      assert.equal(secure, false, name);
      assert.equal(rectangles.some(overlaps), false, name);
      assert.equal(opaque.some(overlaps), adjacent, name);
    }
  }
});

test('the packaged Companion drawing projection keeps B34 IDs, withholds field values, and follows scroll and reflow', async t => {
  const browser = await fixtureBrowser(t, { '/': html }, scripts);
  await browser.load('/');
  const before = await browser.evaluate(`(async () => {
    lemmaFillFields.enableDetection();
    await document.fonts.ready;
    const page = await lemmaPageMap.companionMap(false);
    globalThis.invalidations = 0;
    globalThis.readDrawing = () => lemmaPageMap.drawingGeometry(() => invalidations++);
    return { page, drawing: await readDrawing() };
  })()`, true);
  const id = before.page.entries.find(item => item.name === 'Second row')?.id;
  assert.ok(id, 'the shared page should contain the text node');
  const target = map => map.entries.find(item => item.id === id);
  assert.equal(target(before.drawing).name, 'Second row');
  assert.doesNotMatch(JSON.stringify(before.drawing), /SyntheticPassword|4111111111111111|489266/);
  const fields = before.drawing.entries.filter(item => item.secure);
  assert.ok(fields.length >= 6);
  for (const { name, bounds: [x, y, right, bottom] } of fields) {
    assert.equal(name, '');
    assert.ok(before.drawing.secureRegions.some(([l, t, r, b]) => l <= x && t <= y && r >= right && b >= bottom));
  }
  await browser.evaluate(`(async () => {
    window.scrollTo(0, 26);
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  })()`, true);
  const scrolled = await browser.evaluate(`(async () => ({ drawing: await readDrawing(), invalidations }))()`, true);
  assert.ok(scrolled.invalidations > 0);
  assert.ok(scrolled.drawing.viewport[1] > before.drawing.viewport[1]);
  assert.deepEqual(target(scrolled.drawing).bounds, target(before.drawing).bounds);
  assert.equal(scrolled.drawing.layoutId, before.drawing.layoutId, 'scroll must preserve a frozen capture anchor');
  await browser.evaluate(`document.body.classList.add('shifted')`);
  const shifted = await browser.evaluate(`(async () => ({ drawing: await readDrawing(), invalidations }))()`, true);
  assert.ok(shifted.invalidations > scrolled.invalidations);
  assert.equal(shifted.drawing.documentId, before.drawing.documentId);
  assert.notEqual(shifted.drawing.layoutId, scrolled.drawing.layoutId);
  assert.ok(target(shifted.drawing).bounds[0] > target(scrolled.drawing).bounds[0] + 100);
});

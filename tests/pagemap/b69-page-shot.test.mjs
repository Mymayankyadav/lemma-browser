// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/', import.meta.url);
const scripts = await Promise.all(['pagemap/lemma-page-map/privacy.js', 'pagemap/lemma-page-map/page-map.js',
  'view/page-shot.js'].map(path => readFile(new URL(path, root), 'utf8')));
const fixtures = {
  '/': `<!doctype html><style>body{height:500vh;margin:0}header,footer{position:fixed;height:20px;width:100%}
    header{top:0}footer{bottom:0}main{padding:40px}</style>
    <header>First line</header><main><p>Code <span id="first">18</span><span id="last">64</span> here.</p>
    <p>Mail <span id="mail">box@example.invalid</span></p><p>Three digits 123</p>
    <p>Other digits <span id="other">१२३४</span></p>
    <input type="password" value="fixture" id="password"></main><footer>Last line</footer>`,
};

async function fixture(t) {
  const browser = await fixtureBrowser(t, fixtures, ['const browser = { dom: { openOrClosedShadowRoot: () => null } };',
    ...scripts]);
  await browser.load('/');
  return source => browser.evaluate(source, true);
}

test('The isolated plan adds covers before capture and never exposes the contents; the password is unconditional', async t => {
  const run = await fixture(t);
  const proof = await run(`(() => {
    const test = coverNumbers => {
      const plan = lemmaPageMap.companionPlan({coverNumbers});
      const covered = id => {
        const box = document.getElementById(id).getBoundingClientRect();
        return plan.rectangles.some(([l,t,r,b]) => l <= box.left + 1 && t <= box.top + 1 &&
          r >= box.right - 1 && b >= box.bottom - 1);
      };
      return { secret: covered('password'), places: plan.places?.length ?? 0,
        matched: ['first','last','mail','other'].every(covered),
        leak: /1864|fixture|example.invalid|१२३४/.test(JSON.stringify(plan)) };
    };
    return [test(true), test(false)];
  })()`);
  assert.deepEqual(proof[0], { secret: true, places: 3, matched: true, leak: false });
  assert.equal(proof[1].secret, true);
  assert.equal(proof[1].leak, false);
  assert.equal(proof[1].places, 0);
});

test('The five-screen scroll is bounded to its active key, reports both bars and restores the starting line', async t => {
  const run = await fixture(t);
  const proof = await run(`(async () => {
    const positions = [];
    const picture = linePictureScroll({postMessage: m => positions.push(m)});
    const send = (y, key = 'owner') => picture.receive({url: location.href, id:'position', key, y});
    scrollTo(0, 91);
    await send(0);
    await send(90, 'other');
    await send(innerHeight * 4);
    picture.close();
    return [positions, scrollY, picture.moving];
  })()`);
  const [rows, restored, moving] = proof;
  assert.equal(rows.length, 2);
  assert.equal(rows[0].header, 20);
  assert.equal(rows[0].footer, 20);
  assert.equal(rows[1].top, 4 * rows[0].height);
  assert.equal(rows[1].full, 5 * rows[0].height);
  assert.equal(restored, 91);
  assert.equal(moving, false);
});

test('The reader keeps the measured Gecko scroll range separate from rounded CSS height', async t => {
  const run = await fixture(t);
  const [first, last, invalid] = await run(`(async () => {
    const root = document.scrollingElement;
    const positions = [];
    const picture = linePictureScroll({postMessage: m => positions.push(m)});
    const move = y => picture.receive({url: location.href, id: 'position', key: 'owner', y});
    // Chromium lacks Gecko's fractional scrollTopMax. Supply just that metric.
    let maximum = root.scrollHeight - visualViewport.height + 0.25;
    Object.defineProperty(root, 'scrollTopMax', { configurable: true, get: () => maximum });
    try {
      await move(0);
      await move(root.scrollHeight);
      maximum = NaN;
      await move(0);
      return positions;
    } finally {
      picture.close();
      delete root.scrollTopMax;
    }
  })()`);
  assert.equal(first.maximum, first.full - first.height + 0.25);
  assert.equal(last.full, first.full);
  assert.equal(last.maximum, first.maximum);
  assert.deepEqual(invalid, { type: 'picturePosition', id: 'position' });
});

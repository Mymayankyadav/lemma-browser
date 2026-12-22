// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  `Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', { get() { return this.shadowRoot; } });`,
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js'].map(
    file => readFile(new URL(file, root), 'utf8'),
  )),
];

test('B48 custom controls are discovered without promoting inherited cursors or large containers', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      .small { display: inline-block; width: 96px; height: 26px; }
      .pointer { cursor: pointer; }
      .large { width: 100vw; height: 70vh; }
    </style>
    <div class="small" onclick="void 0" aria-label="Inline action"></div>
    <div class="small pointer" aria-label="Pointer action"><span aria-label="Inherited cursor">Child</span></div>
    <div class="small" tabindex="0" aria-label="Focusable action"></div>
    <div class="small" tabindex="-1" aria-label="Negative tab index"></div>
    <label class="small" for="ordinary" aria-label="Input label">Choice</label>
    <input id="ordinary" type="checkbox">
    <label class="small" aria-label="Unassociated label">Other</label>
    <div class="small" onclick="void 0" aria-label="Outer action">
      <span onclick="void 0" aria-label="Nested action">Inner</span>
    </div>
    <button aria-label="Native action">Native</button>
    <div class="large pointer" onclick="void 0" aria-label="Large container">
      <span aria-label="Inherited on large container">Child</span>
    </div>`,
  }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const custom = map.elements.filter(entry => entry.role === 'clickable').map(entry => entry.name);
  assert.deepEqual(custom.sort(), ['Focusable action', 'Inline action', 'Input label', 'Outer action', 'Pointer action'].sort());
  assert.ok(map.elements.some(entry => entry.role === 'button' && entry.name === 'Native action'));
  const review = await browser.evaluate("lemmaPageMap.review()", true);
  for (const name of custom) {
    assert.ok(review.elements.some(entry => entry.role === 'button' && entry.type === 'button' && entry.name === name), name);
  }
});

test('B48 maps slider and option roles and reports control state without exporting secret validity', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>
      <input type="range" aria-label="Native range">
      <div role="slider" aria-label="Custom range" style="width:100px;height:20px"></div>
      <div role="option" aria-selected="false" aria-label="Choice option">Choice</div>
      <input type="checkbox" aria-label="Checked box" checked>
      <button aria-label="Toggle" aria-expanded="false" aria-pressed="true">Toggle</button>
      <input aria-label="Required field" required>
      <input type="password" aria-label="Secret" required>
      <button aria-label="Unavailable" disabled>Unavailable</button>
      <details open><summary aria-label="Disclosure">Details</summary></details>
      <button id="focus" aria-label="Focused">Focus</button>`,
  }, scripts);
  await browser.load('/');
  await browser.evaluate("document.querySelector('#focus').focus()");
  const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const entry = name => {
    const result = map.elements.find(target => target.name === name && target.role !== 'text');
    assert.ok(result, name);
    assert.equal(result.where, 'in_view', name);
    return result;
  };
  assert.equal(entry('Native range').role, 'slider');
  assert.equal(entry('Custom range').role, 'slider');
  assert.equal(entry('Choice option').role, 'option');
  assert.equal(entry('Choice option').states.selected, false);
  assert.equal(entry('Checked box').states.checked, true);
  assert.equal(entry('Toggle').states.expanded, false);
  assert.equal(entry('Toggle').states.pressed, true);
  assert.equal(entry('Required field').states.required, true);
  assert.equal(entry('Required field').states.invalid, true);
  assert.equal(entry('Sensitive field').states.invalid, undefined);
  assert.equal(entry('Unavailable').states.disabled, true);
  assert.equal(entry('Disclosure').states.expanded, true);
  assert.equal(entry('Focused').states.focused, true);
});

test('B48 orders viewport targets before below and above while preserving reading order in each band', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>body{margin:0} button{display:block}</style>
      <button aria-label="Above first"></button><button aria-label="Above second"></button>
      <div style="height:1000px"></div>
      <button id="visible" aria-label="Visible first"></button><button aria-label="Visible second"></button>
      <div style="height:1000px"></div>
      <button aria-label="Below first"></button><button aria-label="Below second"></button>
      <div style="height:700px"></div>`,
  }, scripts);
  await browser.load('/');
  await browser.evaluate("document.querySelector('#visible').scrollIntoView({block:'center'})");
  const page = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const buttons = page.elements.filter(entry => entry.role === 'button');
  assert.deepEqual(buttons.map(({ name, where }) => [name, where]), [
    ['Visible first', 'in_view'], ['Visible second', 'in_view'],
    ['Below first', 'below'], ['Below second', 'below'],
    ['Above first', 'above'], ['Above second', 'above'],
  ]);
  const viewport = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  assert.deepEqual(viewport.elements.filter(entry => entry.role === 'button').map(entry => entry.name),
    ['Visible first', 'Visible second']);
});

test('B48 keeps a visible control within the unchanged token budget on a long page', { timeout: 30_000 }, async t => {
  const offscreen = Array.from({ length: 160 }, (_, i) =>
    `<button style="display:block;margin-bottom:12px" aria-label="Catalogue control number ${i}"></button>`).join('');
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><div style="height:1000px"></div>${offscreen}
      <button id="target" aria-label="In view control" style="display:block;margin-top:1000px"></button>
      <div style="height:1000px"></div>`,
  }, scripts);
  await browser.load('/');
  await browser.evaluate("document.querySelector('#target').scrollIntoView({block:'center'})");
  const page = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  assert.equal(page.truncated, true);
  assert.equal(page.elements[0].name, 'In view control');
  assert.equal(page.elements[0].where, 'in_view');
  const encoder = new TextEncoder();
  const tokens = [...JSON.stringify(page).matchAll(/[A-Za-z0-9 ]+|[^A-Za-z0-9 ]/gu)]
    .reduce((count, [run]) => count + (/^[A-Za-z0-9 ]/.test(run) ? Math.ceil(run.length / 3) : encoder.encode(run).length), 0);
  assert.ok(tokens <= 6000);
});

test('B48 maps structural elements with their own action as clickable and keeps what they are', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>li,article,section,h2,h3{width:220px;margin:4px}</style>
      <ul>
        <li id="seat" onclick="void 0" aria-label="Choose seat">Choose seat</li>
        <li id="row" onclick="void 0"><span>Night train</span> <b>450</b></li>
        <li id="plain">Plain result</li>
        <li id="holds" onclick="void 0">Row with a control <button>Remove</button></li>
      </ul>
      <article id="card" onclick="void 0"><h3>Card heading</h3><p>Card text</p></article>
      <article id="outer" onclick="void 0"><ul><li id="inner" onclick="void 0">Inner result</li></ul></article>
      <h2 id="title" style="cursor:pointer">Review your order</h2>
      <section id="area" role="region" tabindex="0" aria-label="Open area">Area text</section>
      <div id="wide" onclick="void 0" aria-label="Wide action"><h3 id="within" style="cursor:pointer">Heading within</h3></div>`,
  }, scripts);
  await browser.load('/');
  const read = operation => browser.evaluate(`(() => {
    const map = ${operation};
    const byId = {};
    for (const entry of map.elements) {
      const node = lemmaPageMap.currentTarget(entry.ref, map.id)?.node;
      if (node?.id) byId[node.id] = [entry.role, entry.name, entry.container ?? null, entry.type ?? null];
    }
    return { byId, texts: map.elements.filter(entry => entry.role === 'text').map(entry => entry.name),
      headings: map.elements.filter(entry => entry.role === 'heading').map(entry => entry.name) };
  })()`, true);
  const page = await read("lemmaPageMap.read({scope:'page'})");
  assert.deepEqual(page.byId, {
    seat: ['clickable', 'Choose seat', 'listitem', null],
    row: ['clickable', 'Night train 450', 'listitem', null],
    plain: ['listitem', '', null, null],
    holds: ['listitem', '', null, null],
    card: ['clickable', 'Card heading Card text', 'article', null],
    outer: ['article', '', null, null],
    inner: ['clickable', 'Inner result', 'listitem', null],
    title: ['clickable', 'Review your order', 'heading', null],
    area: ['clickable', 'Open area', 'region', null],
    wide: ['clickable', 'Wide action', null, null],
    within: ['heading', 'Heading within', null, null],
  });
  // A result still publishes what it holds, for a collection of the results.
  for (const text of ['Choose seat', 'Night train', 'Plain result', 'Card text', 'Area text']) {
    assert.ok(page.texts.some(name => name.includes(text)), text);
  }
  assert.ok(page.headings.includes('Card heading'));
  const review = await read('lemmaPageMap.review()');
  assert.deepEqual(review.byId.title, ['button', 'Review your order', 'heading', 'button']);
  assert.deepEqual(review.byId.within, ['heading', 'Heading within', null, null]);
});

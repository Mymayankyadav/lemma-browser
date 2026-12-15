// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const assets = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  `const closedTrees = new WeakMap();
   Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', {
     get() { return closedTrees.get(this) ?? this.shadowRoot; }
   });`,
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js', 'page-input.js', 'page-capture.js']
    .map(file => readFile(new URL(file, assets), 'utf8'))),
];
const fixture = name => readFile(new URL('../../testing/fixtures/b48-' + name + '.html', import.meta.url), 'utf8');

test('Enter rechecks the exact implicit form destination and fields for each press', async t => {
  const browser = await fixtureBrowser(t, { '/': await fixture('search') }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(() => {
    const query = document.querySelector('#q');
    query.focus();
    query.value = 'Pune';
    const prepared = lemmaPageInput.handle('input-key-prepare', {key: 'Enter'});
    const verify = first => lemmaPageInput.handle('input-key-verify', {ticket: prepared.ticket, first});
    const unchanged = verify(true);
    const action = query.form.action;
    query.form.action = '/other';
    const wrongSite = verify(true);
    query.form.action = action;
    query.value = 'Mumbai';
    return [prepared.form.method, unchanged, wrongSite, verify(true), verify(false)];
  })()`, true);
  assert.deepEqual(result, ['get', true, false, false, false]);
});

test('a full map history retains the latest private point target beside the visible map', async t => {
  const browser = await fixtureBrowser(t, { '/': await fixture('screenshot') }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const reads = [];
    for (let i = 0; i < 10; i++) reads.push(await lemmaPageMap.read({scope:'page'}));
    const root = document.querySelector('#a');
    const box = root.getBoundingClientRect();
    const options = {kind:'tap', fx:(box.left+10)/visualViewport.width, fy:(box.top+10)/visualViewport.height};
    const hit = lemmaPageInput.handle('input-point-prepare', options);
    const hit2 = lemmaPageInput.handle('input-point-prepare', options);
    return [hit?.eligible, hit2?.eligible, !!lemmaPageMap.currentTarget(hit.ref, hit.snapshot),
      lemmaPageMap.currentTarget(hit2.ref, hit2.snapshot)?.node === root,
      reads.slice(-8).every(read => !!lemmaPageMap.validateRead(read.id))];
  })()`, true);
  assert.deepEqual(result, [true, true, false, true, true]);
});

test('a closed editor is opaque while a closed button remains independently targetable', async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><safe-widget></safe-widget><private-widget></private-widget>',
  }, scripts);
  await browser.load('/');
  const [map, eligible] = await browser.evaluate(`(async () => {
    for (const host of document.body.children) {
      const root = host.attachShadow({mode:'closed'});
      closedTrees.set(host, root);
      root.innerHTML = host.localName === 'safe-widget' ? '<button aria-label="Show">Show</button>' :
        '<input type="password" autocomplete="current-password" value="HiddenFixture"><p>Private editor</p>';
    }
    const map = await lemmaPageMap.read({scope:'page'});
    const button = map.elements.find(item => item.name === 'Show');
    const result = lemmaPageInput.handle('input-prepare', {action:'click',ref:button.ref,snapshot:map.id});
    return [map, result?.eligible];
  })()`, true);
  assert.equal(eligible, true);
  assert.doesNotMatch(JSON.stringify(map), /password|HiddenFixture|Private editor|Sensitive field/i);
});

test('listener delegation keeps distinct child actions and a search name resolves to the editor', async t => {
  const browser = await fixtureBrowser(t, { '/': await fixture('react'), '/search': await fixture('search') }, [
    ...scripts, "Object.defineProperty(globalThis,'lemmaNativeListeners',{value: node => node.id === 'root'});",
  ]);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const names = map.elements.filter(entry => entry.role === 'clickable').map(entry => entry.name);
  assert.ok(names.includes('Add one') && names.includes('Reset count'));
  await browser.load('/search');
  const search = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const matches = search.elements.filter(entry => entry.name === 'Search the catalogue');
  assert.equal(matches[0].role, 'searchbox');
  assert.ok(matches.some(entry => entry.role === 'heading'));
});

test('an edge-to-edge frame cover does not grow the scrollable page and still invalidates on mutation', async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><iframe sandbox style="position:fixed;inset:0;width:100%;height:100%;border:0"></iframe>',
  }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const size = () => [document.documentElement.scrollWidth, document.documentElement.scrollHeight];
    const before = size();
    const plan = await lemmaPageCapture.begin();
    const after = size();
    const covers = plan.rectangles.some(([l,t,r,b]) => !l && !t && r === plan.view.width && b === plan.view.height);
    document.body.append(document.createElement('p'));
    await Promise.resolve();
    return [before, after, covers, lemmaPageCapture.end(plan.id)];
  })()`, true);
  assert.deepEqual(result[0], result[1]);
  assert.deepEqual(result.slice(2), [true, false]);
});

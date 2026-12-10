// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const assetRoot = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js', 'page-capture.js', 'page-input.js', 'bridge.js'].map(
  file => readFile(new URL(file, assetRoot), 'utf8'),
));
const mockPort = `
  let listener, response, inspectHeld, requestClick, disconnectMapper, closedPorts = 0;
  const closedRoots = new WeakMap();
  const browser = { dom: { openOrClosedShadowRoot: node => closedRoots.get(node) }, runtime: {
    id: 'fixture-extension', onMessage: { addListener(callback) { inspectHeld = callback; } },
    sendMessage(message) {
      if (message.type === 'lemma-request-click') requestClick = message;
      return Promise.resolve(true);
    },
    connectNative(app) {
      if (app !== 'lemma.page_map') throw new Error('Bad channel');
      return { onMessage: { addListener(callback) { listener = callback; } },
        onDisconnect: { addListener(callback) { disconnectMapper = callback; } },
        postMessage(wire) { response = JSON.parse(wire); }, disconnect() { closedPorts++; } };
    },
  } };
  function call(operation, options) {
    response = undefined;
    listener({ request: 1, operation, options });
    return response;
  }
  async function readData(options) {
    return (await callAsync('read', options)).data;
  }
  async function callAsync(operation, options) {
    response = undefined;
    await listener({ request: 1, operation, options });
    return response;
  }
`;
const fixture = await readFile(new URL('./fixture.html', import.meta.url), 'utf8');

function mapContentText({ id, url, ...content }) {
  // Snapshot IDs and loopback ports are transport metadata, not page text.
  return JSON.stringify(content, (key, value) =>
    ['href', 'action'].includes(key) && typeof value === 'string' ? new URL(value).pathname : value);
}

test('credential assertions exclude random transport metadata but retain every published field', () => {
  const metadata = { id: '4111-482-915', url: 'http://127.0.0.1:4111/' };
  assert.equal(mapContentText({ ...metadata, elements: [{ ref: 'e1', name: 'Public', value: '••••' }] })
    .includes('4111'), false);
  for (const field of ['name', 'value', 'text']) {
    assert.match(mapContentText({ ...metadata, elements: [{ [field]: '4111' }] }), /4111/);
  }
});

test('closing a mapper port revokes its messages before a queued disconnect', async t => {
  const browser = await fixtureBrowser(t, { '/': '<!doctype html><title>Original document</title>' }, [mockPort, ...scripts]);
  await browser.load('/');
  const state = await browser.evaluate(`(async () => {
    const previous = listener, disconnected = disconnectMapper;
    await previous({ type:'close-port' });
    await previous({ type:'close-port' });
    disconnected();
    response = undefined;
    await previous({ request:1, operation:'read', options:{scope:'page'} });
    return { closes:closedPorts, published:response !== undefined };
  })()`, true);
  assert.deepEqual(state, { closes: 1, published: false });
});

test('origin visibility screens the hostname independently of private paths and destinations', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/pinned-path': '<!doctype html><input id=secret type=password value=pinned-path>',
  }, [mockPort, ...scripts]);
  await browser.load('/pinned-path');
  const read = () => browser.evaluate("callAsync('read', {scope:'page'}).then(reply => reply.data)", true);
  const origins = () => browser.evaluate(`call('input-origins', {destination:'https://pinned-path.fixture.test'}).data`, true);
  const tabLabel = async () => {
    const { originVisible, title } = await read();
    return { source: originVisible, title };
  };
  const privatePath = await read();
  assert.equal(privatePath.url, null);
  assert.equal(privatePath.originVisible, true);
  assert.deepEqual(await origins(), { source: true, destination: false });
  assert.deepEqual(await tabLabel(), { source: true, title: '' });
  await browser.evaluate("document.getElementById('secret').value = location.hostname");
  // A script property assignment fires no input event. Listing has to consult the live document.
  assert.deepEqual(await tabLabel(), { source: false, title: '' });
  await browser.evaluate("document.title = location.hostname");
  assert.deepEqual(await tabLabel(), { source: false, title: '••••' });
  await browser.evaluate("document.title = 'Catalogue'");
  assert.deepEqual(await tabLabel(), { source: false, title: 'Catalogue' });
  const privateHost = await read();
  assert.equal(privateHost.url, null);
  assert.equal(privateHost.originVisible, false);
  assert.deepEqual(await origins(), { source: false, destination: false });
  await browser.evaluate("document.getElementById('secret').value = 'unused-fixture-value'");
  const retainedHost = await read();
  assert.equal(retainedHost.originVisible, false);
  assert.equal(retainedHost.url, null);
  assert.deepEqual(await origins(), { source: false, destination: false });
  assert.deepEqual(await tabLabel(), { source: false, title: 'Catalogue' });
});

test('page maps redact fields and hidden text, traverse frames and shadows, and preserve scoped deltas', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': fixture,
    '/frame': '<!doctype html><button>Inside frame</button><input type=password value=FrameSecret>',
    '/opaque': '<!doctype html><p>OpaqueSecret</p>',
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = async opts => {
    const { ok, data } = await browser.evaluate(`callAsync('read', ${JSON.stringify(opts)})`, true);
    assert.equal(ok, true);
    return data;
  };
  const map = await read({ scope: 'page' });
  assert.equal(map.untrusted, true);
  assert.equal(map.title, 'Catalogue map');
  assert.match(map.url, /^http:\/\/127\.0\.0\.1:/);
  // Entry names and values own the credential assertions. IDs and the loopback port are random.
  const text = mapContentText(map);

  for (const secret of ['HiddenSecret', 'DisplaySecret', 'InvisibleSecret', 'TransparentSecret', 'AriaSecret',
    'ClippedSecret', 'OverflowSecret', 'FixturePass', 'Fix ture Pass', 'FixtureRevealed', 'FixtureToken', 'FrameSecret',
    '675431', '832', '803639', '4111', 'OpaqueSecret', 'opaque-query', '\u200b']) {
    assert.equal(text.includes(secret), false, secret);
  }
  const reviewed = map.elements.find(entry => entry.name === 'Go to review');
  assert.equal(reviewed.role, 'button');
  assert.match(reviewed.form.action, /\/review$/);
  assert.equal(reviewed.form.method, 'post');
  assert.ok(map.elements.some(entry => entry.type === 'search' && entry.autocomplete === 'off'));
  assert.ok(map.elements.some(entry => entry.type === 'checkbox' && entry.states.checked));
  const sensitive = map.elements.filter(entry => entry.value === '••••');
  assert.equal(sensitive.length, 6);
  assert.ok(sensitive.every(entry => entry.name === 'Sensitive field' && entry.states.filled));
  for (const name of ['Fallback title', 'Clipped label fallback', 'Shadow result', 'Assigned name', 'Inside frame', 'Below the viewport']) {
    assert.ok(map.elements.some(entry => entry.name === name), name);
  }
  assert.ok(map.elements.some(entry => entry.role === 'frame' && entry.opaque));

  const viewport = await read({ scope: 'viewport' });
  assert.ok(!viewport.elements.some(entry => entry.name === 'Below the viewport'));
  assert.equal(viewport.elements.find(entry => entry.name === reviewed.name).ref, reviewed.ref);
  const element = await read({ scope: 'element', element: reviewed.ref, snapshot: map.id });
  assert.deepEqual(element.elements.map(entry => entry.ref), [reviewed.ref]);
  await browser.evaluate("document.querySelector('#delta').firstChild.data = 'After mutation'; document.querySelector('#pay').remove()");
  const delta = await read({ scope: 'page', sinceLast: map.id });
  assert.equal(delta.sinceLast, map.id);
  assert.deepEqual(delta.elements.map(entry => entry.name), ['After mutation']);
  assert.deepEqual(delta.removed, [reviewed.ref]);
  const lost = await browser.evaluate(`callAsync('read', {scope:'element', element:${JSON.stringify(reviewed.ref)}})`, true);
  assert.equal(lost.ok, false);
  assert.equal((await read({ scope: 'viewport', sinceLast: map.id })).sinceLast, null);
  const mask = await browser.evaluate("call('screenshot-mask', {}).data", true);
  assert.ok(mask.rectangles.length >= 8);
  assert.ok(mask.rectangles.every(rect => rect.length === 4 && rect.every(Number.isFinite)));
  const echoes = await browser.evaluate(`['echo-button', 'split-secret', 'visual-only', 'inert-echo'].map(id => {
    const rect = document.getElementById(id).getBoundingClientRect();
    return [(rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2];
  })`);
  for (const [x, y] of echoes) assert.ok(mask.rectangles.some(([left, top, right, bottom]) =>
    left <= x && top <= y && right >= x && bottom >= y), 'masked painted control or label');
});

test('a form control named form cannot shadow the form used by the map or approval', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><form action="/submit" method="post">
      <input name="form" value="ordinary"><input name="action" value="catalogue">
      <input name="method" value="standard"><input name="elements" value="selected">
      <button>Review named form</button></form>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  assert.equal(await browser.evaluate("document.querySelector('form').form.localName"), 'input');
  for (const scope of ['page', 'viewport']) {
    const result = await browser.evaluate(`callAsync('read', {scope:'${scope}'})`, true);
    assert.equal(result.ok, true, 'native form getters must receive the form itself');
    const form = result.data.elements.find(entry => entry.role === 'form');
    assert.match(form.form.action, /\/submit$/);
    assert.equal(form.form.method, 'post');
    const target = result.data.elements.find(entry => entry.role === 'button');
    const prepared = await browser.evaluate(`call('input-prepare', ${JSON.stringify({
      action: 'click', ref: target.ref, snapshot: result.data.id,
    })}).data`, true);
    assert.ok(prepared?.eligible);
    assert.deepEqual(prepared.form.fields.map(({ name, value }) => [name, value]),
      [['form', 'ordinary'], ['action', 'catalogue'], ['method', 'standard'], ['elements', 'selected']]);
  }
});

test('ordinary search values are displayed while credentials and unrelated editors stay private', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><input type="search" aria-label="Catalogue search" value="Library books">
      <input type="text" aria-label="Draft" value="Unpublished draft">
      <input type="password" value="SearchCredential" hidden>
      <input type="search" aria-label="Echo search" value="Find SearchCredential">
      <input type="search" aria-label="Concealed search" value="UnpaintedQuery" style="color:transparent">
      <input type="search" aria-label="Displaced search" value="DisplacedQuery" style="text-indent:1000px">
      <input type="search" autocomplete="one-time-code" value="730561">`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    const search = map.elements.find(entry => entry.name === 'Catalogue search');
    assert.equal(search.value, 'Library books');
    assert.equal(search.states.filled, true);
    assert.equal(map.elements.find(entry => entry.name === 'Echo search').value, 'Find ••••');
    assert.equal(map.elements.find(entry => entry.name === 'Draft').value, undefined);
    assert.equal(map.elements.find(entry => entry.name === 'Concealed search').value, undefined);
    assert.equal(map.elements.find(entry => entry.name === 'Displaced search').value, undefined);
    assert.equal(map.elements.find(entry => entry.autocomplete === 'one-time-code').value, '••••');
    assert.doesNotMatch(mapContentText(map), /SearchCredential|730561|Unpublished draft|UnpaintedQuery|DisplacedQuery/);
  }
});

test('adjacent search values join visible text in the credential and card screen', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { font:16px sans-serif } .row { display:flex;gap:12px;margin-bottom:16px }
      input[type=search] { font:16px sans-serif;width:180px;height:32px }
      </style><input type=password value=482915 hidden><input type=password value=PrivateEcho hidden>
      <div class=row><input type=search aria-label="Left query" value=482><input type=search aria-label="Right query" value=915></div>
      <div class=row><input type=search aria-label="First group" value=4111><input type=search aria-label="Last group" value=111111111111></div>
      <div class=row><span>482</span><input type=search aria-label="Mixed query" value=915></div>
      <div class=row><input type=search aria-label="Echo left" value=PrivateEcho482><input type=search aria-label="Echo right" value=915PrivateEcho></div>
      <div class=row style="gap:4px"><input type=search aria-label="Single echo" value=PrivateEcho><input type=search aria-label="Tight public" value="Library books"></div>
      <div class=row><input type=search aria-label="Public query" value="Library books"></div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    for (const name of ['Left query', 'Right query', 'First group', 'Last group', 'Mixed query', 'Echo left', 'Echo right']) {
      assert.equal(map.elements.find(entry => entry.name === name)?.value, '••••', name + ': ' + scope);
    }
    assert.equal(map.elements.find(entry => entry.name === 'Public query').value, 'Library books');
    assert.equal(map.elements.find(entry => entry.name === 'Tight public').value, 'Library books');
    assert.equal(map.elements.find(entry => entry.name === 'Single echo').value, '••••');
    assert.doesNotMatch(mapContentText(map), /482|915|4111|111111111111/);
  }
});

test('clipped static search values stay private until the full value can be seen', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { background:white } #clip { width:14px;overflow:hidden }
      input { appearance:none;border:0;background:transparent;padding:0;font:16px/24px sans-serif;height:32px;width:400px }
      </style><div id=clip><input type=search aria-label="Clipped query" value="VisiblePrefixUnreadableSuffix"></div>
      <input type=search aria-label="Public query" value="Library books">`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.equal(map.elements.find(entry => entry.name === 'Clipped query')?.value, undefined);
    assert.equal(map.elements.find(entry => entry.name === 'Public query').value, 'Library books');
    assert.doesNotMatch(mapContentText(map), /UnreadableSuffix/);
  }
  await browser.evaluate("document.getElementById('clip').style.width = '420px'");
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.equal(map.elements.find(entry => entry.name === 'Clipped query').value, 'VisiblePrefixUnreadableSuffix');
  }
});

test('semantic review includes offscreen markers beyond a capped ordinary map', { timeout: 30_000 }, async t => {
  const listing = '<p>Public catalogue description and synthetic fixture metadata for a long listing.</p>'.repeat(500);
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><button>Count fixture</button>${listing}
    <section id="review" hidden><h1>Review your order</h1></section>
    <h2 hidden>HiddenReviewCanary</h2><input type="password" value="PrivateReviewCanary">
    <h2>PrivateReviewCanary</h2>` }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = async (operation, options = {}) => {
    const result = await browser.evaluate(`callAsync(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
    assert.equal(result.ok, true);
    return result.data;
  };
  const first = await read('read', { scope: 'page' });
  assert.equal(first.truncated, true);
  const clean = await read('read-review');
  assert.equal(clean.scope, 'page');
  assert.equal(clean.truncated, false);
  assert.ok(clean.elements.some(entry => entry.role === 'button' && entry.name === 'Count fixture'));
  assert.ok(!clean.elements.some(entry => entry.name === 'Review your order'));
  assert.doesNotMatch(JSON.stringify(clean), /HiddenReviewCanary|PrivateReviewCanary/);
  await browser.evaluate("document.querySelector('#review').hidden = false");
  const ordinary = await read('read', { scope: 'page' });
  const viewport = await read('read', { scope: 'viewport' });
  assert.equal(ordinary.truncated, true);
  assert.equal(viewport.truncated, false);
  for (const map of [ordinary, viewport]) assert.ok(!map.elements.some(entry => entry.name === 'Review your order'));
  const review = await read('read-review');
  assert.equal(review.truncated, false);
  assert.ok(review.elements.some(entry => entry.role === 'heading' && entry.name === 'Review your order'));
  const restored = await read('read', { scope: 'page', sinceLast: review.id });
  assert.equal(restored.sinceLast, null, 'A semantic projection cannot be a public map delta baseline');
  await browser.evaluate("document.body.innerHTML = '<h2>Semantic fixture heading</h2>'.repeat(900)");
  assert.equal((await read('read-review')).truncated, true, 'A capped semantic scan must remain incomplete');
});

test('plain lists and articles yield visible, snapshot-bound item refs', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html>
    <ul>
      <li id="chosen">Unordered result<p hidden>HiddenItemText</p></li>
      <li aria-hidden="true"><h2>HiddenItemHeading</h2></li>
    </ul>
    <ol><li><h2>Ordered result</h2></li></ol>
    <article><h2>Article result</h2><input type="password" value="FixtureArticleSecret">
      <p>FixtureArticleSecret</p></article>
    <article role="region" aria-label="Explicit region"><h2>Region result</h2></article>
    <article contenteditable aria-label="Editable result">UnpublishedEditorText</article>` }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = async options => {
    const reply = await browser.evaluate(`callAsync('read', ${JSON.stringify(options)})`, true);
    assert.equal(reply.ok, true);
    return reply.data;
  };
  const page = await read({ scope: 'page' });
  const viewport = await read({ scope: 'viewport' });
  const itemEntries = map => map.elements.filter(entry => entry.role === 'listitem' || entry.role === 'article');
  const items = itemEntries(page);
  assert.equal(page.elements.filter(entry => entry.role === 'list').length, 2);
  assert.deepEqual(items.map(item => item.role), ['listitem', 'listitem', 'article']);
  assert.deepEqual(itemEntries(viewport).map(item => item.ref), items.map(item => item.ref));
  assert.ok(page.elements.some(entry => entry.role === 'region' && entry.name === 'Explicit region'));
  assert.ok(page.elements.some(entry => entry.role === 'textbox' && entry.name === 'Editable result'));
  const headings = ['Unordered result', 'Ordered result', 'Article result'];
  for (const [index, item] of items.entries()) {
    const scoped = await read({ scope: 'element', element: item.ref, snapshot: page.id });
    assert.equal(scoped.untrusted, true);
    assert.equal(scoped.element, item.ref);
    assert.deepEqual(itemEntries(scoped), [item]);
    const nameRole = index === 0 ? 'text' : 'heading';
    assert.ok(scoped.elements.some(entry => entry.role === nameRole && entry.name === headings[index]));
    if (index === 0) assert.equal(item.name, '');
    assert.doesNotMatch(JSON.stringify(scoped.elements), /HiddenItem|FixtureArticleSecret/);
    if (item.role === 'article') assert.ok(scoped.elements.some(entry => entry.role === 'text' && entry.name === '••••'));
  }
  assert.doesNotMatch(JSON.stringify(page.elements), /HiddenItem|FixtureArticleSecret|UnpublishedEditorText/);

  await browser.evaluate("const item = document.querySelector('#chosen'); item.replaceWith(item.cloneNode(true));");
  const options = { scope: 'element', element: items[0].ref, snapshot: page.id };
  const stale = await browser.evaluate(`callAsync('read', ${JSON.stringify(options)})`, true);
  assert.equal(stale.ok, false);
  const fresh = await read({ scope: 'page' });
  assert.notEqual(itemEntries(fresh)[0].ref, items[0].ref);
});

test('fixed text outside the viewport stays out of entries and names across map scopes', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      .right { position:fixed; left:calc(100vw + 24px); top:18px }
      .bottom { position:fixed; top:calc(100vh + 24px); left:10px }
      .top { position:fixed; top:-90px; left:10px }
      .left { position:fixed; left:-190px; top:40px; white-space:nowrap }
      #moving { position:fixed; top:380px; left:10px }
      #edge { position:fixed; left:calc(100% - 18px); top:450px; margin:0; width:max-content }
      #native-caption { position:fixed; left:calc(100% - 12px); top:210px; width:170px;
        appearance:none; background:white; border:0; padding:4px 0 4px 30px }
      #below { margin-top:1000px; width:1250px }
    </style><main role="main" aria-label="Catalogue region">
      <h2 class="right" id="right-label">Outside right caption</h2>
      <div class="bottom"><span id="bottom-label">Outside bottom caption</span></div>
      <p class="top" id="top-label">Outside top caption</p>
      <p class="left" id="left-label">Outside left caption</p>
      <button aria-labelledby="right-label">Right fallback</button>
      <button aria-labelledby="bottom-label">Bottom fallback</button>
      <button aria-labelledby="top-label left-label">Other edge fallback</button>
      <label class="bottom" for="search">Outside search label</label>
      <input id="search" type="search" placeholder="Search fallback">
      <button><span class="right">Outside nested caption</span>Nested fallback</button>
      <input id="native-caption" type="button" value="Outside native caption">
      <h2 id="moving">Moving caption</h2>
      <button aria-labelledby="moving">Moving fallback</button>
      <h2 id="edge">Intersecting fixed heading</h2>
      <p>Ordinary above fold</p>
      <button aria-labelledby="below">Below fallback</button>
      <h2 id="below">Ordinary below fold</h2>
    </main>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = opts => browser.evaluate(`readData(${JSON.stringify(opts)})`, true);
  const page = await read({ scope: 'page' });
  const region = page.elements.find(entry => entry.name === 'Catalogue region');
  const byName = (map, name) => map.elements.find(entry => entry.name === name);
  const moving = byName(page, 'Moving caption');
  assert.equal(moving.role, 'heading');
  const movingButton = page.elements.find(entry => entry.role === 'button' && entry.name === moving.name);
  assert.ok(movingButton);
  const viewport = await read({ scope: 'viewport' });
  const element = await read({ scope: 'element', element: region.ref, snapshot: page.id });
  const outside = /Outside (?:right|bottom|top|left|search|nested|native)/;
  for (const map of [page, viewport, element]) {
    assert.doesNotMatch(JSON.stringify(map.elements), outside);
    assert.ok(map.elements.some(entry => entry.type === 'button' && entry.name === ''), 'the native button edge remains');
    for (const label of ['Right fallback', 'Bottom fallback', 'Other edge fallback', 'Nested fallback', 'Search fallback',
      'Ordinary above fold', 'Intersecting fixed heading']) assert.ok(byName(map, label), `${map.scope} ${label}`);
    assert.equal(map.elements.some(entry => entry.role === 'heading' && entry.name === 'Ordinary below fold'),
      map.scope !== 'viewport');
    assert.ok(map.elements.some(entry => entry.role === 'button' && entry.name === 'Ordinary below fold'));
  }
  const prepare = { action: 'click', ref: byName(page, 'Right fallback').ref, snapshot: page.id };
  const prepared = await browser.evaluate(`call('input-prepare', ${JSON.stringify(prepare)}).data`, true);
  assert.equal(prepared.name, 'Right fallback');
  await browser.evaluate("document.getElementById('moving').style.top = 'calc(100vh + 24px)'");
  const delta = await read({ scope: 'page', sinceLast: page.id });
  assert.deepEqual(delta.removed, [moving.ref]);
  assert.equal(byName(delta, 'Moving fallback').ref, movingButton.ref);

  const offscreenScope = await read({ scope: 'element', element: moving.ref, snapshot: page.id });
  assert.deepEqual(offscreenScope.elements, []);
  await browser.evaluate('window.scrollTo(document.scrollingElement.scrollWidth, document.scrollingElement.scrollHeight)');
  const scrolledPage = await read({ scope: 'page' });
  assert.ok(byName(scrolledPage, 'Ordinary above fold'));
  assert.doesNotMatch(JSON.stringify(scrolledPage.elements), outside);
  assert.equal(byName(scrolledPage, 'Moving caption'), undefined);
  await browser.evaluate('window.scrollTo(0, scrollY)');
  const scrolledViewport = await read({ scope: 'viewport' });
  assert.ok(scrolledViewport.elements.some(entry => entry.role === 'heading' && entry.name === 'Ordinary below fold'));
});

test('reachability follows shadow slots and each viewport in a same-origin frame chain', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      iframe { display:block; border:0; width:240px; height:170px }
      #offscreen { position:fixed; top:calc(100vh + 30px); left:10px }
      #partial { position:fixed; left:calc(100% - 100px); top:100px }
      #ordinary { margin-top:750px }
      #wide { width:1600px }
    </style><main role="main">
      <div id="host"><span id="slotted">Outside slotted caption</span></div>
      <div id="closed"><h2 id="closed-slot">Outside closed slot caption</h2></div>
      <button aria-labelledby="slotted">Slotted fallback</button>
      <button aria-labelledby="closed-slot">Closed slot fallback</button>
      <iframe id="offscreen" src="/offscreen"></iframe>
      <iframe id="partial" src="/partial"></iframe>
      <iframe id="ordinary" src="/ordinary"></iframe>
      <p id="wide">Wide companion</p>
    </main><script>
      const root = document.getElementById('host').attachShadow({mode:'open'});
      root.innerHTML = '<div style="position:fixed;top:calc(100vh + 20px)"><slot></slot>' +
        '<h2 id="outside">Outside shadow caption</h2></div>' +
        '<button aria-labelledby="outside">Shadow fallback</button>';
    </script>`,
    '/offscreen': `<!doctype html><style>body { background:white }</style>
      <h2>Outside frame caption</h2>`,
    '/partial': `<!doctype html><style>body { background:white }</style>
      <button aria-labelledby="cropped">Frame fallback</button>
      <span id="cropped" style="position:fixed;left:125px;top:60px">Outside frame sliver</span>`,
    '/ordinary': `<!doctype html><style>body { background:white }</style>
      <button aria-labelledby="right">Frame right fallback</button>
      <h2 id="right" style="position:fixed;left:calc(100vw + 15px);top:22px">Outside child viewport</h2>
      <h2 style="position:fixed;top:55px;margin:0">Fixed inside frame</h2>
      <iframe src="/nested" style="display:block;border:0;width:190px;height:120px;margin-top:300px"></iframe>`,
    '/nested': `<!doctype html><style>body { background:white }</style>
      <h2>Nested below frame fold</h2>
      <h2 style="position:fixed;top:140px;margin:0">Outside nested viewport</h2>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate(`(() => {
    const host = document.getElementById('closed');
    const root = host.attachShadow({mode:'closed'});
    closedRoots.set(host, root);
    root.innerHTML = '<div style="position:fixed;left:1100px;top:30px"><slot></slot></div>';
  })()`, true);
  const read = opts => browser.evaluate(`readData(${JSON.stringify(opts)})`, true);
  const page = await read({ scope: 'page' });
  const viewport = await read({ scope: 'viewport' });
  const region = page.elements.find(entry => entry.role === 'main');
  const element = await read({ scope: 'element', element: region.ref, snapshot: page.id });
  for (const map of [page, viewport, element]) {
    const names = map.elements.map(entry => entry.name);
    assert.doesNotMatch(JSON.stringify(map.elements), /Outside (?:slotted|closed|shadow|frame|child|nested)/);
    for (const label of ['Slotted fallback', 'Closed slot fallback', 'Shadow fallback', 'Frame fallback']) {
      assert.ok(names.includes(label), label);
    }
    for (const label of ['Frame right fallback', 'Fixed inside frame', 'Nested below frame fold']) {
      assert.equal(names.includes(label), map.scope !== 'viewport', `${map.scope} ${label}`);
    }
  }
  const button = page.elements.find(entry => entry.name === 'Frame fallback');
  const options = { action: 'click', ref: button.ref, snapshot: page.id };
  assert.equal((await browser.evaluate(`call('input-prepare', ${JSON.stringify(options)}).data`, true)).name, 'Frame fallback');
});

test('framed text needs a proved position inside the embedding viewport', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      iframe { border:0; width:240px; height:150px }
      #reflected { position:fixed; left:calc(100% - 100px); top:25px; transform:scaleX(-1) }
      #padded { position:fixed; left:calc(100% - 100px); top:220px; padding-left:120px }
      #visible { position:fixed; left:0; top:220px; padding-left:30px; border-left:2px solid transparent }
    </style>
    <iframe id="reflected" src="/reflected"></iframe>
    <iframe id="padded" src="/padded"></iframe>
    <iframe id="visible" src="/visible"></iframe>`,
    '/reflected': `<!doctype html><style>body { background:white }</style>
      <h2 style="width:105px">Outside reflected frame</h2>`,
    '/padded': `<!doctype html><style>body { background:white }</style>
      <h2>Outside padded frame</h2>`,
    '/visible': `<!doctype html><style>body { background:white }</style>
      <h2>Visible padded frame</h2>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.deepEqual(map.elements.filter(entry => entry.role === 'heading').map(entry => entry.name), ['Visible padded frame']);
  }
});

test('framed captions require visible embedding paint throughout a nested frame chain', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      main { position:relative; width:360px; height:150px }
      iframe, aside { position:absolute; top:0; left:0; width:340px; border:0 }
      iframe { height:134px; z-index:2 }
      aside { height:46px; background:#222; pointer-events:none }
      </style><main><iframe src="/middle"></iframe><aside hidden></aside></main>
      <p>Public parent caption</p>`,
    '/middle': `<!doctype html><style>body { margin:0; background:white }
      iframe { display:block; width:320px; height:130px; border:0 }</style><iframe src="/caption"></iframe>`,
    '/caption': `<!doctype html><style>body { margin:0; background:white }
      h2 { margin:0; height:46px; font:24px/42px sans-serif }
      button { margin-top:24px }</style><h2 id="caption">Embedded private caption</h2>
      <button aria-labelledby="caption">Frame fallback</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format: 'png', clip: { x: 0, y: 0, width: 320, height: 46, scale: 1 },
  })).data;
  for (const [mode, visible] of [['ordinary', true], ['inner-filter', false], ['outer-filter', false],
    ['ancestor-filter', false], ['front-cover', false], ['back-cover', true]]) {
    await browser.evaluate(`{
      const mode = ${JSON.stringify(mode)};
      const main = document.querySelector('main');
      const frame = main.querySelector('iframe');
      const cover = main.querySelector('aside');
      frame.contentDocument.querySelector('iframe').style.filter = mode === 'inner-filter' ? 'opacity(0)' : '';
      frame.style.filter = mode === 'outer-filter' ? 'opacity(0)' : '';
      main.style.filter = mode === 'ancestor-filter' ? 'opacity(0)' : '';
      cover.hidden = !mode.endsWith('cover');
      cover.style.zIndex = mode === 'front-cover' ? '3' : '1';
    }`);
    const toggle = value => browser.evaluate(`
      document.querySelector('iframe').contentDocument.querySelector('iframe').contentDocument
        .getElementById('caption').style.visibility = ${JSON.stringify(value)}
    `);
    const rendered = await picture();
    await toggle('hidden');
    assert.equal(rendered !== await picture(), visible, mode + ': caption changes actual composited pixels');
    await toggle('');
    for (const scope of ['viewport', 'page']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      if (visible) {
        assert.ok(map.elements.some(entry => entry.name === 'Public parent caption'));
        assert.equal(map.elements.find(entry => entry.role === 'heading').name, 'Embedded private caption');
        assert.equal(map.elements.find(entry => entry.role === 'button').name, 'Embedded private caption');
      } else {
        assert.doesNotMatch(JSON.stringify(map.elements), /Embedded private caption/, mode);
        if (mode === 'front-cover') assert.equal(map.elements.find(entry => entry.role === 'button').name, 'Frame fallback');
      }
    }
  }
});

test('paint containment and viewport overflow exclude unreachable DOM text without losing an inner scroller',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': `<!doctype html><style>
        html { overflow:clip }
        #clip { contain:paint; width:190px; height:46px }
        #paint-hidden { transform:translateY(120px) }
        #pane { position:relative; margin-left:210px; width:260px; height:120px; overflow:auto }
        #pane-hidden { position:absolute; left:-180px; top:20px; white-space:nowrap }
        #pane-reachable, #root-hidden { margin-top:1000px }
      </style><div id="clip">
        <h2 id="paint-hidden">Containment clipped heading</h2>
      </div><div style="contain:paint">
        <p>Visible inside containment</p>
      </div>
      <button aria-labelledby="paint-hidden" title="Paint fallback">Paint fallback</button>
      <button aria-labelledby="pane-hidden" title="Inner scroll fallback">Inner scroll fallback</button>
      <button aria-labelledby="root-hidden" title="Root scroll fallback">Root scroll fallback</button>
      <div id="pane">
        <span id="pane-hidden">Inaccessible inner text</span>
        <h2 id="pane-reachable">Reachable within the pane</h2>
      </div><h2 id="root-hidden">Viewport clipped body text</h2>`,
    }, [mockPort, ...scripts]);
    await browser.load('/');
    const read = scope => browser.evaluate(`readData({scope:'${scope}'})`, true);
    const verify = async () => {
      for (const scope of ['page', 'viewport']) {
        const map = await read(scope);
        assert.doesNotMatch(JSON.stringify(map.elements), /Containment clipped heading|Inaccessible inner text|Viewport clipped body text/);
        assert.deepEqual(map.elements.filter(entry => entry.role === 'button').map(entry => entry.name),
          ['Paint fallback', 'Inner scroll fallback', 'Root scroll fallback']);
        assert.ok(map.elements.some(entry => entry.name === 'Visible inside containment'));
        assert.equal(map.elements.some(entry => entry.role === 'heading' && entry.name === 'Reachable within the pane'), scope === 'page');
      }
    };
    assert.ok(await browser.evaluate('document.scrollingElement.scrollHeight > document.scrollingElement.clientHeight'));
    await verify();
    await browser.evaluate("document.documentElement.style.overflow = 'visible'; document.body.style.overflow = 'hidden'");
    await verify();
    await browser.evaluate('document.getElementById("pane").scrollTop = 10000');
    assert.ok((await read('viewport')).elements.some(entry => entry.role === 'heading' && entry.name === 'Reachable within the pane'));
    await browser.evaluate("document.body.style.overflow = 'visible'");
    assert.ok((await read('page')).elements.some(entry => entry.role === 'heading' && entry.name === 'Viewport clipped body text'));
  });

test('ordinary text partially clipped by the root stays out of maps and referenced names', { timeout: 30_000 }, async t => {
  const prefix = 'Visible';
  const suffix = 'Outside root suffix';
  const line = `${prefix} ${suffix}`;
  const unseen = 'Unseen prefix';
  const ending = 'Readable root ending';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      html { overflow-x:clip }
      body { margin:0 }
      #edge { margin:0; margin-left:calc(100vw - 7.5ch); color:red; font:24px/36px monospace; white-space:nowrap }
    </style><p id="edge">${line}</p>
    <button aria-labelledby="edge" title="Root clip fallback">Root clip fallback</button>
    <p>Public catalogue</p>`,
    '/start': `<!doctype html><style>
      body { margin:0 }
      #edge { margin:0; margin-left:-14.5ch; color:red; font:24px/36px monospace; white-space:nowrap }
    </style><p id="edge">${unseen} ${ending}</p>
    <button aria-labelledby="edge" title="Root start fallback">Root start fallback</button>
    <p>Public catalogue</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const [width, left, right, suffixLeft] = await browser.evaluate(`(() => {
    const node = document.getElementById('edge').firstChild;
    const range = document.createRange();
    range.selectNodeContents(node);
    const { left, right } = range.getBoundingClientRect();
    range.setStart(node, ${prefix.length + 1});
    return [document.documentElement.clientWidth, left, right, range.getBoundingClientRect().left];
  })()`);
  assert.ok(left < width && right > width && suffixLeft > width);
  const clip = { x: width - 140, y: 0, width: 140, height: 36, scale: 1 };
  const screenshot = async () => (await browser.command('Page.captureScreenshot', { format: 'png', clip })).data;
  const caption = text => browser.evaluate(`document.getElementById('edge').textContent = ${JSON.stringify(text)}`);
  const original = await screenshot();
  await caption(`${prefix} Changed hidden words`);
  assert.equal(await screenshot(), original);
  await caption(`Changed ${suffix}`);
  assert.notEqual(await screenshot(), original);
  await caption(line);

  const read = scope => browser.evaluate(`readData({scope:'${scope}'})`, true);
  for (const scope of ['page', 'viewport']) {
    const map = await read(scope);
    assert.doesNotMatch(JSON.stringify(map.elements), /Outside root suffix/);
    assert.ok(map.elements.some(entry => entry.role === 'button' && entry.name === 'Root clip fallback'));
    assert.ok(map.elements.some(entry => entry.role === 'text' && entry.name === 'Public catalogue'));
  }

  await browser.evaluate("document.documentElement.style.overflowX = 'auto'");
  const scrollable = await read('page');
  for (const role of ['text', 'button']) assert.ok(scrollable.elements.some(entry => entry.role === role && entry.name === line));
  await browser.evaluate('window.scrollTo(document.scrollingElement.scrollWidth, 0)');
  assert.ok(await browser.evaluate('window.scrollX > 0'));
  assert.ok((await read('viewport')).elements.some(entry => entry.role === 'text' && entry.name === line));

  await browser.load('/start');
  const [startLeft, startRight, unseenRight, scrollX] = await browser.evaluate(`(() => {
    window.scrollTo(-1000, 0);
    const node = document.getElementById('edge').firstChild;
    const range = document.createRange();
    range.selectNodeContents(node);
    const { left, right } = range.getBoundingClientRect();
    range.setEnd(node, ${unseen.length});
    return [left, right, range.getBoundingClientRect().right, window.scrollX];
  })()`);
  assert.ok(startLeft < 0 && startRight > 0 && unseenRight < 0);
  assert.equal(scrollX, 0, 'the ordinary LTR root cannot scroll to the prefix');
  const startScreenshot = async () => (await browser.command('Page.captureScreenshot', {
    format: 'png', clip: { x: 0, y: 0, width: 300, height: 36, scale: 1 },
  })).data;
  const startPixels = await startScreenshot();
  await caption(`Changed words ${ending}`);
  assert.equal(await startScreenshot(), startPixels);
  await caption(`${unseen} Changed visible ending`);
  assert.notEqual(await startScreenshot(), startPixels);
  await caption(`${unseen} ${ending}`);
  for (const scope of ['page', 'viewport']) {
    const map = await read(scope);
    assert.doesNotMatch(JSON.stringify(map.elements), /Unseen prefix|Readable root ending/);
    assert.ok(map.elements.some(entry => entry.role === 'button' && entry.name === 'Root start fallback'));
    assert.ok(map.elements.some(entry => entry.role === 'text' && entry.name === 'Public catalogue'));
  }
});

test('ordinary text must intersect the scrollable extent, including right-to-left overflow', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/extent': `<!doctype html><style>
      #clip { contain:paint; width:110px; height:45px }
      #right { position:absolute; top:0; left:1700px; white-space:nowrap }
      #bottom { position:absolute; top:1400px; left:0; white-space:nowrap }
    </style><div id="clip">
      <span id="right">Unreachable ordinary right</span><span id="bottom">Unreachable ordinary bottom</span>
    </div>
    <button aria-labelledby="right bottom">Visible extent fallback</button>`,
    '/rtl': `<!doctype html><style>
      body { direction:rtl }
      #wide { width:1650px; position:relative; height:50px }
      #leftward { position:absolute; left:8px; white-space:nowrap }
    </style><div id="wide"><h2 id="leftward">Reachable leftward text</h2></div>
    <button aria-labelledby="leftward">Visible horizontal fallback</button>`,
  }, [mockPort, ...scripts]);
  const read = scope => browser.evaluate(`readData({scope:'${scope}'})`, true);
  await browser.load('/extent');
  assert.deepEqual(await browser.evaluate(`(() => {
    const root = document.scrollingElement;
    return [document.getElementById('right').getBoundingClientRect().left > root.scrollWidth,
      document.getElementById('bottom').getBoundingClientRect().top > root.scrollHeight];
  })()`), [true, true]);
  for (const scope of ['page', 'viewport']) {
    const map = await read(scope);
    assert.doesNotMatch(JSON.stringify(map.elements), /Unreachable ordinary/);
    assert.ok(map.elements.some(entry => entry.name === 'Visible extent fallback'));
  }

  await browser.load('/rtl');
  assert.ok(await browser.evaluate("document.getElementById('leftward').getBoundingClientRect().right < 0"));
  const byRole = (map, role) => map.elements.find(entry => entry.role === role)?.name;
  assert.equal(byRole(await read('page'), 'heading'), 'Reachable leftward text');
  const initialViewport = await read('viewport');
  assert.equal(byRole(initialViewport, 'heading'), undefined);
  assert.equal(byRole(initialViewport, 'button'), 'Reachable leftward text');
  await browser.evaluate('window.scrollTo(-document.scrollingElement.scrollWidth, 0)');
  assert.equal(byRole(await read('viewport'), 'heading'), 'Reachable leftward text');
});

test('native buttons omit captions displaced or clipped within their face', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      input { display:block; appearance:none; background:white; color:black; border:0; padding:0;
        margin:8px; width:360px; height:38px; font:20px monospace;
        text-align:left; white-space:nowrap; overflow:hidden }
      #indent { text-indent:2000px }
      #line { height:16px; line-height:100px }
      #suffix { width:8ch }
    </style>
    <input id="indent" type="button" value="Displaced native caption">
    <input id="line" type="button" value="Vertical native caption">
    <input id="suffix" type="button" value="Clipped native suffix">
    <input type="button" value="Visible native caption">`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.deepEqual(map.elements.filter(entry => entry.role === 'button').map(entry => entry.name),
      ['', '', '', 'Visible native caption']);
  }
});

test('a customizable picker never exports raw option text or accepts a stale native option ref',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': `<!doctype html><style>
        select.custom, select.custom::picker(select) { appearance:base-select }
      </style><select><option selected>Standard</option><option>Express</option></select>`,
    }, [mockPort, ...scripts]);
    await browser.load('/');
    const read = scope => browser.evaluate(`readData({scope:'${scope}'})`, true);
    const native = await read('page');
    const picker = native.elements.find(entry => entry.role === 'combobox');
    assert.deepEqual(picker.options.map(option => option.name), ['Standard', 'Express']);
    await browser.evaluate(`(() => {
      const select = document.querySelector('select');
      select.classList.add('custom');
      select.options[1].insertAdjacentHTML('beforeend', '<span style="display:none">Unpainted rich option text</span>');
    })()`);
    assert.equal(await browser.evaluate("getComputedStyle(document.querySelector('select')).appearance"), 'base-select');
    assert.match(await browser.evaluate("document.querySelector('select').options[1].label"), /Unpainted rich option text/);
    for (const scope of ['page', 'viewport']) {
      const map = await read(scope);
      const current = map.elements.find(entry => entry.ref === picker.ref);
      assert.equal(current.options, undefined);
      assert.doesNotMatch(JSON.stringify(map.elements), /Unpainted rich option text/);
    }
    const oldChoice = { action: 'select', ref: picker.ref, option: picker.options[1].ref, snapshot: native.id };
    const prepared = await browser.evaluate(`call('input-prepare', ${JSON.stringify(oldChoice)}).data`, true);
    assert.equal(prepared.eligible, false);
    assert.equal(prepared.choice, null);
  });

test('large pages and large deltas stay within the serialized map budget', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html>' + '<button>Catalogue result with a deliberately long accessible title.</button>'.repeat(2000),
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'page'})", true);
  const estimate = data => (JSON.stringify(data).match(/[A-Za-z0-9 ]+|[^A-Za-z0-9 ]/gu) ?? [])
    .reduce((count, piece) => count + (/^[A-Za-z0-9 ]/.test(piece)
      ? Math.ceil(piece.length / 3) : Buffer.byteLength(piece)), 0);
  assert.equal(map.truncated, true);
  assert.ok(estimate(map) <= 6000 && estimate(map) > 5800);
  await browser.evaluate("for (const button of document.querySelectorAll('button')) button.textContent = 'Replaced title.'");
  const delta = await browser.evaluate(`readData({scope:'page',sinceLast:${JSON.stringify(map.id)}})`, true);
  assert.ok(estimate(delta) <= 6000);
  assert.ok(delta.elements.every(entry => entry.name === 'Replaced title.'));
});

test('collapsed content and credential choices stay private while address sections remain distinct',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': `<!doctype html>
        <details id="extra"><summary>More results</summary>
          <button id="closed-label">Additional details</button><summary>Second summary</summary>
        </details>
        <button aria-labelledby="closed-label">Fallback button</button>
        <label>Address <input autocomplete="section-primary shipping street-address"></label>
        <label>Other address <input autocomplete="section-secondary shipping street-address"></label>
        <label>Expiry <select id="month"><option>April</option><option selected>November</option></select></label>`,
    }, [mockPort, ...scripts]);
    await browser.load('/');
    const read = (scope = 'page') => browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    const closed = await read('viewport');
    const names = closed.elements.map(entry => entry.name);
    assert.ok(names.includes('More results') && names.includes('Fallback button'));
    assert.ok(!names.includes('Additional details') && !names.includes('Second summary'));
    assert.deepEqual(closed.elements.filter(entry => entry.autocomplete).map(entry => entry.autocomplete),
      ['section-primary shipping street-address', 'section-secondary shipping street-address']);

    const month = closed.elements.find(entry => entry.role === 'combobox');
    assert.ok(month.options.some(option => option.name === 'November' && option.selected));
    const oldOption = month.options.find(option => option.selected);
    await browser.evaluate("document.querySelector('#month').setAttribute('autocomplete', 'cc-exp-month')");
    const privateMap = await read();
    const privateMonth = privateMap.elements.find(entry => entry.ref === month.ref);
    assert.equal(privateMonth.value, '••••');
    assert.equal(privateMonth.options, undefined);
    assert.doesNotMatch(JSON.stringify(privateMap.elements), /April|November/);
    const scoped = async (ref, snapshot) => browser.evaluate(`callAsync('read', {scope:'element',element:${JSON.stringify(ref)},snapshot:${JSON.stringify(snapshot)}})`, true);
    assert.equal((await scoped(oldOption.ref, closed.id)).ok, false);

    await browser.evaluate("document.querySelector('#extra').open = true");
    const open = await read();
    const details = open.elements.find(entry => entry.name === 'Additional details');
    assert.ok(details);
    await browser.evaluate("document.querySelector('#extra').open = false");
    assert.equal((await scoped(details.ref, open.id)).ok, false);
  });

test('credential discovery includes hidden subtrees and outlasts the visible traversal budget', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><button>HiddenCredential</button><button>LateCredential</button>' +
      '<div hidden><input type="password" value="HiddenCredential"></div>' +
      '<div></div>'.repeat(12_001) + '<input type="password" value="LateCredential">',
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const result = await browser.evaluate("callAsync('read', {scope:'page'})", true);
  assert.ok(result.ok && result.data.truncated);
  assert.equal(result.data.elements.filter(entry => entry.role === 'button' && entry.name === '••••').length, 2);
  assert.doesNotMatch(JSON.stringify(result), /HiddenCredential|LateCredential/);
  await browser.evaluate("document.body.insertAdjacentHTML('beforeend', '<div></div>'.repeat(20000))");
  const exhausted = await browser.evaluate("callAsync('read', {scope:'page'})", true);
  assert.equal(exhausted.ok, false);
});

async function screenshotSample(browser, clip) {
  // Capture the viewport before sampling it. Clipping the compositor capture
  // itself can remove the off-sample backdrop or glyph source we are testing.
  await browser.evaluate('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
  const { data } = await browser.command('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
  if (!clip) return data;
  return browser.evaluate(`(async () => {
    const image = new Image();
    image.src = 'data:image/png;base64,${data}';
    await image.decode();
    const clip = ${JSON.stringify(clip)};
    const scaleX = image.width / visualViewport.width, scaleY = image.height / visualViewport.height;
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(clip.width * scaleX);
    canvas.height = Math.round(clip.height * scaleY);
    canvas.getContext('2d').drawImage(image, clip.x * scaleX, clip.y * scaleY,
      canvas.width, canvas.height, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/png').split(',')[1];
  })()`);
}

async function screenshotHasRed(browser, clip) {
  const data = await screenshotSample(browser, clip);
  return browser.evaluate(`(async () => {
    const image = new Image();
    image.src = 'data:image/png;base64,${data}';
    await image.decode();
    const context = new OffscreenCanvas(image.width, image.height).getContext('2d');
    context.drawImage(image, 0, 0);
    const pixels = context.getImageData(0, 0, image.width, image.height).data;
    return pixels.some((channel, index) => index % 4 === 0 && channel > 230 &&
      pixels[index + 1] < 20 && pixels[index + 2] < 20);
  })()`);
}

test('backdrop filters cannot reproduce private pixels outside their screenshot covers', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      #private { position:fixed; left:118px; top:80px; width:100px; height:100px; background:red }
      #glass { position:fixed; left:110px; top:72px; width:310px; height:118px; z-index:1; pointer-events:none }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px;
        appearance:none; border:0; background:white; color:black }
      </style><div id="private" contenteditable></div><button aria-label="Review backdrop">Review backdrop</button><div id="glass"></div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(element => element.name === 'Review backdrop');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
  const sample = { x: 221, y: 100, width: 22, height: 44, scale: 1 };
  const pixels = () => screenshotSample(browser, sample);
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const plain = await pixels();
  assert.equal(await screenshotHasRed(browser), true);
  const ordinary = await begin();
  assert.ok(ordinary);
  assert.equal(await screenshotHasRed(browser), false, 'ordinary full capture masks the private source');
  assert.equal(await end(ordinary), true);

  const enable = priority => browser.evaluate(
    `document.getElementById('glass').style.setProperty('backdrop-filter', 'blur(18px)', ${JSON.stringify(priority)})`);
  await enable('');
  const filtered = await pixels();
  assert.notEqual(filtered, plain, 'the separate filter carries private color into the disjoint crop');
  await browser.evaluate("document.getElementById('private').style.backgroundColor = 'white'");
  assert.equal(await pixels(), plain, 'changing only the private backdrop removes the copied color');
  await browser.evaluate("document.getElementById('private').style.removeProperty('background-color')");
  assert.equal(await begin(), null);

  const cropped = await begin(crop);
  assert.ok(cropped);
  const backdrop = () => browser.evaluate("getComputedStyle(document.getElementById('glass')).backdropFilter");
  assert.equal(await backdrop(), 'none');
  assert.equal(await pixels(), plain);
  assert.equal(await end(cropped), true);
  assert.equal(await backdrop(), 'blur(18px)');
  assert.equal(await pixels(), filtered);

  await enable('important');
  assert.equal(await begin(crop), null, 'an author filter that survives the crop cascade refuses capture');
  assert.equal(await backdrop(), 'blur(18px)');
  assert.equal(await pixels(), filtered);
});

test('CSS mask and clip sources cannot reproduce private silhouettes in full or cropped captures', { timeout: 30_000 }, async t => {
  const secret = 'MaskFixture';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      svg { position:fixed; left:20px; top:100px; overflow:hidden }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px;
        appearance:none; border:0; background:white; color:black; text-align:right }
      #ink { position:fixed; left:240px; top:100px; width:200px; height:60px;
        background:red; z-index:1; pointer-events:none }
      #outside { position:fixed; left:650px; top:100px; width:60px; height:60px;
        background:green; clip-path:circle(20px) }
      </style><input type="password" value="${secret}" hidden>
      <svg width="180" height="60"><defs>
        <mask id="fixture-mask" maskUnits="userSpaceOnUse" x="0" y="0" width="200" height="60" style="mask-type:alpha">
          <text id="mask-source" x="4" y="42" fill="white" style="font:bold 25px monospace">${secret}</text>
        </mask>
        <clipPath id="fixture-clip" clipPathUnits="userSpaceOnUse">
          <text id="clip-source" x="4" y="42" style="font:bold 25px monospace">${secret}</text>
        </clipPath>
      </defs></svg>
      <button aria-label="Review mask">Review mask</button><div id="ink" aria-hidden="true"></div><div id="outside"></div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(element => element.name === 'Review mask');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
  const sample = { x: 240, y: 100, width: 200, height: 60, scale: 1 };
  const pixels = async () => (await browser.command('Page.captureScreenshot', { format: 'png', clip: sample })).data;
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const computed = property => browser.evaluate(
    `getComputedStyle(document.getElementById('ink')).getPropertyValue(${JSON.stringify(property)})`);
  const setShape = (property, value) => browser.evaluate(
    `document.getElementById('ink').style.setProperty(${JSON.stringify(property)}, ${JSON.stringify(value)})`);
  const changeSource = (source, value) => browser.evaluate(
    `document.getElementById(${JSON.stringify(source)}).textContent = ${JSON.stringify(value)}`);

  assert.ok(await browser.evaluate(`document.querySelector('svg').getBoundingClientRect().right < ${crop.rect[0]}`));
  assert.ok(await browser.evaluate(`document.getElementById('outside').getBoundingClientRect().left > ${crop.rect[2]}`));
  const solid = await pixels();
  for (const [property, source, resource] of [
    ['mask-image', 'mask-source', 'fixture-mask'], ['clip-path', 'clip-source', 'fixture-clip'],
  ]) {
    await setShape(property, `url(#${resource})`);
    const original = await computed(property);
    assert.ok(original.includes(`#${resource}`));
    const silhouette = await pixels();
    assert.notEqual(silhouette, solid, property + ': the separate source shapes the destination');
    assert.equal(await screenshotHasRed(browser, sample), true, property + ': the silhouette paints');
    await changeSource(source, 'Alternate');
    assert.notEqual(await pixels(), silhouette, property + ': changing the source glyphs changes destination pixels');
    await changeSource(source, secret);
    assert.equal(await pixels(), silhouette);

    for (const options of [undefined, crop]) {
      assert.equal(await begin(options), null, property);
      assert.equal(await computed(property), original);
      assert.equal(await pixels(), silhouette);
    }
    await setShape(property, '');
    assert.equal(await computed(property), 'none');
  }

  async function verifyOrdinaryCapture(expectedPixels) {
    for (const options of [undefined, crop]) {
      const proof = await begin(options);
      assert.ok(proof);
      assert.equal(await pixels(), expectedPixels);
      assert.equal(await end(proof), true);
    }
  }
  await verifyOrdinaryCapture(solid);
  await setShape('clip-path', 'inset(5px)');
  const basicShape = await pixels();
  assert.notEqual(basicShape, solid);
  assert.equal(await screenshotHasRed(browser, sample), true);
  await verifyOrdinaryCapture(basicShape);
});

test('SVG filter images cannot reproduce private pixels in full or cropped captures', { timeout: 30_000 }, async t => {
  const secret = 'FilterFixture';
  const image = value => 'data:image/svg+xml,' + encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="200" height="60">
      <text x="4" y="42" fill="red" style="font:bold 25px monospace">${value}</text></svg>`);
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      svg { position:fixed; left:10px; top:100px; overflow:hidden }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px;
        appearance:none; border:0; background:white; color:black; text-align:right }
      #ink { position:fixed; left:240px; top:100px; width:200px; height:60px;
        background:blue; z-index:1; pointer-events:none }
      </style><input type="password" value="${secret}" hidden>
      <svg width="200" height="60"><defs>
        <filter id="fixture-filter" x="0" y="0" width="100%" height="100%" primitiveUnits="objectBoundingBox">
          <feImage id="filter-source" href="${image(secret)}" x="0" y="0" width="1" height="1" preserveAspectRatio="none"/>
        </filter>
      </defs><image href="${image(secret)}" width="200" height="60"/></svg>
      <button aria-label="Review filter">Review filter</button><div id="ink" aria-hidden="true"></div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(element => element.name === 'Review filter');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
  const sample = { x: 240, y: 100, width: 200, height: 60, scale: 1 };
  const pixels = async () => (await browser.command('Page.captureScreenshot', { format: 'png', clip: sample })).data;
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const computed = () => browser.evaluate("getComputedStyle(document.getElementById('ink')).filter");
  const setFilter = (value, priority = '') => browser.evaluate(
    `document.getElementById('ink').style.setProperty('filter', ${JSON.stringify(value)}, ${JSON.stringify(priority)})`);
  const changeSource = value => browser.evaluate(`(async () => {
    const source = new Image();
    source.src = ${JSON.stringify(image(value))};
    await source.decode();
    document.getElementById('filter-source').setAttribute('href', source.src);
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  })()`);

  assert.ok(await browser.evaluate(`document.querySelector('svg').getBoundingClientRect().right < ${crop.rect[0]}`));
  const solid = await pixels();
  const reference = 'brightness(1) url(#fixture-filter)';
  await setFilter(reference);
  const original = await computed();
  assert.match(original, /#fixture-filter/);
  const filtered = await pixels();
  assert.notEqual(filtered, solid);
  assert.equal(await screenshotHasRed(browser, sample), true, 'the separate image paints private glyphs on the destination');
  await changeSource('Alternate');
  assert.notEqual(await pixels(), filtered, 'changing only the filter image changes destination pixels');
  await changeSource(secret);
  assert.equal(await pixels(), filtered);
  assert.equal(await begin(), null);

  const suppressed = await begin(crop);
  assert.ok(suppressed);
  assert.equal(await computed(), 'none');
  assert.equal(await pixels(), solid);
  assert.equal(await end(suppressed), true);
  assert.equal(await computed(), original);
  assert.equal(await pixels(), filtered);

  await setFilter(reference, 'important');
  assert.equal(await begin(crop), null);
  assert.equal(await computed(), original);
  assert.equal(await pixels(), filtered);

  await setFilter('brightness(0.5)', 'important');
  const dimmed = await pixels();
  assert.notEqual(dimmed, solid);
  for (const options of [undefined, crop]) {
    const ordinary = await begin(options);
    assert.ok(ordinary);
    assert.equal(await computed(), 'brightness(0.5)');
    assert.equal(await pixels(), dimmed);
    assert.equal(await end(ordinary), true);
  }
});

test('transformed DOM text and native captions cannot paint a known credential in captures', { timeout: 30_000 }, async t => {
  const markup = element => `<!doctype html><style>
    body { margin:0; background:white }
    button { position:fixed; left:220px; top:80px; width:400px; height:100px; background:white; color:black }
    #caption { position:fixed; left:242px; top:92px; width:210px; height:36px; margin:0; padding:0; border:0;
      appearance:none; background:transparent; text-align:left; color:red; font:bold 23px/36px monospace; z-index:1 }
    </style><input type="password" value="EXACTFIXTURE" hidden>
    <button aria-label="Review text" style="text-align:right">Review text</button>${element}`;
  const browser = await fixtureBrowser(t, {
    '/text': markup('<p id="caption"><span>exact</span>fixture</p>'),
    '/native': markup('<input id="caption" type="button" value="exactfixture">'),
  }, [mockPort, ...scripts]);
  const sample = { x: 240, y: 92, width: 218, height: 36, scale: 1 };
  const pixels = async () => (await browser.command('Page.captureScreenshot', { format: 'png', clip: sample })).data;
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const transform = () => browser.evaluate("getComputedStyle(document.getElementById('caption')).textTransform");
  for (const path of ['/text', '/native']) {
    await browser.load(path);
    const map = await browser.evaluate("readData({scope:'viewport'})", true);
    const target = map.elements.find(element => element.name === 'Review text');
    assert.ok(target);
    const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
    const publicPixels = await pixels();
    assert.equal(await screenshotHasRed(browser, sample), true, path + ': the ordinary caption paints');
    const full = await begin();
    assert.ok(full, path);
    assert.equal(await pixels(), publicPixels, path + ': ordinary full capture preserves the public caption');
    assert.equal(await end(full), true, path);

    const uppercase = priority => browser.evaluate(
      `document.getElementById('caption').style.setProperty('text-transform', 'uppercase', ${JSON.stringify(priority)})`);
    await uppercase('');
    assert.equal(await transform(), 'uppercase');
    const privatePixels = await pixels();
    assert.notEqual(privatePixels, publicPixels, path + ': uppercase changes the rendered caption');
    assert.equal(await begin(), null, path);

    const cropped = await begin(crop);
    assert.ok(cropped, path);
    assert.equal(await transform(), 'none');
    assert.equal(await pixels(), publicPixels, path);
    assert.equal(await end(cropped), true, path);
    assert.equal(await transform(), 'uppercase');
    assert.equal(await pixels(), privatePixels, path);

    await uppercase('important');
    assert.equal(await begin(crop), null, path + ': crop refuses a remaining transform');
    assert.equal(await transform(), 'uppercase', path);
    assert.equal(await pixels(), privatePixels, path);
  }
});

test('list marker paint needs a live capture proof even with normal content', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body, ol { margin:0; padding:0; background:white }
      @counter-style fixture-code { system:cyclic; symbols:"381642"; suffix:" " }
      #entry, #generated { position:fixed; left:620px; top:105px; width:150px; z-index:1;
        font:bold 28px/36px monospace }
      #entry { list-style-type:disc }
      #entry::marker { color:red }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px; background:white; color:black }
      </style><input type="password" value="381642" hidden>
      <ol><li id="entry">Catalogue entry</li></ol><div id="generated"></div>
      <button aria-label="Review markers">Review markers</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(element => element.name === 'Review markers');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
  const clip = { x: 220, y: 80, width: 400, height: 100, scale: 1 };
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const rawMask = () => browser.evaluate('lemmaPageMap.screenshotMask()', true);
  assert.ok(await rawMask(), 'an ordinary fixed bullet is available to an unmodified full capture');
  for (const options of [undefined, crop]) {
    const proof = await begin(options);
    assert.ok(proof);
    assert.equal(await end(proof), true);
  }

  const values = ['fixture-code', 'decimal'];
  const anonymous = 'symbols(cyclic "381642")';
  if (await browser.evaluate(`CSS.supports('list-style-type', ${JSON.stringify(anonymous)})`)) values.push(anonymous);
  for (const listStyleType of values) {
    await browser.evaluate(`{
      const entry = document.getElementById('entry');
      entry.value = 381642;
      entry.style.listStyleType = ${JSON.stringify(listStyleType)};
    }`);
    const marker = await browser.evaluate(`(() => {
      const entry = document.getElementById('entry');
      return [entry.getBoundingClientRect().left, getComputedStyle(entry, '::marker').content];
    })()`);
    assert.deepEqual(marker, [620, 'normal'], listStyleType);
    assert.equal(await screenshotHasRed(browser, clip), true, listStyleType + ': marker paint reaches outside the list item');
    assert.equal(await rawMask(), null, listStyleType);
    for (const options of [undefined, crop]) {
      const proof = await begin(options);
      assert.ok(proof, listStyleType);
      assert.equal(await browser.evaluate("getComputedStyle(document.getElementById('entry'), '::marker').content"), 'none');
      assert.equal(await screenshotHasRed(browser, options ? clip : undefined), false, listStyleType);
      assert.equal(await end(proof), true, listStyleType);
      assert.equal(await screenshotHasRed(browser, clip), true, listStyleType + ': ending capture restores the marker');
    }
  }

  await browser.evaluate(`{
    const style = document.createElement('style');
    style.textContent = '#entry::marker {content:normal!important}';
    document.head.append(style);
  }`);
  assert.equal(await begin(), null, 'full capture refuses a remaining marker');
  assert.equal(await begin(crop), null, 'a winning marker declaration also refuses the crop');

  await browser.evaluate(`{
    document.getElementById('entry').hidden = true;
    const style = document.createElement('style');
    style.textContent = '#generated::before {content:"";display:list-item;list-style-type:fixture-code;color:red}';
    document.head.append(style);
  }`);
  assert.equal(await screenshotHasRed(browser, clip), true, 'an empty generated list item still paints its marker');
  assert.equal(await begin(), null);
  assert.equal(await begin(crop), null);
});

test('an image propagated to the canvas cannot escape screenshot or approval crop masks', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      html, body { margin:0; height:16px }
      body { background:white }
      button { position:fixed; left:100px; top:80px; width:300px; height:100px; appearance:none;
        border:0; color:black; background:transparent }
      </style><button aria-label="Review canvas">Review canvas</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const ref = map.elements.find(entry => entry.name === 'Review canvas').ref;
  const crop = { ref, snapshot: map.id, rect: [100, 80, 400, 180] };
  const clip = { x: 100, y: 80, width: 300, height: 100, scale: 1 };
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  const ordinary = await begin();
  assert.ok(ordinary);
  assert.equal(await end(ordinary), true);

  const tile = '<svg xmlns="http://www.w3.org/2000/svg" width="4" height="4"><rect width="4" height="4" fill="red"/></svg>';
  const src = 'data:image/svg+xml,' + encodeURIComponent(tile);
  await browser.evaluate(`(async () => {
    const tile = new Image();
    tile.src = ${JSON.stringify(src)};
    await tile.decode();
  })()`);
  for (const [source, image] of [['document.body', `url("${src}")`],
    ['document.documentElement', 'linear-gradient(red,red)']]) {
    const setImage = priority => browser.evaluate(
      `${source}.style.setProperty('background-image', ${JSON.stringify(image)}, ${JSON.stringify(priority)})`);
    await setImage('');
    assert.ok(await browser.evaluate(`${source}.getBoundingClientRect().bottom < ${clip.y}`));
    assert.equal(await screenshotHasRed(browser, clip), true, source + ': canvas paint extends beyond the box');
    assert.equal(await begin(), null, source);

    const proof = await begin(crop);
    assert.ok(proof, source);
    assert.equal(await browser.evaluate(`getComputedStyle(${source}).backgroundImage`), 'none');
    assert.equal(await screenshotHasRed(browser, clip), false, source);
    assert.equal(await end(proof), true, source);
    assert.equal(await screenshotHasRed(browser, clip), true, source + ': ending capture restores the source');

    await setImage('important');
    assert.equal(await begin(crop), null, source + ': a winning image declaration refuses the crop');
    assert.equal(await screenshotHasRed(browser, clip), true, source);
    await browser.evaluate(`${source}.style.removeProperty('background-image')`);
  }
});

test('private SVG descendants outside the viewport are excluded from full capture and crops', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      svg { position:fixed; left:24px; top:24px; z-index:1; overflow:hidden }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px; background:white; color:black }
      </style><svg width="80" height="48">
        <rect x="8" y="8" width="30" height="24" fill="red"/>
        <g transform="translate(250 72)"><rect width="96" height="36" fill="red"/></g>
      </svg><button aria-label="Review graphic">Review graphic</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(element => element.name === 'Review graphic');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [220, 80, 620, 180] };
  const clip = { x: 220, y: 80, width: 400, height: 100, scale: 1 };
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  assert.equal(await screenshotHasRed(browser), true, 'the clipped SVG still paints within its own viewport');
  assert.equal(await screenshotHasRed(browser, clip), false);
  const ordinary = await begin();
  assert.ok(ordinary);
  assert.ok(ordinary.rectangles.some(rect => rect.join(',') === '24,24,104,72'));
  assert.equal(await screenshotHasRed(browser), false);
  assert.equal(await end(ordinary), true);

  const overflow = priority => browser.evaluate(
    `document.querySelector('svg').style.setProperty('overflow', 'visible', ${JSON.stringify(priority)})`);
  await overflow('');
  assert.equal(await browser.evaluate("document.querySelector('svg').getBoundingClientRect().right"), 104);
  assert.equal(await screenshotHasRed(browser, clip), true, 'the descendant paints beyond the SVG viewport into the crop');
  assert.equal(await begin(), null);
  const cropped = await begin(crop);
  assert.ok(cropped);
  assert.equal(await browser.evaluate("getComputedStyle(document.querySelector('svg')).overflow"), 'hidden');
  assert.equal(await screenshotHasRed(browser, clip), false);
  assert.equal(await end(cropped), true);
  assert.equal(await screenshotHasRed(browser, clip), true, 'ending capture restores the page viewport behavior');

  await overflow('important');
  assert.equal(await begin(crop), null, 'the crop refuses if the live SVG viewport still allows overflow');
  assert.equal(await screenshotHasRed(browser, clip), true);
});

test('private top-layer paint through pruned ancestors refuses screenshots and crops', { timeout: 30_000 }, async t => {
  const target = '<button style="position:fixed;left:40px;top:50px;width:160px;height:60px">Review crop</button>';
  const privateInput = '<input type="password" value="FixtureLayer" style="appearance:none;background:#f00;width:90px;height:32px">';
  const browser = await fixtureBrowser(t, {
    '/popover': `<!doctype html>${target}<div style="opacity:0">
      <div id="layer" popover="manual" style="position:fixed;inset:110px auto auto 270px;margin:0">${privateInput}</div>
      </div>`,
    '/dialog': `<!doctype html>${target}
      <iframe src="/nested-layer" style="position:fixed;left:270px;top:110px;width:200px;height:150px;border:0"></iframe>`,
    '/nested-layer': '<!doctype html><div id="host"></div>',
  }, [mockPort, ...scripts]);
  const full = () => browser.evaluate('lemmaPageCapture.begin()', true);
  const end = proof => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true);
  for (const kind of ['popover', 'dialog']) {
    await browser.load('/' + kind);
    await browser.evaluate(`{
      let layer = document.getElementById('layer');
      if (!layer) {
        const host = document.querySelector('iframe').contentDocument.getElementById('host');
        const root = host.attachShadow({mode:'closed'});
        closedRoots.set(host, root);
        root.innerHTML = ${JSON.stringify(`<style>dialog::backdrop { background:transparent }</style>
          <div style="opacity:0"><dialog style="position:fixed;inset:24px auto auto 25px;margin:0">${privateInput}</dialog></div>`)};
        layer = root.querySelector('dialog');
      }
      globalThis.openPrivateLayer = () => layer.localName === 'dialog' ? layer.showModal() : layer.showPopover();
      globalThis.closePrivateLayer = () => layer.localName === 'dialog' ? layer.close() : layer.hidePopover();
    }`, true);
    const map = await browser.evaluate("readData({scope:'viewport'})", true);
    const ref = map.elements.find(element => element.name === 'Review crop').ref;
    const crop = { snapshot: map.id, ref, rect: [40, 50, 200, 110] };
    const cropped = () => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
    const ordinary = await full();
    assert.ok(ordinary);
    assert.equal(await end(ordinary), true);

    await browser.evaluate('openPrivateLayer()', true);
    assert.equal(await screenshotHasRed(browser), true, kind + ': private pixels survive the ancestor opacity');
    assert.equal(await full(), null, kind);
    assert.equal(await cropped(), null, kind);
    await browser.evaluate('closePrivateLayer()', true);
    assert.equal(await screenshotHasRed(browser), false);

    const recovered = await cropped();
    assert.ok(recovered, kind + ': an ordinary crop is available after the top layer closes');
    assert.equal(await end(recovered), true);
    const inFlight = await full();
    assert.ok(inFlight);
    await browser.evaluate('openPrivateLayer(); closePrivateLayer();', true);
    assert.equal(await end(inFlight), false, kind + ': a top layer transition revokes an in-flight capture');
  }
});

test('a top-layer cover prevents covered captions and derived names from being published', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white } h1 { margin:0; height:64px; font:24px/56px sans-serif }
      #cover { position:fixed; inset:0 auto auto 0; width:380px; height:64px; padding:0; margin:0; border:0; background:white }
      </style><h1 id="caption">Top-layer private caption</h1>
      <div style="opacity:0"><div id="cover" popover="manual"></div></div>
      <button aria-labelledby="caption">Catalogue fallback</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = scope => browser.evaluate(`callAsync('read', {scope:'${scope}'})`, true);
  const picture = () => screenshotSample(browser, { x: 0, y: 0, width: 360, height: 64, scale: 1 });
  async function verify(visible) {
    const withCaption = await picture();
    await browser.evaluate("document.getElementById('caption').style.visibility = 'hidden'");
    assert.equal(withCaption !== await picture(), visible, 'actual caption paint');
    await browser.evaluate("document.getElementById('caption').style.visibility = ''");
    for (const scope of ['viewport', 'page']) {
      const reply = await read(scope);
      if (visible) {
        assert.equal(reply.data.elements.find(element => element.role === 'heading').name, 'Top-layer private caption');
        assert.equal(reply.data.elements.find(element => element.role === 'button').name, 'Top-layer private caption');
      } else {
        assert.equal(reply.ok, false);
        assert.doesNotMatch(JSON.stringify(reply), /Top-layer private caption/);
      }
    }
  }
  await verify(true);
  const { data: ordinary } = await read('page');
  await browser.evaluate("document.getElementById('cover').showPopover()");
  await verify(false);
  const validation = await browser.evaluate(`callAsync('read-validate', {snapshot:${JSON.stringify(ordinary.id)}})`, true);
  assert.equal(validation.data, null);
  await browser.evaluate("document.getElementById('cover').hidePopover()");
  await verify(true);
  if (await browser.evaluate("CSS.supports('overlay','auto') && CSS.supports('transition-behavior','allow-discrete')")) {
    const pending = await browser.evaluate(`(async () => {
      const cover = document.getElementById('cover');
      cover.style.transition = 'overlay 20s allow-discrete, display 20s allow-discrete';
      cover.showPopover();
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      cover.hidePopover();
      return { open: cover.matches(':popover-open'), overlay: getComputedStyle(cover).overlay };
    })()`);
    assert.deepEqual(pending, { open: false, overlay: 'auto' });
    await verify(false);
    await browser.evaluate(`(async () => {
      const cover = document.getElementById('cover');
      // Finish the discrete exit before removing its transition declaration.
      // Removing the declaration alone need not retire the top-layer paint in
      // the same rendering update that starts the caption comparison.
      for (const animation of cover.getAnimations()) animation.finish();
      cover.style.removeProperty('transition');
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    })()`);
    assert.equal(await browser.evaluate("getComputedStyle(document.getElementById('cover')).overlay"), 'none');
    await verify(true);
  }
});

test('selected text and custom highlights cannot carry private paint into an approval crop', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      #echo { position:fixed; left:8px; top:8px; margin:0; z-index:1; color:black; font:32px/40px monospace }
      #echo::selection { text-shadow:220px 80px #f00 }
      #echo::highlight(fixture) { text-shadow:220px 80px #f00 }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px; background:white; color:black }
      </style><input type="password" value="FixtureHighlight" hidden>
      <p id="echo">FixtureHighlight</p><button>Review fixture</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.command('Emulation.setFocusEmulationEnabled', { enabled: true });
  const { elements, id } = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = elements.find(element => element.role === 'button');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: id, rect: [220, 80, 620, 180] };
  const cropImage = { x: 220, y: 80, width: 400, height: 100, scale: 1 };
  const begin = () => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  for (const mode of ['selection', 'custom']) {
    await browser.evaluate(`{
      const range = document.createRange();
      range.selectNodeContents(document.getElementById('echo'));
      if (${JSON.stringify(mode)} === 'selection') document.getSelection().addRange(range);
      else CSS.highlights.set('fixture', new Highlight(range));
    }`);
    assert.equal(await screenshotHasRed(browser, cropImage), true, mode + ': private highlight paint reaches the crop');
    assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null, mode);
    assert.equal(await begin(), null, mode);
    assert.equal(await screenshotHasRed(browser, cropImage), true, mode + ': refusal preserves the page’s highlight');
    await browser.evaluate("document.getSelection().removeAllRanges(); CSS.highlights.delete('fixture')");
    const proof = await begin();
    assert.ok(proof, mode + ': an ordinary crop is available after clearing the highlight');
    assert.equal(await screenshotHasRed(browser, cropImage), false);
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  }
});

test('selected native editors keep their redacted text report and refuse pixel capture', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      button { position:fixed; left:220px; top:80px; width:400px; height:100px; background:white; color:black }
      </style><input aria-label="Input fixture" autocomplete="one-time-code" value="FixtureInputSeed">
      <textarea aria-label="Textarea fixture" autocomplete="one-time-code">FixtureTextareaSeed</textarea>
      <p>Nested reset selection preserved</p><button>Review fixture</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const read = () => browser.evaluate("readData({scope:'viewport'})", true);
  const initial = await read();
  const target = initial.elements.find(element => element.role === 'button');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: initial.id, rect: [220, 80, 620, 180] };
  const begin = options => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(options)})`, true);
  for (const options of [undefined, crop]) {
    const proof = await begin(options);
    assert.ok(proof);
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  }

  for (const type of ['input', 'textarea']) {
    const editor = `document.querySelector('${type}')`;
    const selection = () => browser.evaluate(`(() => {
      const editor = ${editor};
      return [document.activeElement === editor, editor.selectionStart, editor.selectionEnd, editor.selectionDirection];
    })()`);
    await browser.evaluate(`${editor}.focus(); ${editor}.setSelectionRange(1, 3, 'backward');`);
    assert.deepEqual(await selection(), [true, 1, 3, 'backward'], type);

    const map = await read();
    assert.ok(map.elements.some(element => element.role === 'text' && element.name === 'Nested reset selection preserved'), type);
    const field = map.elements.find(element => element.role === 'textbox' && element.states?.focused);
    assert.equal(field?.name, 'Sensitive field', type);
    assert.equal(field.value, '••••', type);
    assert.doesNotMatch(JSON.stringify(map), /Fixture(?:Input|Textarea)Seed/, type);
    const validation = await browser.evaluate(`callAsync('read-validate', {snapshot:${JSON.stringify(map.id)}})`, true);
    assert.equal(validation.data?.snapshot, map.id, type);

    assert.equal(await begin(), null, type);
    assert.equal(await begin(crop), null, type);
    assert.deepEqual(await selection(), [true, 1, 3, 'backward'], type);
    await browser.evaluate(`${editor}.setSelectionRange(3, 3); ${editor}.blur();`);
  }
});

test('screenshots mask a private skipped element’s painted shell without traversing its contents', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      #private { position:absolute; left:120px; top:64px; width:100px; height:56px; background:#f00;
        border:6px solid #f00; content-visibility:hidden }
      #private::before { content:'Skipped generated value'; color:#f00; text-shadow:180px 0 #f00 }
      #skipped { position:fixed; left:460px; top:85px; width:36px; height:36px; background:#f00 }
      </style><div id="private" contenteditable><div id="skipped">Skipped fixture value</div></div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const [left, top, right, bottom] = await browser.evaluate(`(() => {
    const box = document.getElementById('private').getBoundingClientRect();
    return [box.left, box.top, box.right, box.bottom];
  })()`);
  assert.equal(await screenshotHasRed(browser), true, 'private paint remains on the skipped outer box');
  const proof = await browser.evaluate('lemmaPageCapture.begin()', true);
  assert.ok(proof);
  assert.deepEqual(proof.rectangles.slice(0, -1), [[left, top, right, bottom]]);
  assert.equal(await screenshotHasRed(browser), false);
  assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  assert.equal(await screenshotHasRed(browser), true);
});

test('border image outsets cannot carry private pixels into a screenshot or approval crop', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      #edge { position:fixed; left:170px; top:180px; width:64px; height:32px; box-sizing:border-box; z-index:5;
        border:8px solid transparent; border-image:linear-gradient(#f00, #f00) 1 / 8px / 90px }
      #target { position:fixed; left:60px; top:60px; width:300px; height:100px; box-sizing:border-box; z-index:1;
        background:white; color:black }
      </style><div id="edge" contenteditable></div><button id="target">Review fixture</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const targetClip = { x: 60, y: 60, width: 300, height: 100, scale: 1 };
  assert.equal(await screenshotHasRed(browser, targetClip), true, 'the private border image extends into a disjoint crop');
  assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null);
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(e => e.role === 'button');
  assert.ok(target);
  const crop = { ref: target.ref, snapshot: map.id, rect: [60, 60, 360, 160] };
  const begin = () => browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  const proof = await begin();
  assert.ok(proof);
  assert.deepEqual(proof.clip, crop.rect);
  assert.equal(await browser.evaluate("getComputedStyle(document.getElementById('edge')).borderImageSource"), 'none');
  assert.equal(await screenshotHasRed(browser, targetClip), false);
  assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  assert.equal(await screenshotHasRed(browser, targetClip), true, 'ending capture restores page paint');
  await browser.evaluate(`{
    const edge = document.getElementById('edge');
    edge.style.setProperty('border-image-source', 'linear-gradient(#f00, #f00)', 'important');
    edge.style.setProperty('border-image-outset', '90px', 'important');
  }`);
  assert.equal(await begin(), null, 'the crop is refused when private extent cannot be neutralized');
});

test('formatting pseudo shadows cannot carry credentials beyond screenshot covers', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      #echo { position:fixed; left:8px; top:8px; margin:0; z-index:1; pointer-events:none;
        color:black; font:32px/40px monospace }
      #target { position:fixed; left:220px; top:80px; width:400px; height:100px; box-sizing:border-box; background:white; color:black }
      </style><input type="password" value="FixtureShadow" hidden>
      <p id="echo">FixtureShadow</p><button id="target">Review fixture</button><style id="formatting"></style>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const redInCrop = () => screenshotHasRed(browser, { x: 220, y: 80, width: 400, height: 100, scale: 1 });
  for (const pseudo of ['::first-line', '::first-letter']) {
    await browser.evaluate(`document.querySelector('#formatting').textContent =
      '#echo${pseudo} { text-shadow:220px 80px rgb(255,0,0) }'`);
    assert.equal(await redInCrop(), true, pseudo + ': private glyph shadow reaches the target crop');
    assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null,
      pseudo + ': full-page proof refuses unbounded glyph ink');
    const map = await browser.evaluate("readData({scope:'viewport'})", true);
    const target = map.elements.find(entry => entry.role === 'button');
    assert.ok(target);
    const crop = { ref:target.ref, snapshot:map.id, rect:[220,80,620,180] };
    const proof = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
    assert.ok(proof, pseudo + ': a sanitized target crop remains available');
    assert.deepEqual(proof.clip, crop.rect);
    assert.equal(await browser.evaluate(`getComputedStyle(document.querySelector('#echo'), '${pseudo}').textShadow`), 'none');
    assert.equal(await redInCrop(), false, pseudo + ': crop contains no private glyph shadow');
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
    assert.equal(await redInCrop(), true, pseudo + ': original page styling is restored');
  }
});

test('a screenshot proof retires when the painted document changes', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><input id="private" type="password" value="FixtureOnly">
      <div><p id="echo">FixtureOnly</p></div>
      <button id="crop-target" style="position:fixed;left:500px;top:80px;width:200px;height:80px">Crop target</button>
      <div id="closed-host"></div>
      <p id="generated" data-value="FixtureOnly"></p>
      <div contenteditable style="width:40px;height:24px;position:relative;overflow:visible">
        <div id="editable-overflow" style="position:absolute;left:180px;top:12px;width:56px;height:30px;background:#ff00ff"></div>
      </div>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate(`{
    const host = document.querySelector('#closed-host');
    const shadow = host.attachShadow({mode:'closed'});
    closedRoots.set(host, shadow);
    shadow.innerHTML = '<input type="password" value="ClosedFixture"><p>ClosedFixture</p>';
  }`, true);
  const start = () => browser.evaluate('lemmaPageCapture.begin()', true);
  const end = id => browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(id)})`, true);
  const painted = async proof => {
    const { data } = await browser.command('Page.captureScreenshot', { format: 'png' });
    return browser.evaluate(`(async () => {
      const proof = ${JSON.stringify(proof)};
      const image = new Image();
      image.src = 'data:image/png;base64,${data}';
      await image.decode();
      const canvas = new OffscreenCanvas(image.width, image.height);
      const ctx = canvas.getContext('2d');
      ctx.drawImage(image, 0, 0);
      const sx = image.width / proof.view.width, sy = image.height / proof.view.height;
      return proof.rectangles.every(([l, t, r, b]) => {
        const left = Math.floor(l * sx), top = Math.floor(t * sy);
        const pixels = ctx.getImageData(left, top, Math.ceil(r * sx) - left, Math.ceil(b * sy) - top).data;
        return pixels.every((channel, index) => index % 4 === 3 ? channel === 255 :
          Math.abs(channel - proof.color[index % 4]) <= 2);
      });
    })()`, true);
  };
  const first = await start();
  assert.ok(first && first.rectangles.length >= 5);
  const overflow = await browser.evaluate(`(() => {
    const box = document.querySelector('#editable-overflow').getBoundingClientRect();
    return [box.left, box.top, box.right, box.bottom];
  })()`);
  assert.ok(first.rectangles.some(([l, t, r, b]) => l <= overflow[0] && t <= overflow[1] &&
    r >= overflow[2] && b >= overflow[3]), 'cover the private paint outside the editable box');
  assert.equal(await painted(first), true);
  assert.equal(await end(first.id), true);
  const second = await start();
  assert.notEqual(second.id, first.id);
  await browser.evaluate("document.querySelector('#private').style.transform = 'translateX(48px)'");
  assert.equal(await end(second.id), false);
  await browser.evaluate("document.querySelector('#echo').style.textShadow = '80px 50px black'");
  assert.equal(await start(), null);
  await browser.evaluate(`document.querySelector('#echo').style.textShadow = 'none';
    document.querySelector('#echo').parentElement.style.filter = 'drop-shadow(80px 50px black)'`);
  assert.equal(await start(), null);
  await browser.evaluate("document.querySelector('#echo').parentElement.style.filter = 'none'");
  await browser.evaluate(`{
    const style = document.createElement('style');
    style.id = 'generated-ink';
    style.textContent = '#generated::before { content: attr(data-value); }';
    document.head.append(style);
  }`);
  assert.equal(await start(), null);
  const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const target = map.elements.find(entry => entry.name === 'Crop target');
  assert.ok(target, 'the ordinary crop target remains visible beside generated ink');
  const crop = { ref: target.ref, snapshot: map.id, rect: await browser.evaluate(`(() => {
    const box = document.querySelector('#crop-target').getBoundingClientRect();
    return [box.left, box.top, box.right, box.bottom];
  })()`) };
  const scoped = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  assert.ok(scoped, 'a stable disjoint crop must obtain a proof after generated ink is suppressed');
  assert.deepEqual(scoped.clip, crop.rect);
  assert.equal(await painted(scoped), true);
  assert.equal(await end(scoped.id), true);
  assert.equal(await browser.evaluate("getComputedStyle(document.querySelector('#generated'), '::before').visibility"), 'visible');
  await browser.evaluate(`{
    document.querySelector('#generated').style.cssText =
      'position:fixed;left:420px;top:260px;width:130px;height:38px;margin:0;contain:paint;overflow:clip';
    document.querySelector('#generated-ink').sheet.cssRules[0].style.setProperty('visibility', 'visible', 'important');
  }`);
  assert.equal(await start(), null);
  const disjoint = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  assert.ok(disjoint, 'paint-contained generated ink outside the crop must preserve its proof');
  assert.deepEqual(disjoint.clip, crop.rect);
  assert.equal(await painted(disjoint), true);
  assert.equal(await end(disjoint.id), true);
  await browser.evaluate(`{
    const decoration = document.querySelector('#generated').appendChild(document.createElement('span'));
    decoration.textContent = 'Category';
    decoration.style.display = 'inline-block';
    decoration.animate([{opacity: 1, transform: 'rotate(0deg)'},
      {opacity: .5, transform: 'rotate(360deg)'}], {duration: 30_000});
  }`);
  assert.equal(await start(), null);
  const animated = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  assert.ok(animated, 'animation contained outside the crop must preserve its proof');
  assert.deepEqual(animated.clip, crop.rect);
  assert.equal(await painted(animated), true);
  assert.equal(await end(animated.id), true);
  await browser.evaluate(`{
    const popover = document.querySelector('#generated').appendChild(document.createElement('div'));
    popover.id = 'top-decoration';
    popover.popover = 'manual';
    popover.textContent = 'Popup decoration';
    popover.showPopover();
    popover.animate([{transform: 'none'}, {transform: 'rotate(90deg)'}], {duration: 30_000});
  }`);
  assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null);
  await browser.evaluate("document.querySelector('#top-decoration').remove()");
  await browser.evaluate(`document.querySelector('#generated').animate(
    [{transform: 'none'}, {transform: 'translateX(-420px)'}], {duration: 30_000})`);
  assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null);
  await browser.evaluate("document.querySelector('#generated').getAnimations().forEach(animation => animation.cancel())");
  await browser.evaluate(`Object.assign(document.querySelector('#generated').style, {
    left: '${crop.rect[0]}px', top: '${crop.rect[1]}px',
  })`);
  assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null);
  await browser.evaluate("document.getAnimations().forEach(animation => animation.cancel())");
  await browser.evaluate("document.querySelector('#generated-ink').remove()");
  await browser.command('Emulation.setPageScaleFactor', { pageScaleFactor: 1.5 });
  await browser.evaluate('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
  const zoomed = await start();
  assert.ok(zoomed);
  assert.equal(zoomed.view.scale, 1.5);
  assert.equal(await painted(zoomed), true);
  assert.equal(await end(zoomed.id), true);
});

test('same-color text stays out of viewport and page entries and referenced labels', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>body { background:white } .concealed { color:white }</style>
      <h1 id="concealed" class="concealed">Hidden white heading</h1>
      <button aria-labelledby="concealed">Visible fallback</button>
      <h2 id="same-paint" style="color:color(srgb 1 1 1)">Hidden sRGB heading</h2>
      <button aria-labelledby="same-paint">Visible sRGB fallback</button>
      <h2 class="concealed" style="background:#172839">Visible dark-background heading</h2>
      <div style="background:#172839"><iframe src="/transparent" style="width:450px;height:185px;border:0"></iframe></div>`,
    '/foreground-effects': `<!doctype html><style>body { background:white } .concealed { color:white }</style>
      <h2 id="shadowed" class="concealed" style="text-shadow:0 0 1px transparent">Hidden shadowed heading</h2>
      <button aria-labelledby="shadowed">Shadow fallback</button>
      <h2 id="outlined" class="concealed" style="-webkit-text-stroke:1px white">Hidden outlined heading</h2>
      <button aria-labelledby="outlined">Outline fallback</button>
      <h2 id="translucent" style="color:rgba(255,255,255,.5)">Hidden translucent heading</h2>
      <button aria-labelledby="translucent">Translucency fallback</button>`,
    '/transparent': `<!doctype html><style>body { color:white;color-scheme:light;margin:8px }</style>
      <h2 id="on-parent">Visible framed heading</h2>
      <button aria-labelledby="on-parent">Framed button</button>
      <h2 style="background:white">Hidden framed heading</h2>`,
    '/light-frame': `<!doctype html><style>body { background:white }</style>
      <iframe src="/transparent" style="width:450px;height:185px;border:0"></iframe>`,
    '/forced-color': `<!doctype html><style>body { background:white;forced-color-adjust:none } h1 { color:white }</style>
      <h1 id="concealed">Hidden heading under forced colors</h1>
      <button aria-labelledby="concealed">Forced colors fallback</button>`,
    '/default-canvas': `<!doctype html><h1 id="on-canvas" style="color:white">Hidden on default canvas</h1>
      <button aria-labelledby="on-canvas">Visible canvas fallback</button>`,
    '/layered-canvas': `<!doctype html><style>
      #backdrop { position:absolute;inset:0;background:#172839;pointer-events:none }
      #layered { position:relative;color:white }
      </style><div id="backdrop"></div><h1 id="layered">Visible layered heading</h1>
      <button aria-labelledby="layered">Layered button</button>`,
    '/generated-canvas': `<!doctype html><style>
      body::before { content:'';position:absolute;inset:0;background:#172839;pointer-events:none }
      #layered { position:relative;color:white }
      </style><h1 id="layered">Visible layered heading</h1>
      <button aria-labelledby="layered">Layered button</button>`,
    '/disjoint-decoration': `<!doctype html><style>
      body { background:white }
      body::after { content:'';display:table;clear:both }
      h1 { position:relative;color:white }
      .card { position:absolute;top:200px;left:20px;width:100px;height:60px;background:#172839;
        box-shadow:0 6px 14px #172839;transform:translateX(10px) }
      .rotated { position:absolute;top:200px;left:220px;width:100px;height:60px;background:#172839;
        box-shadow:0 6px 14px #172839;transform:rotateY(10deg) }
      .offset { position:absolute;top:240px;left:20px;width:100px;height:60px;
        box-shadow:0 125px 3px #172839,0 146px 6px rgba(0,0,0,.25) }
      .filtered { position:absolute;top:320px;filter:blur(4px) }
      .generated { position:absolute;top:420px;width:100px;height:30px;contain:paint }
      .generated::before { content:'';position:fixed;inset:0;background:#172839 }
      .generated span { position:absolute;top:-405px;width:140px;height:40px;background:#172839;box-shadow:0 0 3px #172839 }
      .positioned { position:absolute;top:520px;left:20px;width:100px;height:60px }
      .positioned::before { content:'';position:absolute;inset:0;background:#172839 }
      .positioned.overlap::before { top:-510px;bottom:510px }
      .badge { position:absolute;top:520px;right:20px;width:120px;height:45px;overflow:clip }
      .badge::after { content:'New';position:absolute;inset:0;color:white;background:#172839 }
      </style><div class="card"></div><div class="rotated"></div><div class="offset"></div><div class="filtered">Filtered decoration</div>
      <div class="generated"><span></span></div><div class="positioned"></div><aside class="badge"></aside>
      <h1 id="concealed">White heading beside decorations</h1>
      <button aria-labelledby="concealed">Decoration fallback</button>`,
    '/scaled-shadow': `<!doctype html><style>
      body { background:white }
      aside { position:absolute;top:240px;left:20px;width:160px;height:80px;transform:scale(1.4);
        box-shadow:0 125px 3px #222 }
      h1 { position:relative;color:white }
      </style><aside></aside><h1 id="concealed">White heading above scaled shadow</h1>
      <button aria-labelledby="concealed">Scaled shadow fallback</button>`,
    '/reordered-layer': `<!doctype html><style>
      body { background:white }
      section { display:grid }
      section > * { position:relative;grid-area:1/1 }
      .shade { order:2;background:#172839 }
      h1 { order:1;color:white }
      </style><section><div class="shade"></div><h1 id="concealed">Covered heading under grid shade</h1></section>
      <button aria-labelledby="concealed">Covered heading fallback</button>`,
    '/incomplete-backdrop': `<!doctype html><style>
      html, body { background:white }
      h1 { color:white }
      #clipped { height:0;padding:20px;background:#222;background-clip:content-box;margin:0 }
      aside { position:relative;background:#222;width:100px;height:20px }
      #overflowed { position:absolute;top:24px;left:10px;margin:0;white-space:nowrap }
      </style><h1 id="clipped">Heading outside its content-box paint</h1>
      <button aria-labelledby="clipped">Content-box fallback</button>
      <aside><h1 id="overflowed">Heading outside its ancestor paint</h1></aside>
      <button style="margin-top:55px" aria-labelledby="overflowed">Ancestor backdrop fallback</button>`,
    '/intervening-decoration': `<!doctype html><style>
      body { background:white }
      main { position:relative;background:#222;padding:8px }
      main::before { content:'';position:absolute;inset:0;background:white }
      h1 { position:relative;margin:0;color:white }
      </style><main><h1 id="concealed">Heading covered by generated white paint</h1></main>
      <button aria-labelledby="concealed">Generated paint fallback</button>`,
    '/overflow-clip': `<!doctype html><style>
      body { background:white }
      aside { position:relative;top:320px;width:160px;height:60px;margin-bottom:-60px;overflow:clip }
      aside > div { position:absolute;left:0;top:-320px;width:100vw;height:120px;background:#172839;pointer-events:none }
      h1 { position:relative;color:white }
      </style><aside><div></div></aside><h1 id="concealed">White heading near clipped paint</h1>
      <button aria-labelledby="concealed">Clipped paint fallback</button>`,
    '/outside-shadow': `<!doctype html><style>
      body { background:white }
      main { padding:40px;background:white;box-shadow:0 2px 3px #222 }
      h1 { color:white }
      </style><main><h1 id="concealed">Heading inside the outer shadow</h1>
      <button aria-labelledby="concealed">Outer shadow fallback</button></main>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const map = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    const names = map.elements.map(entry => entry.name);
    assert.ok(!names.includes('Hidden white heading'));
    assert.ok(!names.includes('Hidden sRGB heading'));
    assert.ok(names.includes('Visible fallback'));
    assert.ok(names.includes('Visible sRGB fallback'));
    assert.ok(names.includes('Visible dark-background heading'));
    for (const role of ['heading', 'button']) {
      assert.ok(map.elements.some(entry => entry.role === role && entry.name === 'Visible framed heading'));
    }
    assert.ok(!names.includes('Hidden framed heading'));
    assert.ok(map.hiddenTextRemoved >= 3);
  }
  await browser.load('/light-frame');
  for (const scope of ['viewport', 'page']) {
    const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    assert.ok(!data.elements.some(entry => entry.name === 'Visible framed heading'));
    assert.ok(data.elements.some(entry => entry.name === 'Framed button'));
  }
  await browser.command('Emulation.setEmulatedMedia', { features: [{ name: 'forced-colors', value: 'active' }] });
  await browser.load('/forced-color');
  assert.equal(await browser.evaluate("matchMedia('(forced-colors: active)').matches"), true);
  for (const scope of ['viewport', 'page']) {
    const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    assert.ok(!data.elements.some(entry => entry.name === 'Hidden heading under forced colors'));
    assert.ok(data.elements.some(entry => entry.name === 'Forced colors fallback'));
  }
  await browser.command('Emulation.setEmulatedMedia', { features: [] });
  for (const [path, hidden, fallback] of [
    ['/default-canvas', 'Hidden on default canvas', 'Visible canvas fallback'],
    ['/disjoint-decoration', 'White heading beside decorations', 'Decoration fallback'],
    ['/scaled-shadow', 'White heading above scaled shadow', 'Scaled shadow fallback'],
    ['/reordered-layer', 'Covered heading under grid shade', 'Covered heading fallback'],
    ['/incomplete-backdrop', 'Heading outside its content-box paint', 'Content-box fallback'],
    ['/incomplete-backdrop', 'Heading outside its ancestor paint', 'Ancestor backdrop fallback'],
    ['/overflow-clip', 'White heading near clipped paint', 'Clipped paint fallback'],
  ]) {
    await browser.load(path);
    for (const scope of ['viewport', 'page']) {
      const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
      const names = data.elements.map(entry => entry.name);
      assert.ok(!names.includes(hidden));
      assert.ok(names.includes(fallback));
    }
  }
  assert.equal(await browser.evaluate(`(() => {
    const paint = document.querySelector('aside > div').getBoundingClientRect();
    const heading = document.querySelector('h1').getBoundingClientRect();
    return paint.top < heading.bottom && heading.top < paint.bottom;
  })()`), true);
  // With the containing block outside the clip, the same backdrop is painted.
  await browser.evaluate("document.querySelector('aside').style.position='static'; document.querySelector('aside > div').style.top='0px'");
  for (const scope of ['viewport', 'page']) {
    const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    for (const role of ['heading', 'button']) {
      assert.ok(data.elements.some(entry => entry.role === role && entry.name === 'White heading near clipped paint'));
    }
  }
  await browser.load('/outside-shadow');
  for (const scope of ['viewport', 'page']) {
    const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
    assert.ok(!data.elements.some(entry => entry.name === 'Heading inside the outer shadow'));
    assert.ok(data.elements.some(entry => entry.name === 'Outer shadow fallback'));
  }
  for (const path of ['/layered-canvas', '/generated-canvas']) {
    await browser.load(path);
    for (const background of ['transparent', 'white']) {
      await browser.evaluate(`document.body.style.background = ${JSON.stringify(background)}`);
      for (const scope of ['viewport', 'page']) {
        const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
        for (const role of ['heading', 'button']) {
          assert.ok(data.elements.some(entry => entry.role === role && entry.name === 'Visible layered heading'));
        }
      }
    }
  }
  for (const [path, entries] of [
    ['/foreground-effects', [['Hidden shadowed heading', 'Shadow fallback'], ['Hidden outlined heading', 'Outline fallback'],
      ['Hidden translucent heading', 'Translucency fallback']]],
    ['/intervening-decoration', [['Heading covered by generated white paint', 'Generated paint fallback']]],
  ]) {
    await browser.load(path);
    for (const scope of ['viewport', 'page']) {
      const data = await browser.evaluate(`readData({scope:${JSON.stringify(scope)}})`, true);
      for (const [hidden, fallback] of entries) {
        assert.ok(!data.elements.some(entry => entry.name === hidden));
        assert.ok(data.elements.some(entry => entry.name === fallback));
      }
    }
  }
});

test('motion-path backdrops cannot expose hidden text or its referenced name', { timeout: 30_000 }, async t => {
  const common = `body { margin:0; min-height:100vh; background:white }
    h1 { position:absolute; margin:0; color:white; font:10px/14px monospace }
    button { position:absolute; left:500px; top:40px }`;
  const content = '<h1 id="caption">Path secret</h1><button aria-labelledby="caption">Motion path fallback</button>';
  const browser = await fixtureBrowser(t, {
    '/element': `<!doctype html><style>${common}
      #surface { position:absolute; left:0; top:0; width:300px; height:300px; background:#172839;
        offset-path:path('M 240 240 L 340 340'); offset-distance:0%; offset-rotate:auto }
      h1 { left:40px; top:40px }
      </style><div id="surface"></div>${content}`,
    '/generated': `<!doctype html><style>${common}
      body::before { content:''; position:absolute; inset:0; background:#172839;
        offset-path:path('M 320 240 L 420 340'); offset-distance:0%; offset-rotate:auto }
      h1 { left:8px; top:8px }
      </style>${content}`,
  }, [mockPort, ...scripts]);
  await browser.command('Emulation.setDeviceMetricsOverride', {
    width:640, height:480, deviceScaleFactor:1, mobile:false,
  });
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format:'png', clip:{ x:0, y:0, width:160, height:80, scale:1 },
  })).data;
  for (const kind of ['element', 'generated']) {
    await browser.load('/' + kind);
    assert.deepEqual(await browser.evaluate(`(() => {
      const style = ${kind === 'element' ? "getComputedStyle(document.querySelector('#surface'))" : "getComputedStyle(document.body, '::before')"};
      return { motion:style.offsetPath !== 'none', transform:style.transform, rotate:style.rotate };
    })()`), { motion:true, transform:'none', rotate:'none' });
    for (const visible of [false, true]) {
      if (visible) await browser.evaluate(`{
        const style = document.createElement('style');
        style.textContent = '${kind === 'element' ? '#surface' : 'body::before'} { offset-path:none }';
        document.head.append(style);
      }`);
      const shown = await picture();
      await browser.evaluate("document.querySelector('#caption').style.visibility = 'hidden'");
      assert.equal(shown !== await picture(), visible, kind + ': actual painted glyphs');
      await browser.evaluate("document.querySelector('#caption').style.visibility = ''");
      for (const scope of ['viewport', 'page']) {
        const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
        assert.equal(map.elements.find(entry => entry.role === 'heading').name, visible ? 'Path secret' : '');
        assert.equal(map.elements.find(entry => entry.role === 'button').name,
          visible ? 'Path secret' : 'Motion path fallback');
        if (!visible) assert.equal(JSON.stringify(map).includes('Path secret'), false, kind + ': hidden content');
      }
    }
  }
});

test('nonpainting and skipped-content backdrops cannot expose hidden captions', { timeout: 30_000 }, async t => {
  const common = `body { margin:0; min-height:100vh; background:white }
    h1 { position:relative; margin:0; height:64px; font:24px/56px sans-serif }
    button { position:relative; margin-top:96px }`;
  const caption = '<h1 id="caption">Backdrop private caption</h1>';
  const button = '<button aria-labelledby="caption">Backdrop fallback</button>';
  const browser = await fixtureBrowser(t, {
    '/collapsed': `<!doctype html><style>${common}
      body::before { content:''; position:absolute; inset:0; background:#172839; visibility:collapse }
      h1 { color:white }
      </style>${caption}${button}`,
    '/skipped': `<!doctype html><style>${common}
      h1 { color:black }
      #cover { position:fixed; left:0; top:0; width:100%; height:64px; background:black; content-visibility:hidden }
      </style>${caption}<aside id="cover"><span>Skipped child caption</span></aside>${button}`,
  }, [mockPort, ...scripts]);
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format:'png', clip:{ x:0, y:0, width:360, height:64, scale:1 },
  })).data;
  for (const kind of ['collapsed', 'skipped']) {
    await browser.load('/' + kind);
    const property = kind === 'collapsed'
      ? "getComputedStyle(document.body, '::before').visibility"
      : "getComputedStyle(document.querySelector('#cover')).contentVisibility";
    assert.equal(await browser.evaluate(property), kind === 'collapsed' ? 'collapse' : 'hidden');
    for (const visible of [false, true]) {
      if (visible) await browser.evaluate(kind === 'collapsed' ? `{
        const style = document.createElement('style');
        style.textContent = 'body::before { visibility:visible }';
        document.head.append(style);
      }` : "document.querySelector('#cover').style.display = 'none'");
      const shown = await picture();
      await browser.evaluate("document.querySelector('#caption').style.visibility = 'hidden'");
      assert.equal(shown !== await picture(), visible, kind + ': actual painted glyphs');
      await browser.evaluate("document.querySelector('#caption').style.visibility = ''");
      for (const scope of ['viewport', 'page']) {
        const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
        assert.equal(map.elements.find(entry => entry.role === 'heading').name, visible ? 'Backdrop private caption' : '');
        const name = map.elements.find(entry => entry.role === 'button').name;
        if (visible) assert.equal(name, 'Backdrop private caption');
        else {
          assert.notEqual(name, 'Backdrop private caption');
          assert.equal(JSON.stringify(map).includes('Backdrop private caption'), false);
        }
        assert.equal(JSON.stringify(map).includes('Skipped child caption'), false);
      }
    }
  }
});

test('foreground HTML glyphs and CSS replacement images can occlude map captions', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      h1 { position:absolute; left:30px; top:38px; margin:0; color:black; font:20px/26px monospace }
      #cover { position:absolute; inset:0 auto auto 0; z-index:1; width:460px; height:100px;
        color:white; font:bold 80px/98px monospace; letter-spacing:-10px; white-space:nowrap }
      button { position:absolute; top:132px; left:30px }
      p { position:absolute; top:162px; left:30px }
      </style><h1 id="caption">Rear catalogue heading</h1>
      <button aria-labelledby="caption">Open catalogue</button><p>Public catalogue text</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format: 'png', clip: { x: 0, y: 20, width: 440, height: 68, scale: 1 },
  })).data;
  async function verify(visible, description) {
    const withCaption = await picture();
    await browser.evaluate("document.getElementById('caption').style.visibility = 'hidden'");
    assert.equal(withCaption !== await picture(), visible, description);
    await browser.evaluate("document.getElementById('caption').style.removeProperty('visibility')");
    for (const scope of ['page', 'viewport']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      assert.equal(map.elements.find(entry => entry.role === 'heading').name, visible ? 'Rear catalogue heading' : '', description);
      assert.equal(map.elements.find(entry => entry.role === 'button').name, visible ? 'Rear catalogue heading' : 'Open catalogue', description);
      assert.ok(map.elements.some(entry => entry.role === 'text' && entry.name === 'Public catalogue text'));
    }
  }
  await verify(true, 'ordinary uncovered glyphs');
  await browser.evaluate(`{
    const cover = document.createElement('div');
    cover.id = 'cover';
    cover.textContent = '█'.repeat(18);
    document.body.append(cover);
  }`);
  await verify(false, 'front glyphs without a background');
  await browser.evaluate("document.getElementById('cover').remove()");
  await verify(true, 'front glyphs removed');

  const white = '<svg xmlns="http://www.w3.org/2000/svg" width="460" height="100"><rect width="460" height="100" fill="white"/></svg>';
  const src = 'data:image/svg+xml,' + encodeURIComponent(white);
  await browser.evaluate(`(async () => {
    const image = new Image();
    image.src = ${JSON.stringify(src)};
    await image.decode();
    const cover = document.createElement('div');
    cover.id = 'cover';
    cover.style.content = ${JSON.stringify(`url("${src}")`)};
    document.body.append(cover);
  })()`);
  await verify(false, 'a direct CSS content image');
  await browser.evaluate("document.getElementById('cover').remove()");
  await verify(true, 'the CSS image removed');
});

test('generated border-image fills and outlines cannot substitute the canvas contrast proof', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; min-height:100vh }
      body::before { content:''; position:absolute; inset:0; background:#172839 }
      h1 { position:relative; color:white; margin:0; height:64px; font:24px/56px sans-serif }
      button { margin-top:96px }
      </style><style id="decoration"></style><h1 id="caption">Private canvas caption</h1>
      <button aria-labelledby="caption" title="Canvas fallback">Canvas fallback</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format: 'png', clip: { x: 0, y: 0, width: 300, height: 64, scale: 1 },
  })).data;
  for (const ink of ['', 'border-image:linear-gradient(white,white) 0 fill',
    'outline:96px solid white;outline-offset:-96px', '']) {
    await browser.evaluate(`
      document.getElementById('decoration').textContent = 'body::before {' + ${JSON.stringify(ink)} + '}';
    `);
    const visible = !ink;
    const withCaption = await picture();
    await browser.evaluate("document.getElementById('caption').style.visibility = 'hidden'");
    assert.equal(withCaption !== await picture(), visible, ink + ': actual generated canvas paint');
    await browser.evaluate("document.getElementById('caption').style.visibility = ''");
    for (const scope of ['viewport', 'page']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      assert.equal(map.elements.find(element => element.role === 'heading').name, visible ? 'Private canvas caption' : '');
      assert.equal(map.elements.find(element => element.role === 'button').name, visible ? 'Private canvas caption' : 'Canvas fallback');
    }
  }
});

test('map destinations with URL-encoded credentials are suppressed', { timeout: 30_000 }, async t => {
  const secret = 'Only Fixture / Example';
  const encoded = encodeURIComponent(secret);
  const document = '/' + encoded;
  const browser = await fixtureBrowser(t, {
    [document]: `<!doctype html><input type="password" value="${secret}">
      <a href="/${encoded}">Sensitive link</a>
      <form action="/${encodeURIComponent(encoded)}"><button>Submit fixture</button></form>
      <a href="/caf%C3%A9">Public link</a>`,
  }, [mockPort, ...scripts]);
  await browser.load(document);
  const { data } = await browser.evaluate("callAsync('read', {scope:'page'})", true);
  assert.equal(data.url, null);
  assert.equal(data.elements.find(entry => entry.name === 'Sensitive link').href, null);
  assert.equal(data.elements.find(entry => entry.name === 'Submit fixture').form.action, null);
  assert.match(data.elements.find(entry => entry.name === 'Public link').href, /caf%C3%A9$/);
  assert.ok(!JSON.stringify(data).includes(encoded));
  for (const [name, screened] of [['Sensitive link', null], ['Public link', '/caf%C3%A9']]) {
    const { ref } = data.elements.find(entry => entry.name === name);
    const { data: proof } = await browser.evaluate(
      `call('input-prepare', ${JSON.stringify({ action: 'click', snapshot: data.id, ref })})`, true,
    );
    assert.equal(proof.eligible, true);
    const exact = new URL(proof.destination);
    assert.equal(exact.pathname, screened ?? '/' + encoded);
    assert.equal(proof.displayAddress, screened === null ? null : exact.origin + screened);
  }
});

test('the painted surface determines whether themed text and its referencing control have a visible name',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': `<!doctype html><style>
        body { margin:0 }
        #surface, #edge { position:absolute; top:0; left:0; width:100%; height:64px; pointer-events:none }
        #surface { background:#0000ff }
        h1 { position:relative; margin:0; height:64px; color:#0000ff; font:24px/56px sans-serif }
        button { margin-top:96px }
      </style><div id="surface"></div><div id="edge"></div>
      <h1><span id="caption">Catalogue heading</span></h1>
      <button aria-labelledby="caption">Browse catalogue</button>`,
    }, [mockPort, ...scripts]);
    await browser.load('/');
    const clip = { x: 0, y: 0, width: 300, height: 64, scale: 1 };
    const picture = async () => (await browser.command('Page.captureScreenshot', { format: 'png', clip })).data;
    async function verify(visible) {
      const displayed = await picture();
      await browser.evaluate("document.querySelector('#caption').style.visibility = 'hidden'");
      assert.equal(displayed !== await picture(), visible, 'Chromium rendered glyphs on the chosen backdrop');
      await browser.evaluate("document.querySelector('#caption').style.visibility = ''");
      for (const scope of ['page', 'viewport']) {
        const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
        assert.equal(map.elements.find(e => e.role === 'heading').name, visible ? 'Catalogue heading' : '');
        assert.equal(map.elements.find(e => e.role === 'button').name, visible ? 'Catalogue heading' : 'Browse catalogue');
      }
    }
    await verify(false);
    await browser.evaluate("document.querySelector('#surface').style.background = 'white'");
    await verify(true);
    for (const ink of ['border-top:64px solid #0000ff', 'outline:64px solid #0000ff;outline-offset:-64px',
      'border:64px solid transparent;border-image:linear-gradient(#0000ff,#0000ff) 1']) {
      await browser.evaluate(`document.querySelector('#edge').style.cssText = ${JSON.stringify(ink + ';box-sizing:border-box')}`);
      await verify(false);
    }
    await browser.evaluate("document.querySelector('#edge').style.cssText = ''; document.querySelector('#surface').remove()");
    await browser.evaluate("document.body.style.backgroundImage = 'linear-gradient(#0000ff,#0000ff)'");
    await verify(false);
  });

test('native input captions and generated backdrops respect the foreground surface', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body::before { content:''; position:absolute; inset:0; background:#18354a; pointer-events:none }
      main { background:white; position:relative }
      h1 { position:relative; color:white }
      input { position:relative; background:white; border:0; padding:8px }
    </style><main><h1>Heading on its own white surface</h1></main>
    <input type="button" style="color:white" value="Caption on a matching face">
    <input type="button" style="color:black" aria-label="Browse" value="Browse">`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const { data } = await browser.evaluate(`callAsync('read', {scope:'${scope}'})`, true);
    assert.equal(data.elements.find(e => e.role === 'heading').name, '');
    assert.deepEqual(data.elements.filter(e => e.role === 'button').map(e => e.name), ['', 'Browse']);
  }
});

test('external decoration can cover a native caption without changing its hit target', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      button, aside { box-sizing:border-box;position:absolute;left:20px;width:160px;height:42px }
      #caption { top:20px } #reference { left:220px;top:90px } aside { top:220px;pointer-events:none }
      .shadow { box-shadow:0 -200px 0 #444 }
      .generated::before { content:'';position:absolute;inset:0;top:-200px;bottom:200px;background:#444 }
      .disjoint { box-shadow:0 12px 3px #444 }
    </style><button id="caption">Catalogue caption</button>
    <button id="reference" aria-labelledby="caption">Reference fallback</button><aside class="disjoint"></aside>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const painting of ['disjoint', 'shadow', 'generated', 'disjoint']) {
    await browser.evaluate(`document.querySelector('aside').className=${JSON.stringify(painting)}`);
    assert.equal(await browser.evaluate("document.elementFromPoint(75,40).id"), 'caption');
    for (const scope of ['viewport', 'page']) {
      const map = await browser.evaluate(`readData({ scope:'${scope}' })`, true);
      const names = map.elements.filter(e => e.role === 'button').map(e => e.name);
      assert.deepEqual(names, painting === 'disjoint' ? ['Catalogue caption', 'Catalogue caption'] : ['', 'Reference fallback']);
    }
  }
  // Deliver real compositor entries late without changing their timestamps or
  // visibility. A fresh second observation may admit the caption. Stale ones cannot.
  const delayed = lateCount => browser.evaluate(`(async () => {
    const NativeObserver = window.IntersectionObserver;
    let observations = 0;
    window.IntersectionObserver = class extends NativeObserver {
      constructor(callback, options) {
        super((entries, observer) => {
          if (++observations <= ${lateCount}) requestAnimationFrame(() => requestAnimationFrame(() => callback(entries, observer)));
          else callback(entries, observer);
        }, options);
      }
    };
    try {
      const map = await readData({ scope:'viewport' });
      return { observations, caption: map.elements[0].name };
    } finally { window.IntersectionObserver = NativeObserver; }
  })()`, true);
  const recovered = await delayed(1);
  assert.ok(recovered.observations >= 2);
  assert.equal(recovered.caption, 'Catalogue caption');
  const stale = await delayed(100);
  assert.ok(stale.observations >= 1 && stale.observations < 100);
  assert.equal(stale.caption, '');
  // A document change while the observer is pending invalidates that read.
  const changed = await browser.evaluate(`(() => {
    const map = lemmaPageMap.read({scope:'page'});
    document.querySelector('#caption').firstChild.data = 'Changed caption';
    return map;
  })()`, true);
  assert.ok(changed.elements.every(e => e.name !== 'Changed caption'));
});

test('a fixed handoff stays legible above ordinary iframe and swatch paint on a compact viewport',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': `<!doctype html><style>
        body { margin:0 } main { display:grid } .swatch { width:280px;height:48px;background:#13982f }
        iframe { border:0;width:280px;height:64px } button { position:fixed;left:24px;top:28px;height:40px }
      </style><main><div class="swatch"></div><iframe src="/frame"></iframe></main>
      <button>Complete fixture handoff</button>`,
      '/frame': '<!doctype html><body style="background:#dbe9f2">Sample frame</body>',
    }, [mockPort, ...scripts]);
    await browser.command('Emulation.setDeviceMetricsOverride', {
      width: 320, height: 160, deviceScaleFactor: 1, mobile: false,
    });
    await browser.load('/');
    assert.equal(await browser.evaluate(`(() => {
      const range = document.createRange();
      range.selectNodeContents(document.querySelector('button'));
      const glyphs = range.getBoundingClientRect(), edge = document.querySelector('iframe').getBoundingClientRect().top;
      return glyphs.top < edge && edge < glyphs.bottom;
    })()`), true);
    for (const scope of ['viewport', 'page']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      const target = map.elements.find(e => e.role === 'button' && e.name === 'Complete fixture handoff');
      assert.ok(target);
      const proof = await browser.evaluate(
        `call('input-prepare', ${JSON.stringify({ action: 'click', ref: target.ref, snapshot: map.id })}).data`, true,
      );
      assert.equal(proof.name, target.name);
      assert.equal(proof.eligible, true);
    }
  });

test('autocomplete sections retain ordinary names and omit card-pattern identifiers', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><input autocomplete="section-shelf7 shipping street-address">' +
      '<input autocomplete="section-4111111111111111 shipping street-address">',
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const page = await browser.evaluate("readData({scope:'page'})", true);
  assert.deepEqual(page.elements.map(entry => entry.autocomplete), ['section-shelf7 shipping street-address', 'shipping street-address']);
});

async function bindFixtureRequestCrop(native, token, target, rect) {
  assert.equal((await native('hold-request', { token, target })).data, true);
  const { data: capture } = await native('capture-begin', { requestCrop: true,
    crop: { ref: target.ref, snapshot: target.snapshot, rect } });
  assert.ok(capture);
  assert.deepEqual(capture.clip, rect);
  assert.equal((await native('capture-end', { id: capture.id })).data, true);
  return capture.id;
}

test('held screening returns the source status with credential masks after mapper disconnect', { timeout: 30_000 }, async t => {
  const secret = 'Fixture "quoted" value';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><input id="source" type="password" value='${secret}' hidden>
      <input id="changed" type="password" value="Updated fixture value" hidden>
      <input id="host" type="password" hidden><button>Submit fixture</button>
      <script>
        document.getElementById('host').value = location.hostname;
        document.querySelector('button').addEventListener('click', () => document.getElementById('source').remove());
      </script>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const { data: map } = await browser.evaluate("callAsync('read', {scope:'page'})", true);
  assert.equal(map.originVisible, false);
  const { ref } = map.elements.find(entry => entry.name === 'Submit fixture');
  const token = 'held-request-fixture';
  const native = (operation, options) => browser.evaluate(`callAsync(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
  const { data: prepared } = await native('input-prepare', { action: 'click', snapshot: map.id, ref });
  const { ticket } = prepared;
  const cropProof = await bindFixtureRequestCrop(native, token, { ref, snapshot: map.id, name: prepared.name }, prepared.rect);
  const { data: { rect: [left, top, right, bottom] } } = await native('input-validate', { ticket, requestClick: true });
  const x = (left + right) / 2;
  const y = (top + bottom) / 2;
  const fields = [['note', JSON.stringify(secret), 'string'], ['topic', 'Updated fixture value', 'form'],
    [secret, 'ordinary value', 'form'], ['quantity', '2', 'number'],
    ['fixture[0000-0000-0000-0000]', 'paper', 'form'], ['copy', '"0000 0000 0000 0000"', 'string'],
    ['shelf-123456', 'fiction', 'form'], ['location', await browser.evaluate('location.hostname'), 'form']];
  const page = await browser.evaluate('location.href');
  const inspect = (key, sender = { id: 'fixture-extension' }, changes = {}) => browser.evaluate(
    `inspectHeld(${JSON.stringify({ type: 'lemma-mask-held', token: key, page, requestId: 'fixture-request',
      phase: 'preview', url: 'http://127.0.0.2:9876/submit', fields, ...changes })}, ${JSON.stringify(sender)})`, true,
  );
  assert.equal(await inspect(token), undefined);
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', button: 'left', x, y, clickCount: 1 });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', button: 'left', x, y, clickCount: 1 });
  assert.equal(await browser.evaluate('requestClick.token', true), token);
  await browser.evaluate('disconnectMapper()', true);
  assert.equal(await inspect('stale-token'), undefined);
  assert.equal(await inspect(token, { id: 'fixture-extension', tab: { id: 17 } }), undefined);
  const proof = { requestId: 'fixture-request', phase: 'preview', sourceVisible: false, cropProof, masks: [[false, true], [false, true],
    [true, false], [false, false], [true, false], [false, true], [false, false], [false, true]] };
  assert.deepEqual(await inspect(token), proof);
  assert.equal(await inspect(token), undefined);
  await browser.evaluate("document.getElementById('changed').remove()");
  assert.equal(await inspect(token, undefined, { phase: 'release', fields: fields.slice(1) }), undefined);
  assert.deepEqual(await inspect(token, undefined, { phase: 'release' }), { ...proof, phase: 'release' });
  assert.equal(await inspect(token, undefined, { phase: 'release' }), undefined);
});

test('map labels and ordinary inline text share the correct privacy boundaries', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>
      <span id="public">Public label</span><span id="hidden" style="visibility:hidden">Private label</span>
      <button aria-labelledby="public hidden"></button>
      <label for="query">Search query</label><label for="query" style="visibility:hidden">Private query</label>
      <input id="query" type="search">
      <input type="password" value="FixtureRunPass">
      <input autocomplete="one-time-code" value="629471">
      <div style="display:flex;width:max-content;font-family:monospace">
        <span id="flex-prefix">629</span><span id="flex-suffix">471</span>
      </div>
      <button aria-labelledby="flex-prefix flex-suffix">Fallback</button>
      <input type="button" value="Safe action">
      <input type="submit" id="private-submit" value="629471">
      <div style="display:flex;width:max-content;font-family:monospace">
        <label for="copy-query">629</label><label for="copy-query">471</label>
      </div>
      <input id="copy-query" type="search">
      <p>Before <span role="region" id="fragment">FixtureRun</span><strong id="suffix">Pass</strong> after</p>
      <p>Browse <span>this</span> <strong>catalogue</strong></p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const { data: page } = await browser.evaluate("callAsync('read', {scope:'page'})", true);
  const buttons = page.elements.filter(entry => entry.role === 'button');
  assert.deepEqual(buttons.map(entry => entry.name), ['Public label', '••••', 'Safe action', '••••']);
  assert.deepEqual(page.elements.filter(entry => entry.role === 'searchbox').map(entry => entry.name),
    ['Search query', '••••']);
  const redactedButton = { action: 'click', ref: buttons[1].ref, snapshot: page.id };
  const prepared = await browser.evaluate(`call('input-prepare', ${JSON.stringify(redactedButton)}).data`, true);
  assert.equal(prepared.name, '••••');
  const text = page.elements.filter(entry => entry.role === 'text').map(entry => entry.name);
  assert.ok(text.includes('Browse this catalogue'));
  assert.ok(text.includes('••••'));
  assert.doesNotMatch(JSON.stringify(page.elements), /FixtureRun|\bPass\b|629(?:471)?|\b471\b|Private label|Private query/);
  const fragment = page.elements.find(entry => entry.role === 'region');
  const scoped = await browser.evaluate(`readData({scope:'element', element:${JSON.stringify(fragment.ref)},
    snapshot:${JSON.stringify(page.id)}})`, true);
  assert.ok(scoped.elements.some(entry => entry.role === 'text' && entry.name === '••••'));
  const mask = await browser.evaluate("call('screenshot-mask', {}).data", true);
  const points = await browser.evaluate(`['fragment', 'suffix', 'flex-prefix', 'flex-suffix', 'private-submit'].map(id => {
    const rect = document.getElementById(id).getBoundingClientRect();
    return [(rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2];
  })`);
  for (const [x, y] of points) assert.ok(mask.rectangles.some(([left, top, right, bottom]) =>
    left <= x && top <= y && right >= x && bottom >= y));
});

test('partially clipped text and formatting-pseudo ink stay out of names and text runs', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { background:white; color:black }
      .line::first-line { color:white }
      .letter::first-letter { background:black; color:black }
      .clipped { overflow:hidden; white-space:nowrap; width:6ch; font-family:monospace }
    </style><h1 class="line"><span id="line">Catalogue title</span></h1>
    <button aria-labelledby="line">Open catalogue</button>
    <h2 class="letter" id="letter">Q</h2><button aria-labelledby="letter">Open index</button>
    <p class="clipped" id="clipped">Short hidden suffix</p><button aria-labelledby="clipped">Show results</button>
    <p>Public results</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const page = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.deepEqual(page.elements.filter(e => e.role === 'heading').map(e => e.name), ['', '']);
    assert.deepEqual(page.elements.filter(e => e.role === 'button').map(e => e.name),
      ['Open catalogue', 'Open index', 'Show results']);
    assert.ok(page.elements.some(e => e.role === 'text' && e.name === 'Public results'));
    assert.doesNotMatch(JSON.stringify(page.elements), /Catalogue title|hidden suffix/);
  }
  await browser.evaluate("document.querySelector('.clipped').style.width = '40ch'");
  const page = await browser.evaluate("readData({scope:'page'})", true);
  assert.ok(page.elements.some(e => e.role === 'text' && e.name === 'Short hidden suffix'));
  assert.ok(page.elements.some(e => e.role === 'button' && e.name === 'Short hidden suffix'));
});

test('CSS-masked editors are private in maps, typing and form preparation', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>.concealed { -webkit-text-security:disc }</style>
      <template><input name="shelf"><input type="password" value="Template entry"></template>
      <form action="/shelf"><label class="concealed">Code <input name="entry" value="Synthetic catalogue value"></label>
      <button>Save shelf</button></form>
      <p>Copy Synthetic catalogue value</p><p class="concealed" id="hint">Formatted sample</p>
      <button aria-labelledby="hint">Browse</button><p>Echo Template entry</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const page = await browser.evaluate("readData({scope:'page'})", true);
  const field = page.elements.find(e => e.role === 'textbox');
  assert.equal(field.name, 'Sensitive field');
  assert.equal(field.value, '••••');
  assert.doesNotMatch(JSON.stringify(page), /Formatted sample|Synthetic catalogue value|Template entry/);
  const prepare = (action, ref) => browser.evaluate(`call('input-prepare',
    ${JSON.stringify({ action, ref, snapshot: page.id })}).data`, true);
  assert.equal((await prepare('click', page.elements.find(e => e.name === 'Browse').ref)).eligible, true);
  const editor = await prepare('type', field.ref);
  assert.ok(editor.sensitive && !editor.eligible);
  const submit = await prepare('click', page.elements.find(e => e.name === 'Save shelf').ref);
  assert.ok(submit.sensitive && !submit.eligible);
  assert.deepEqual(submit.form.fields, [{ name: 'entry', value: '••••', masked: true }]);
});

test('a solid HTML body paints the canvas only when the root propagates it', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0;height:1px;background:#234 }
      h2 { position:absolute;top:46px;color:white }
    </style><h2 id="label">Catalogue heading</h2><button aria-labelledby="label">Browse catalogue</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const propagates of [true, false]) {
    if (!propagates) await browser.evaluate("document.documentElement.style.backgroundColor='white'");
    for (const scope of ['page', 'viewport']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      assert.equal(map.elements.find(e => e.role === 'heading').name, propagates ? 'Catalogue heading' : '');
      assert.equal(map.elements.find(e => e.role === 'button').name, propagates ? 'Catalogue heading' : 'Browse catalogue');
    }
  }
});

test('SVG text and referenced names require visible glyph fill', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      body { margin:0; background:white }
      svg { display:block; font:24px sans-serif }
      </style><svg width="460" height="112">
        <defs><linearGradient id="white-paint"><stop stop-color="white"/></linearGradient></defs>
        <text id="svg-label" role="heading" x="12" y="36">Synthetic SVG heading</text>
        <text x="12" y="78">Synthetic SVG text run</text>
      </svg><button aria-labelledby="svg-label">Open SVG index</button><p>Ordinary HTML text</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  const picture = async () => (await browser.command('Page.captureScreenshot', {
    format: 'png', clip: { x: 0, y: 0, width: 460, height: 112, scale: 1 },
  })).data;
  async function verify(painted, exposed, description) {
    const withGlyphs = await picture();
    await browser.evaluate("document.querySelectorAll('svg text').forEach(text => text.style.visibility = 'hidden')");
    assert.equal(withGlyphs !== await picture(), painted, description);
    await browser.evaluate("document.querySelectorAll('svg text').forEach(text => text.style.removeProperty('visibility'))");

    for (const scope of ['page', 'viewport']) {
      const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
      assert.equal(map.elements.find(entry => entry.role === 'heading').name,
        exposed ? 'Synthetic SVG heading' : '', description);
      assert.equal(map.elements.find(entry => entry.role === 'button').name,
        exposed ? 'Synthetic SVG heading' : 'Open SVG index', description);
      assert.equal(map.elements.some(entry => entry.role === 'text' && entry.name === 'Synthetic SVG text run'), exposed, description);
      assert.ok(map.elements.some(entry => entry.role === 'text' && entry.name === 'Ordinary HTML text'), description);
    }
  }
  for (const [fill, fillOpacity, stroke, color, painted, exposed] of [
    ['white', '1', 'none', 'black', false, false],
    ['none', '1', 'none', 'black', false, false],
    ['black', '0', 'none', 'black', false, false],
    ['url(#white-paint) black', '1', 'none', 'black', false, false],
    ['none', '1', 'black', 'black', true, false],
    ['black', '1', 'none', 'white', true, true],
  ]) {
    await browser.evaluate(`Object.assign(document.querySelector('svg').style,
      ${JSON.stringify({ fill, fillOpacity, stroke, color })})`);
    await verify(painted, exposed, fill);
  }
  for (const [description, cover] of [
    ['rectangle fill', '<rect id="cover" width="460" height="112" fill="white"/>'],
    ['path fill', '<path id="cover" d="M0 0H460V112H0Z" fill="white"/>'],
    ['line stroke', '<line id="cover" x2="460" y1="56" y2="56" stroke="white" stroke-width="112"/>'],
  ]) {
    await browser.evaluate(`document.querySelector('svg').insertAdjacentHTML('beforeend', ${JSON.stringify(cover)})`);
    await verify(false, false, description + ' covers the glyphs');
    await browser.evaluate("document.getElementById('cover').remove()");
    await verify(true, true, description + ' removed');
  }
});

async function ownedRequestFixture(t, browser) {
  const events = {};
  const hook = name => ({ addListener(callback) { events[name] = callback; } });
  const messages = [];
  const refreshes = new Map();
  let resolvePreview;
  const preview = new Promise(resolve => { resolvePreview = resolve; });
  const port = {
    onMessage: hook('reply'), onDisconnect: hook('disconnect'),
    postMessage(wire) {
      const message = JSON.parse(wire);
      messages.push(message);
      if (message.type === 'held') resolvePreview(message);
      if (message.type === 'approval-refreshed' && refreshes.has(message.check)) {
        refreshes.get(message.check)(message);
        refreshes.delete(message.check);
      }
    },
    disconnect() { events.disconnect?.(); },
  };
  const api = {
    runtime: { onMessage: hook('arm'), connectNative: () => port },
    tabs: { sendMessage: (_tab, message) => browser.evaluate(
      `inspectHeld(${JSON.stringify(message)}, {id:'fixture-extension'})`, true) },
    webRequest: { onBeforeRequest: hook('before'), onBeforeSendHeaders: hook('headers'), onBeforeRedirect: hook('redirect'),
      onHeadersReceived: hook('response'), onCompleted: hook('completed'), onErrorOccurred: hook('error') },
  };
  new Function('browser', await readFile(new URL('owned-request.js', assetRoot), 'utf8'))(api);
  t.after(() => port.disconnect());
  const refresh = (requestId, check) => new Promise(resolve => {
    refreshes.set(check, resolve);
    events.reply({ type: 'approval-refresh', requestId, check });
  });
  return { events, preview, messages, refresh };
}

test('every selected credential value is masked in map echoes and refused in held fields', { timeout: 30_000 }, async t => {
  const first = 'FixtureSelectedAlpha';
  const second = 'FixtureSelectedBeta';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>
      <select id="credential" multiple autocomplete="one-time-code">
        <option selected value="${first}">First code</option><option selected value="${second}">Second code</option>
        <option value="FixtureUnselected">Unselected</option>
      </select>
      <input autocomplete="one-time-code" value="381642" hidden>
      <p>First echo ${first}</p><p id="hint">Second echo ${second}</p><p>Public text FixtureUnselected</p>
      <button aria-labelledby="hint">Details</button>
      <form method="post" action="/submit"><input type="hidden" name="note" value="${second}">
        <button>Review note</button>
      </form>
      <button>Send fixture request</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.doesNotMatch(JSON.stringify(map.elements), /FixtureSelected/);
    assert.equal(map.elements.find(element => element.role === 'button').name, '••••');
    assert.ok(map.elements.some(element => element.name === 'Public text FixtureUnselected'));
  }

  const map = await browser.evaluate("readData({scope:'page'})", true);
  const native = (operation, options) => browser.evaluate(`callAsync(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
  const prepare = name => native('input-prepare', { action: 'click', snapshot: map.id,
    ref: map.elements.find(element => element.name === name).ref });
  const { data: form } = await prepare('Review note');
  assert.equal(form.sensitive, true);
  assert.equal(form.eligible, false);
  assert.deepEqual(form.form.fields, [{ name: 'note', value: '••••', masked: true }]);

  // Drive the shipped hold and screening scripts on the actual Chromium page.
  // The browser extension ports here stand in for Gecko's native messaging.
  const { events, preview } = await ownedRequestFixture(t, browser);
  const page = await browser.evaluate('location.href');
  const endpoint = new URL('/submit', page).href;
  const token = '33333333-3333-4333-8333-333333333333';
  const sender = { tab: { id: 17 }, frameId: 0, url: page };
  const armed = events.arm({ type: 'lemma-hold-request', page, token }, sender);
  events.reply({ type: 'bound', endpoint, method: 'POST', form: false });
  assert.equal(await armed, true);
  const { data: prepared } = await prepare('Send fixture request');
  const { ticket } = prepared;
  const { ref } = map.elements.find(element => element.name === 'Send fixture request');
  const cropProof = await bindFixtureRequestCrop(native, token, { ref, snapshot: map.id, name: prepared.name }, prepared.rect);
  const { data: { rect: [left, top, right, bottom] } } = await native('input-validate', { ticket, requestClick: true });
  const point = { button: 'left', clickCount: 1, x: (left + right) / 2, y: (top + bottom) / 2 };
  events.reply({ type: 'dispatch' });
  for (const type of ['mousePressed', 'mouseReleased']) await browser.command('Input.dispatchMouseEvent', { ...point, type });
  const click = await browser.evaluate('requestClick', true);
  events.arm(click, sender);
  const details = { tabId: 17, frameId: 0, type: 'xmlhttprequest', originUrl: page, requestId: 'selected-echo',
    method: 'POST', url: endpoint, timeStamp: Math.floor(click.time) + 1,
    requestHeaders: [{ name: 'Content-Type', value: 'application/json' }],
    requestBody: { raw: [{ bytes: new TextEncoder().encode(JSON.stringify({
      primary: first, note: `Echo ${second}`, [second]: 'paper', topic: 'catalogue', grouped: '381\u202f642',
    })).buffer }] },
  };
  assert.equal(events.before(details), undefined);
  const decision = events.headers(details);
  const held = await preview;
  assert.deepEqual(held.fields, [['primary', '••••', 'string', true], ['note', '••••', 'string', true],
    ['••••', '••••', 'string', true], ['topic', '"catalogue"', 'string'], ['grouped', '••••', 'string', true]]);
  assert.equal(held.cropProof, cropProof);
  assert.doesNotMatch(JSON.stringify(held), /FixtureSelected|381(?:\u202f)?642/);
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await decision, { cancel: true });
  await browser.evaluate(`
    const select = document.getElementById('credential');
    for (let index = 0; index < 129; index++) {
      select.add(new Option('Other', 'FixtureSelected-' + index, true, true));
    }
  `);
  assert.equal((await native('read', { scope: 'page' })).ok, false);
});

test('held preview, palette redisplay and release reject reclassified captions, crop pixels and fields', { timeout: 45_000 }, async t => {
  const value = 'FixtureCatalogueReference';
  const body = JSON.stringify({ note: value });
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><input id="earlier" type="password" value="UnrelatedFixture" hidden>
      <input id="reference" type="hidden" value="${value}">
      <button aria-label="Send fixture request">Send fixture request <span>Catalogue preview badge</span></button><script>
      const button = document.querySelector('button');
      button.addEventListener('click', () => {
        const changed = new URLSearchParams(location.search).get('private');
        if (changed) document.getElementById('earlier').value = changed === 'caption' ?
          button.getAttribute('aria-label') : button.querySelector('span').textContent;
        void fetch('/submit', {method:'POST', headers:{'Content-Type':'application/json'}, body:${JSON.stringify(body)}})
          .catch(() => {});
      });</script>`,
    '/submit': 'Fixture confirmation',
  }, [mockPort, ...scripts]);
  await browser.command('Network.enable');
  const native = (operation, options) => browser.evaluate(`callAsync(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
  const scenarios = [
    { atClick: 'caption' },
    { atClick: 'pixels' },
    { afterPreview: "document.getElementById('earlier').value = document.querySelector('button').getAttribute('aria-label')" },
    { afterPreview: "document.getElementById('earlier').value = document.querySelector('button span').textContent" },
    { afterPreview: `document.getElementById('earlier').value = ${JSON.stringify(value)}` },
    { afterPreview: "document.getElementById('reference').autocomplete = 'one-time-code'" },
    { reset: true, afterPreview: `(() => {
      const originalDocument = document;
      const root = document.documentElement;
      document.open();
      document.write('<!doctype html><p>Replacement document</p>');
      document.close();
      document.replaceChild(root, document.documentElement);
      return document === originalDocument && document.documentElement === root;
    })()` },
    {},
  ];
  for (const [index, { atClick, afterPreview, reset }] of scenarios.entries()) {
    await browser.load(atClick ? `/?private=${atClick}` : '/');
    const page = await browser.evaluate('location.href');
    const endpoint = new URL('/submit', page).href;
    await browser.command('Fetch.enable', { patterns: [{ urlPattern: endpoint, requestStage: 'Request' }] });
    const { events, preview, messages, refresh } = await ownedRequestFixture(t, browser);
    const token = `44444444-4444-4444-8444-44444444444${index}`;
    const sender = { tab: { id: 17 }, frameId: 0, url: page };
    const armed = events.arm({ type: 'lemma-hold-request', page, token }, sender);
    events.reply({ type: 'bound', endpoint, method: 'POST', form: false });
    assert.equal(await armed, true);
    const { data: map } = await native('read', { scope: 'page' });
    const { ref } = map.elements.find(element => element.name === 'Send fixture request');
    const { data: prepared } = await native('input-prepare', { action: 'click', snapshot: map.id, ref });
    const { ticket } = prepared;
    const cropProof = await bindFixtureRequestCrop(native, token, { ref, snapshot: map.id, name: prepared.name }, prepared.rect);
    const { data: { rect: [left, top, right, bottom] } } = await native('input-validate', { ticket, requestClick: true });
    const point = { button: 'left', clickCount: 1, x: (left + right) / 2, y: (top + bottom) / 2 };
    const paused = browser.event('Fetch.requestPaused');
    events.reply({ type: 'dispatch' });
    for (const type of ['mousePressed', 'mouseReleased']) await browser.command('Input.dispatchMouseEvent', { ...point, type });
    const click = await browser.evaluate('requestClick', true);
    events.arm(click, sender);
    const intercepted = await paused;
    assert.equal(intercepted.request.postData, body);
    const details = { tabId: 17, frameId: 0, type: 'xmlhttprequest', originUrl: page, requestId: intercepted.requestId,
      method: intercepted.request.method, url: intercepted.request.url, timeStamp: Math.floor(click.time) + 1,
      requestHeaders: Object.entries(intercepted.request.headers).map(([name, value]) => ({ name, value })),
      requestBody: { raw: [{ bytes: new TextEncoder().encode(intercepted.request.postData).buffer }] },
    };
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    if (atClick) {
      assert.deepEqual(await Promise.race([held, preview]), { cancel: true });
      assert.ok(!messages.some(message => message.type === 'held'));
    } else {
      const shown = await preview;
      assert.deepEqual(shown.fields, [['note', JSON.stringify(value), 'string']]);
      assert.equal(shown.cropProof, cropProof);
      const refreshProof = { type: 'approval-refreshed', requestId: details.requestId, check: 1, cropProof };
      assert.deepEqual(await refresh(details.requestId, 1), refreshProof);
      if (afterPreview) {
        const changed = await browser.evaluate(afterPreview);
        if (reset) assert.equal(changed, true);
      }
      assert.deepEqual(await refresh(details.requestId, 2), afterPreview
        ? { type: 'approval-refreshed', requestId: details.requestId, check: 2 }
        : { ...refreshProof, check: 2 });
      events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    }
    const refused = Boolean(atClick || afterPreview);
    assert.deepEqual(await held, { cancel: refused });

    if (refused) {
      await browser.command('Fetch.failRequest', { requestId: intercepted.requestId, errorReason: 'Aborted' });
      assert.ok(!messages.some(message => ['release-screened', 'delivered'].includes(message.type)));
    } else {
      const responseReceived = browser.event('Network.responseReceived');
      await browser.command('Fetch.continueRequest', { requestId: intercepted.requestId });
      const { response } = await responseReceived;
      assert.equal(response.url, endpoint);
      assert.equal(response.status, 200);
      events.response({ ...details, statusCode: response.status });
      assert.deepEqual(messages.slice(-2), [
        { type: 'release-screened', requestId: details.requestId, sourceVisible: true, cropProof },
        { type: 'delivered', requestId: details.requestId },
      ]);
    }
    assert.equal(browser.requests.filter(path => path === '/submit').length, refused ? 0 : 1);
    await browser.command('Fetch.disable');
  }
});

// Self-review fixtures (BF2 hard stop): each one proves a fail-open path is closed.
const blankFont = 'AAEAAAAKAIAAAwAgT1MvMmn5b2UAAAEoAAAAVmNtYXAAjQBcAAAB8AAAADxnbHlmAAAAAAAAAmgAAAABaGVhZCdpp1cAAACsAAAANmhoZWEHbwYjAAAA5AAAACRobXR4k0UNYAAAAYAAAABwbG9jYQAAAAAAAAIsAAAAOm1heHAAHQABAAABCAAAACBuYW1lBDoMlQAAAmwAAABIcG9zdP/bAFoAAAK0AAAAIAABAAAAAl64Q+wrEl8PPPUAHwgAAAAAAOD60TkAAAAA5zsyaQAAAAAAAAAAAAAACAACAAAAAAAAAAEAAAdt/h0AAAfpAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAcAAEAAAAcAAAAAAAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAQQOAZAABQAABTMFmQAAAR4FMwWZAAAD1wBmAhIAAAILBgMDCAQCAgQAAAABAAAAAAAAAAAAAAAAUGZFZABAACAAWgYU/hQBmgdtAeMAAAABAAAAAAAABM0AZgKLAAAFeQAQBX0AyQWWAHMGKQDJBQ4AyQSaAMkGMwBzBgQAyQJcAMkCXP+WBT8AyQR1AMkG5wDJBfwAyQZMAHME0wDJBkwAcwWPAMkFFACHBOP/+gXbALIFeQAQB+kARAV7AD0E4//8BXsAXAAAAAIAAAADAAAAFAADAAEAAAAUAAQAKAAAAAYABAABAAIAIABa//8AAAAgAEH////h/8EAAQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACAB4AAwABBAkAAQAiAAAAAwABBAkAAgAIACIATABlAG0AbQBhAEYAaQB4AHQAdQByAGUAQgBsAGEAbgBrAEIAbwBvAGsAAwAAAAAAAP/YAFoAAAAAAAAAAAAAAAAAAAAAAAAAAA==';
const shiftedFont = 'AAEAAAAKAIAAAwAgT1MvMmn5b2UAAAEoAAAAVmNtYXAAjQBcAAAB8AAAADxnbHlmIeIhtgAAAmgAAAKkaGVhZI8PrM8AAACsAAAANmhoZWELtwPOAAAA5AAAACRobXR4k0UNYAAAAYAAAABwbG9jYQk+CJUAAAIsAAAAOm1heHAAHgAFAAABCAAAACBuYW1lBJcNHwAABQwAAABMcG9zdP/bAFoAAAVYAAAAIAABAAAAAl64FRPHL18PPPUAHQgAAAAAAOD60TkAAAAA5zsyabHgAAC1yAV4AAAACAACAAAAAAAAAAEAAAdt/h0AAAfp/5b9qwSxAAEAAAAAAAAAAAAAAAAAAAAcAAEAAAAcAAQAAQAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAQQOAZAABQAABTMFmQAAAR4FMwWZAAAD1wBmAhIAAAILBgMDCAQCAgQAAAABAAAAAAAAAAAAAAAAUGZFZABAACAAWgYU/hQBmgdtAeMAAAABAAAAAAAABM0AZgKLAAAFeQAQBX0AyQWWAHMGKQDJBQ4AyQSaAMkGMwBzBgQAyQJcAMkCXP+WBT8AyQR1AMkG5wDJBfwAyQZMAHME0wDJBkwAcwWPAMkFFACHBOP/+gXbALIFeQAQB+kARAV7AD0E4//8BXsAXAAAAAIAAAADAAAAFAADAAEAAAAUAAQAKAAAAAYABAABAAIAIABa//8AAAAgAEH////h/8EAAQAAAAAAAAAAAAAAAAANABoAJwA0AEEATgBbAGgAdQCCAI8AnACpALYAwwDQAN0A6gD3AQQBEQEeASsBOAFFAVIAAAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAbHgAAC1yAV4AAMAACERIRGx4APoBXj6iAABseAAALXIBXgAAwAAIREhEbHgA+gFePqIAAGx4AAAtcgFeAADAAAhESERseAD6AV4+ogAAAACAB4AAwABBAkAAQAmAAAAAwABBAkAAgAIACYATABlAG0AbQBhAEYAaQB4AHQAdQByAGUAUwBoAGkAZgB0AGUAZABCAG8AbwBrAAMAAAAAAAD/2ABaAAAAAAAAAAAAAAAAAAAAAAAAAAA=';
const realFont = 'AAEAAAAKAIAAAwAgT1MvMmn5b2UAAAEoAAAAVmNtYXAAjQBcAAAB8AAAADxnbHlmwGBEFgAAAmgAAAbIaGVhZC6mq60AAACsAAAANmhoZWEOrAX4AAAA5AAAACRobXR4k0UNYAAAAYAAAABwbG9jYRgqFq4AAAIsAAAAOm1heHAAIAApAAABCAAAACBuYW1lBFgMDwAACTAAAABGcG9zdP/bAFoAAAl4AAAAIAABAAAAAl64daFZo18PPPUAHwgAAAAAAOD60TkAAAAA5zsyaf+W/mYHpgXwAAAACAACAAAAAAAAAAEAAAdt/h0AAAfp/5b/1QemAAEAAAAAAAAAAAAAAAAAAAAcAAEAAAAcACgAAwAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAQQOAZAABQAABTMFmQAAAR4FMwWZAAAD1wBmAhIAAAILBgMDCAQCAgQAAAABAAAAAAAAAAAAAAAAUGZFZABAACAAWgYU/hQBmgdtAeMAAAABAAAAAAAABM0AZgKLAAAFeQAQBX0AyQWWAHMGKQDJBQ4AyQSaAMkGMwBzBgQAyQJcAMkCXP+WBT8AyQR1AMkG5wDJBfwAyQZMAHME0wDJBkwAcwWPAMkFFACHBOP/+gXbALIFeQAQB+kARAV7AD0E4//8BXsAXAAAAAIAAAADAAAAFAADAAEAAAAUAAQAKAAAAAYABAABAAIAIABa//8AAAAgAEH////h/8EAAQAAAAAAAAAAAAAAAAAcAFMAgwCrAMMA2AEPAScBNAFKAWUBdQGTAasB3wICAj8CcAKtAsAC4gL3AxcDNgNNA2QAAAACABAAAAVoBdUAAgAKAAABASEBMwEjAyEDIwK8/u4CJf575QI50oj9X4jVBQ79GQOu+isBf/6BAAMAyQAABOwF1QAIABEAIAAAAREhMjY1NCYjAREhMjY1NCYjJSEyFhUUBgcWFhUUBCMhAZMBRKOdnaP+vAErlJGRlP4LAgTn+oB8laX+8Pv96ALJ/d2Hi4yFAmb+Pm9ycXCmwLGJohQgy5jI2gAAAQBz/+MFJwXwABkAAAEVJiYjIAAREAAhMjY3FQYGIyAAERAAITIWBSdm54L/AP7wARABAILnZmrthP6t/noBhgFThu0FYtVfXv7H/tj+2f7HXl/TSEgBnwFnAWgBn0cAAgDJAAAFsAXVAAgAEQAAAREzIAAREAAhJSEgABEQACEhAZP0ATUBH/7h/sv+QgGfAbIBlv5o/lD+YQUv+3cBGAEuASwBF6b+l/6A/n7+lgABAMkAAASLBdUACwAAEyEVIREhFSERIRUhyQOw/RoCx/05Avj8PgXVqv5Gqv3jqgABAMkAAAQjBdUACQAAEyEVIREhFSERI8kDWv1wAlD9sMoF1ar+SKr9NwABAHP/4wWLBfAAHQAAJREhNSERBgQjIAAREAAhMgQXFSYmIyAAERAAITI2BMP+tgISdf7moP6i/nUBiwFekgEHb3D8i/7u/u0BEwESa6jVAZGm/X9TVQGZAW0BbgGZSEbXX2D+zv7R/tL+ziUAAAEAyQAABTsF1QALAAATMxEhETMRIxEhESPJygLeysr9IsoF1f2cAmT6KwLH/TkAAAEAyQAAAZMF1QADAAATMxEjycrKBdX6KwAAAf+W/mYBkwXVAAsAABMzERAGIyM1MzI2NcnKzeNNP4ZuBdX6k/7y9KqWwgABAMkAAAVqBdUACgAAEzMRASEBASEBESPJygKeAQT9GwMa/vb9M8oF1f2JAnf9SPzjAs/9MQABAMkAAARqBdUABQAAEzMRIRUhycoC1/xfBdX61aoAAAEAyQAABh8F1QAMAAATIQEBIREjEQEjAREjyQEtAX0BfwEtxf5/y/5/xAXV/AgD+PorBR/8AAQA+uEAAAEAyQAABTMF1QAJAAATIQERMxEhAREjyQEQApbE/vD9asQF1fsfBOH6KwTh+x8AAAIAc//jBdkF8AALABcAAAEiABEQADMyABEQACcgABEQACEgABEQAAMn3P79AQPc3AEB/v/cAToBeP6I/sb+xf6HAXkFTP64/uX+5v64AUgBGgEbAUik/lv+nv6f/lsBpAFiAWIBpQAAAgDJAAAEjQXVAAgAEwAAAREzMjY1NCYjJSEyBBUUBCMjESMBk/6NmpqN/jgByPsBAf7/+/7KBS/9z5KHhpKm49vd4v2oAAIAc/74BdkF8AALAB0AAAEiABEQADMyABEQABMBIycGBiMgABEQACEgABEQAgMn3P79AQPc3AEB/v8/AQr03SEjEP7F/ocBeQE7AToBeNEFTP64/uX+5v64AUgBGgEbAUj6z/7d7wICAaUBYQFiAaX+W/6e/vz+jgAAAgDJAAAFVAXVABMAHAAAARYWFxMjAyYmIyMRIxEhIBYVFAYBETMyNjU0JiMDjUF7Ps3Zv0qLeNzKAcgBAPyD/Yn+kpWVkgK8FpB+/mgBf5Zi/YkF1dbYjboCT/3uh4ODhQABAIf/4wSiBfAAJwAAARUmJiMiBhUUFhcXFhYVFAQhIiYnNRYWMzI2NTQmJycmJjU0JDMyFgRIc8xfpbN3pnri1/7d/udq74B77HKtvIeae+LKARf1adoFpMU3NoB2Y2UfGSvZttngMC/QRUaIfm58HxgtwKvG5CYAAAH/+gAABOkF1QAHAAADIRUhESMRIQYE7/3uy/3uBdWq+tUFKwAAAQCy/+MFKQXVABEAABMzERQWMzI2NREzERAAISAAEbLLrsPCrsv+3/7m/uX+3wXV/HXw09PwA4v8XP7c/tYBKgEkAAABABAAAAVoBdUABgAAIQEzAQEzAQJK/cbTAdkB2tL9xwXV+xcE6forAAABAEQAAAemBdUADAAAEzMBATMBATMBIwEBI0TMAToBOeMBOgE5zf6J/v7F/sL+BdX7EgTu+xIE7vorBRD68AAAAQA9AAAFOwXVAAsAABMzAQEzAQEjAQEjAYHZAXMBddn+IAIA2f5c/lnaAhUF1f3VAiv9M/z4Anv9hQMdAAAB//wAAATnBdUACAAAAzMBATMBESMRBNkBngGb2f3wywXV/ZoCZvzy/TkCxwAAAQBcAAAFHwXVAAkAABMhFQEhFSE1ASFzBJX8UAPH+z0DsPxnBdWa+2+qmgSRAAAAAgAeAAMAAQQJAAEAIAAAAAMAAQQJAAIACAAgAEwAZQBtAG0AYQBGAGkAeAB0AHUAcgBlAFIAZQBhAGwAQgBvAG8AawAAAAMAAAAAAAD/2ABaAAAAAAAAAAAAAAAAAAAAAAAAAAA=';

test('spaced flex groups of a card number or known code are masked across the gap', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><body style="font:16px sans-serif">
      <input autocomplete="one-time-code" value="482915">
      <div style="display:flex;gap:16px"><span>4111</span><span>1111</span><span>1111</span><span>1111</span></div>
      <div style="display:flex;gap:12px"><span>482</span><span>915</span></div>
      <div style="display:flex;gap:10px"><b>4</b><b>8</b><b>2</b><b>9</b><b>1</b><b>5</b></div>
      <input type="password" value="DecoyPass">
      <div style="display:flex;gap:14px"><span>482</span><span>DecoyPass</span><span>915</span></div>
      <div style="display:flex;gap:40px"><span>Qty 2</span><span>Price 15</span></div></body>`,
  }, [mockPort, "Object.defineProperty(crypto, 'getRandomValues', { value: array => array.fill(4111482915) });", ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.match(map.id, /4111482915/, 'deterministic metadata collides with the short credential fragments');
    const text = mapContentText(map);
    for (const group of ['4111', '1111', '482', '915', 'DecoyPass']) assert.doesNotMatch(text, new RegExp(group), scope + ' ' + group);
    const singles = map.elements.filter(entry => /^[0-9]$/.test(entry.name ?? '') || /^[0-9]$/.test(entry.text ?? ''));
    assert.equal(singles.length, 0, scope + ': per-digit code boxes');
    assert.match(text, /Qty 2/);
    assert.match(text, /Price 15/);
  }
});

test('the visible labels of a sensitive select are credential history', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><body style="font:16px sans-serif">
      <label>Expiry year <select autocomplete="cc-exp-year"><option value="qx1">2027</option><option value="qx2" selected>2031</option></select></label>
      <label>PIN <select name="pin"><option value="qz7" selected>4821</option></select></label>
      <p>Your card expires 2031. PIN 4821.</p>
      <select aria-label="Plain choice"><option>2031</option><option>4821</option></select>
      <p>Visible control 2027</p></body>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const text = JSON.stringify(await browser.evaluate(`readData({scope:'${scope}'})`, true));
    assert.doesNotMatch(text, /2031|4821/, scope);
    assert.match(text, /Visible control 2027/, scope);
  }
});

test('text and native captions beyond a reachable scroll edge stay out of the map', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><body style="margin:8px;font:16px sans-serif">
      <div style="overflow:auto;width:300px;height:100px"><p style="white-space:nowrap;position:relative;left:-500px">OFFLEFTSCROLLER hidden words SEENTAIL</p></div>
      <div style="overflow:auto;width:300px;height:60px"><p style="margin:0">Scroller first line</p><p style="margin:120px 0 0">Scroller text below its fold</p></div>
      <div style="overflow:auto;width:300px;height:60px"><input type="button" value="NESTED CAPTION NOBODY SEES" style="position:relative;left:-280px;width:320px"></div>
      <input type="button" value="ROOT OFFLEFT CAPTION" style="position:absolute;left:-200px;top:400px;width:210px">
      <input type="button" value="Placed caption" style="position:absolute;left:0;top:440px;width:210px">
      </body>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  for (const scope of ['viewport', 'page']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    const text = JSON.stringify(map);
    assert.doesNotMatch(text, /OFFLEFTSCROLLER|SEENTAIL/, scope);
    assert.doesNotMatch(text, /NESTED CAPTION NOBODY SEES|ROOT OFFLEFT CAPTION/, scope);
    assert.match(text, /Scroller first line/, scope);
    assert.ok(map.elements.some(entry => entry.name === 'Placed caption'), scope);
    if (scope === 'page') assert.match(text, /Scroller text below its fold/);
  }
});

const mixedInkFont = 'AAEAAAAKAIAAAwAgT1MvMmn5b2UAAAEoAAAAVmNtYXAAjQBcAAAB8AAAADxnbHlme297KQAAAmgAAAREaGVhZNumq5MAAACsAAAANmhoZWG7pwZVAAAA5AAAACRobXR4k1QRJgAAAYAAAABwbG9jYQ7uDd0AAAIsAAAAOm1heHAAHwAJAAABCAAAACBuYW1lBFgMDwAABqwAAABGcG9zdP/bAFoAAAb0AAAAIAABAAAAAl64Xej82V8PPPUAHwgAAAAAAOD60TkAAAAA50AxLbHgAAACWAV4AAAACAACAAAAAAAAAAEAAAdt/h0AAAfpseAAMgJYAAEAAAAAAAAAAAAAAAAAAAAcAAEAAAAcAAgAAgAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAQQOAZAABQAABTMFmQAAAR4FMwWZAAAD1wBmAhIAAAILBgMDCAQCAgQAAAABAAAAAAAAAAAAAAAAUGZFZABAACAAWgYU/hQBmgdtAeMAAAABAAAAAAAABM0AZgKLAAAFebHgBX2x4AWWseAGKbHgBQ6x4ASaseAGM7HgBgSx4AJcseACXLHgBT+x4AR1seAG57HgBfyx4AZMseAE07HgBkyx4AWPseAFFLHgBOOx4AXbseAFebHgB+mx4AV7seAE47HgBXux4AAAAAIAAAADAAAAFAADAAEAAAAUAAQAKAAAAAYABAABAAIAIABa//8AAAAgAEH////h/8EAAQAAAAAAAAAAAAAAAAAVACoAPwBUAGkAfgCTAKgAvQDSAOcA/AERASYBOwFQAWUBegGPAaQBuQHOAeMB+AINAiIAAAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAIqBXgAAwAHAAAzIREhASERITIB+P4Isa4D6PwYBXj6iAV4AAACseAAAAIqBXgAAwAHAAAzIREhASERITIB+P4Isa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAACseAAAAJYBXgAAwAHAAAzIREhASERITICJv3asa4D6PwYBXj6iAV4AAAAAAIAHgADAAEECQABACAAAAADAAEECQACAAgAIABMAGUAbQBtAGEARgBpAHgAdAB1AHIAZQBSAGUAYQBsAEIAbwBvAGsAAAADAAAAAAAA/9gAWgAAAAAAAAAAAAAAAAAAAAAAAAAA';
const overhangFont = 'AAEAAAAKAIAAAwAgT1MvMmn5b2UAAAEoAAAAVmNtYXAAjQBcAAAB8AAAADxnbHlmQThBEAAAAmgAAAKkaGVhZCliq5MAAACsAAAANmhoZWEJYwZVAAAA5AAAACRobXR4k1v2PgAAAYAAAABwbG9jYQk+CJUAAAIsAAAAOm1heHAAHgAFAAABCAAAACBuYW1lBFgMDwAABQwAAABGcG9zdP/bAFoAAAVUAAAAIAABAAAAAl64prm2U18PPPUAHwgAAAAAAOD60TkAAAAA50AxLf+cAAACWAV4AAAACAACAAAAAAAAAAEAAAdt/h0AAAfp/5wAMgJYAAEAAAAAAAAAAAAAAAAAAAAcAAEAAAAcAAQAAQAAAAAAAQAAAAAAAAAAAAAAAAAAAAAAAQQOAZAABQAABTMFmQAAAR4FMwWZAAAD1wBmAhIAAAILBgMDCAQCAgQAAAABAAAAAAAAAAAAAAAAUGZFZABAACAAWgYU/hQBmgdtAeMAAAABAAAAAAAABM0AZgKLAAAFef+cBX3/nAWW/5wGKf+cBQ7/nASa/5wGM/+cBgT/nAJc/5wCXP+cBT//nAR1/5wG5/+cBfz/nAZM/5wE0/+cBkz/nAWP/5wFFP+cBOP/nAXb/5wFef+cB+n/nAV7/5wE4/+cBXv/nAAAAAIAAAADAAAAFAADAAEAAAAUAAQAKAAAAAYABAABAAIAIABa//8AAAAgAEH////h/8EAAQAAAAAAAAAAAAAAAAANABoAJwA0AEEATgBbAGgAdQCCAI8AnACpALYAwwDQAN0A6gD3AQQBEQEeASsBOAFFAVIAAAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACKgV4AAMAACMhESFkAo79cgV4AAAB/5wAAAIqBXgAAwAAIyERIWQCjv1yBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAf+cAAACWAV4AAMAACMhESFkArz9RAV4AAAB/5wAAAJYBXgAAwAAIyERIWQCvP1EBXgAAAH/nAAAAlgFeAADAAAjIREhZAK8/UQFeAAAAAACAB4AAwABBAkAAQAgAAAAAwABBAkAAgAIACAATABlAG0AbQBhAEYAaQB4AHQAdQByAGUAUgBlAGEAbABCAG8AbwBrAAAAAwAAAAAAAP/YAFoAAAAAAAAAAAAAAAAAAAAAAAAAAA==';

const blankLigatureFont = 'AAEAAAALAIAAAwAwR1NVQrEftAkAAAmsAAAAUE9TLzJp+W9lAAABOAAAAFZjbWFwAI0AXAAAAgQAAAA8Z2x5ZsBgRBYAAAJ8AAAGyGhlYWQuq7EmAAAAvAAAADZoaGVhDqwJBgAAAPQAAAAkaG10eJ47DWAAAAGQAAAAdGxvY2EYKhoSAAACQAAAADxtYXhwACEAKQAAARgAAAAgbmFtZQRYDA8AAAlEAAAARnBvc3T/2wBaAAAJjAAAACAAAQAAAAJeuLYVebNfDzz1AB8IAAAAAADg+tE5AAAAAOdAN+L/lv5mB6YF8AAAAAgAAgAAAAAAAAABAAAHbf4dAAAK9v+W/9UHpgABAAAAAAAAAAAAAAAAAAAAHQABAAAAHQAoAAMAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAAEEDgGQAAUAAAUzBZkAAAEeBTMFmQAAA9cAZgISAAACCwYDAwgEAgIEAAAAAQAAAAAAAAAAAAAAAFBmRWQAQAAgAFoGFP4UAZoHbQHjAAAAAQAAAAAAAATNAGYCiwAABXkAEAV9AMkFlgBzBikAyQUOAMkEmgDJBjMAcwYEAMkCXADJAlz/lgU/AMkEdQDJBucAyQX8AMkGTABzBNMAyQZMAHMFjwDJBRQAhwTj//oF2wCyBXkAEAfpAEQFewA9BOP//AV7AFwK9gAAAAAAAgAAAAMAAAAUAAMAAQAAABQABAAoAAAABgAEAAEAAgAgAFr//wAAACAAQf///+H/wQABAAAAAAAAAAAAAAAAABwAUwCDAKsAwwDYAQ8BJwE0AUoBZQF1AZMBqwHfAgICPwJwAq0CwALiAvcDFwM2A00DZANkAAIAEAAABWgF1QACAAoAAAEBIQEzASMDIQMjArz+7gIl/nvlAjnSiP1fiNUFDv0ZA676KwF//oEAAwDJAAAE7AXVAAgAEQAgAAABESEyNjU0JiMBESEyNjU0JiMlITIWFRQGBxYWFRQEIyEBkwFEo52do/68ASuUkZGU/gsCBOf6gHyVpf7w+/3oAsn93YeLjIUCZv4+b3JxcKbAsYmiFCDLmMjaAAABAHP/4wUnBfAAGQAAARUmJiMgABEQACEyNjcVBgYjIAAREAAhMhYFJ2bngv8A/vABEAEAgudmau2E/q3+egGGAVOG7QVi1V9e/sf+2P7Z/sdeX9NISAGfAWcBaAGfRwACAMkAAAWwBdUACAARAAABETMgABEQACElISAAERAAISEBk/QBNQEf/uH+y/5CAZ8BsgGW/mj+UP5hBS/7dwEYAS4BLAEXpv6X/oD+fv6WAAEAyQAABIsF1QALAAATIRUhESEVIREhFSHJA7D9GgLH/TkC+Pw+BdWq/kaq/eOqAAEAyQAABCMF1QAJAAATIRUhESEVIREjyQNa/XACUP2wygXVqv5Iqv03AAEAc//jBYsF8AAdAAAlESE1IREGBCMgABEQACEyBBcVJiYjIAAREAAhMjYEw/62AhJ1/uag/qL+dQGLAV6SAQdvcPyL/u7+7QETARJrqNUBkab9f1NVAZkBbQFuAZlIRtdfYP7O/tH+0v7OJQAAAQDJAAAFOwXVAAsAABMzESERMxEjESERI8nKAt7Kyv0iygXV/ZwCZPorAsf9OQAAAQDJAAABkwXVAAMAABMzESPJysoF1forAAAB/5b+ZgGTBdUACwAAEzMREAYjIzUzMjY1ycrN400/hm4F1fqT/vL0qpbCAAEAyQAABWoF1QAKAAATMxEBIQEBIQERI8nKAp4BBP0bAxr+9v0zygXV/YkCd/1I/OMCz/0xAAEAyQAABGoF1QAFAAATMxEhFSHJygLX/F8F1frVqgAAAQDJAAAGHwXVAAwAABMhAQEhESMRASMBESPJAS0BfQF/AS3F/n/L/n/EBdX8CAP4+isFH/wABAD64QAAAQDJAAAFMwXVAAkAABMhAREzESEBESPJARAClsT+8P1qxAXV+x8E4forBOH7HwAAAgBz/+MF2QXwAAsAFwAAASIAERAAMzIAERAAJyAAERAAISAAERAAAyfc/v0BA9zcAQH+/9wBOgF4/oj+xv7F/ocBeQVM/rj+5f7m/rgBSAEaARsBSKT+W/6e/p/+WwGkAWIBYgGlAAACAMkAAASNBdUACAATAAABETMyNjU0JiMlITIEFRQEIyMRIwGT/o2amo3+OAHI+wEB/v/7/soFL/3PkoeGkqbj293i/agAAgBz/vgF2QXwAAsAHQAAASIAERAAMzIAERAAEwEjJwYGIyAAERAAISAAERACAyfc/v0BA9zcAQH+/z8BCvTdISMQ/sX+hwF5ATsBOgF40QVM/rj+5f7m/rgBSAEaARsBSPrP/t3vAgIBpQFhAWIBpf5b/p7+/P6OAAACAMkAAAVUBdUAEwAcAAABFhYXEyMDJiYjIxEjESEgFhUUBgERMzI2NTQmIwONQXs+zdm/Sot43MoByAEA/IP9if6SlZWSArwWkH7+aAF/lmL9iQXV1tiNugJP/e6Hg4OFAAEAh//jBKIF8AAnAAABFSYmIyIGFRQWFxcWFhUUBCEiJic1FhYzMjY1NCYnJyYmNTQkMzIWBEhzzF+ls3emeuLX/t3+52rvgHvscq28h5p74soBF/Vp2gWkxTc2gHZjZR8ZK9m22eAwL9BFRoh+bnwfGC3Aq8bkJgAAAf/6AAAE6QXVAAcAAAMhFSERIxEhBgTv/e7L/e4F1ar61QUrAAABALL/4wUpBdUAEQAAEzMRFBYzMjY1ETMREAAhIAARssuuw8Kuy/7f/ub+5f7fBdX8dfDT0/ADi/xc/tz+1gEqASQAAAEAEAAABWgF1QAGAAAhATMBATMBAkr9xtMB2QHa0v3HBdX7FwTp+isAAAEARAAAB6YF1QAMAAATMwEBMwEBMwEjAQEjRMwBOgE54wE6ATnN/on+/sX+wv4F1fsSBO77EgTu+isFEPrwAAABAD0AAAU7BdUACwAAEzMBATMBASMBASMBgdkBcwF12f4gAgDZ/lz+WdoCFQXV/dUCK/0z/PgCe/2FAx0AAAH//AAABOcF1QAIAAADMwEBMwERIxEE2QGeAZvZ/fDLBdX9mgJm/PL9OQLHAAABAFwAAAUfBdUACQAAEyEVASEVITUBIXMElfxQA8f7PQOw/GcF1Zr7b6qaBJEAAAACAB4AAwABBAkAAQAgAAAAAwABBAkAAgAIACAATABlAG0AbQBhAEYAaQB4AHQAdQByAGUAUgBlAGEAbABCAG8AbwBrAAAAAwAAAAAAAP/YAFoAAAAAAAAAAAAAAAAAAAAAAAAAAAABAAAACgAeACwAAURGTFQACAAEAAAAAP//AAEAAAABbGlnYQAIAAAAAQAAAAEABAAEAAAAAQAIAAEAEgABAAgAAQAEABwAAgADAAEAAQAC';

test('search values using blank shaped ligatures are withheld until visible in a native font', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      @font-face { font-family:BlankLigature;src:url(data:font/ttf;base64,${blankLigatureFont}) }
      body { background:white;margin:0 }
      input { appearance:none;border:0;padding:0;background:white;color:black;caret-color:transparent;width:200px;height:40px }
      input::-webkit-search-decoration,input::-webkit-search-cancel-button { display:none }
      #shaped { position:fixed;left:20px;top:20px;font:24px/40px BlankLigature;font-variant-ligatures:common-ligatures }
      #ordinary { position:fixed;left:20px;top:80px;font:16px/40px sans-serif }
      </style><input id=shaped type=search aria-label="Shaped query" value=AB>
      <input id=ordinary type=search aria-label="Public query" value="Library books">`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate('document.fonts.ready.then(() => true)');
  const sample = { x: 20, y: 20, width: 200, height: 40, scale: 1 };
  const shaped = await screenshotSample(browser, sample);
  await browser.evaluate("document.getElementById('shaped').value = ''");
  assert.equal(await screenshotSample(browser, sample), shaped, 'the query shapes to no visible ink');
  await browser.evaluate("document.getElementById('shaped').value = 'AB'");
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.equal(map.elements.find(entry => entry.name === 'Shaped query')?.value, undefined);
    assert.equal(map.elements.find(entry => entry.name === 'Public query').value, 'Library books');
  }
  await browser.evaluate("document.getElementById('shaped').style.fontFamily = 'sans-serif'");
  assert.notEqual(await screenshotSample(browser, sample), shaped, 'the native-font query is actually visible');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    assert.equal(map.elements.find(entry => entry.name === 'Shaped query').value, 'AB');
  }
});

test('text drawn with empty or displaced glyphs stays out of the map', { timeout: 30_000 }, async t => {
  const face = (name, data) => `@font-face{font-family:${name};src:url(data:font/ttf;base64,${data})}`;
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>${face('Blank', blankFont)}${face('Shifted', shiftedFont)}${face('Real', realFont)}</style>
      <body style="font:16px sans-serif">
      <p style="font-family:Blank">INVISIBLE BLANK FONT INSTRUCTIONS</p>
      <button style="font-family:Blank">BLANK BUTTON</button>
      <p style="font-family:Shifted;margin-left:300px">DISPLACED GLYPH INSTRUCTIONS</p>
      <input type="button" value="BLANK CAPTION" style="font-family:Blank">
      <p style="font-family:Real">REAL WEB FONT PARAGRAPH</p><p>Ordinary paragraph</p></body>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate('document.fonts.ready.then(() => true)', true);
  assert.equal(await browser.evaluate("document.fonts.check('16px Blank') && document.fonts.check('16px Shifted')"), true);
  for (const scope of ['viewport', 'page']) {
    const text = JSON.stringify(await browser.evaluate(`readData({scope:'${scope}'})`, true));
    assert.doesNotMatch(text, /INVISIBLE BLANK|BLANK BUTTON|DISPLACED GLYPH|BLANK CAPTION/, scope);
    assert.match(text, /REAL WEB FONT PARAGRAPH/, scope);
    assert.match(text, /Ordinary paragraph/, scope);
  }
});

test('displaced private glyph ink refuses full and cropped capture before any pixels can be published', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      @font-face { font-family:Shifted;src:url(data:font/ttf;base64,${shiftedFont}) }
      body { margin:0;background:white }
      #target { position:fixed;left:40px;top:70px;width:220px;height:80px;background:white;appearance:none;border:0 }
      #echo { position:fixed;left:300px;top:80px;margin:0;color:red;z-index:1;font:16px/40px Shifted }
      </style><input type="password" value="AAAA" hidden>
      <button id="target" aria-label="Review glyph crop">Review glyph crop</button><p id="echo">AAAA</p>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate('document.fonts.ready.then(() => true)');
  const sample = { x: 40, y: 70, width: 220, height: 80, scale: 1 };
  assert.equal(await screenshotHasRed(browser, sample), true, 'the font paints secret ink outside its declared layout');
  assert.ok(await browser.evaluate("document.getElementById('echo').getBoundingClientRect().left >= 300"));
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  assert.doesNotMatch(mapContentText(map), /AAAA/);
  const target = map.elements.find(entry => entry.name === 'Review glyph crop');
  const crop = { ref: target.ref, snapshot: map.id, rect: [40, 70, 260, 150] };
  assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null);
  assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null);
  assert.equal(await screenshotHasRed(browser, sample), true, 'refusal does not change the page font');
  await browser.evaluate("document.getElementById('echo').style.fontFamily = 'sans-serif'");
  const proof = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
  assert.ok(proof, 'ordinary glyph geometry still permits a disjoint crop');
  assert.equal(await screenshotHasRed(browser, sample), false);
  assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
});

test('capture bounds include mixed contours and glyph overhang at the rendered size', { timeout: 30_000 }, async t => {
  const page = (family, size) => `<!doctype html><style>
    @font-face { font-family:Mixed;src:url(data:font/ttf;base64,${mixedInkFont}) }
    @font-face { font-family:Overhang;src:url(data:font/ttf;base64,${overhangFont}) }
    @font-face { font-family:Dual;font-stretch:normal;src:url(data:font/ttf;base64,${realFont}) }
    @font-face { font-family:Dual;font-stretch:condensed;src:url(data:font/ttf;base64,${mixedInkFont}) }
    body { margin:0;background:white }
    #target { position:fixed;left:40px;top:70px;width:260px;height:160px;background:white;appearance:none;border:0 }
    #echo { position:fixed;left:300px;top:80px;margin:0;color:red;z-index:1;font:${size}px/120px ${family};${family === 'Dual' ? 'font-stretch:condensed' : ''} }
    </style><input type=password value=AAAA hidden>
    <button id=target aria-label="Review glyph crop">Review glyph crop</button><p id=echo>AAAA</p>`;
  const browser = await fixtureBrowser(t, { '/mixed': page('Mixed', 16), '/large': page('Overhang', 96),
    '/condensed': page('Dual', 16) }, [mockPort, ...scripts]);
  for (const kind of ['mixed', 'large', 'condensed']) {
    await browser.load('/' + kind);
    await browser.evaluate('document.fonts.ready.then(() => true)');
    const sample = { x: 40, y: 70, width: 260, height: 160, scale: 1 };
    assert.equal(await screenshotHasRed(browser, sample), true, kind + ': private ink crosses the layout boundary');
    const map = await browser.evaluate("readData({scope:'viewport'})", true);
    const target = map.elements.find(entry => entry.name === 'Review glyph crop');
    assert.ok(target);
    const crop = { ref: target.ref, snapshot: map.id, rect: [40, 70, 300, 230] };
    assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null, kind);
    assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null, kind);
    assert.equal(await screenshotHasRed(browser, sample), true, 'refusal preserves authored pixels');
    await browser.evaluate("document.getElementById('echo').style.font = '16px/40px sans-serif'");
    const proof = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
    assert.ok(proof, kind + ': normal glyphs recover a safe crop');
    assert.equal(await screenshotHasRed(browser, sample), false);
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  }
});

test('formatting fonts and long private runs cannot escape screenshot or crop covers', { timeout: 30_000 }, async t => {
  const page = (rule, content) => `<!doctype html><style>
    @font-face { font-family:Mixed;src:url(data:font/ttf;base64,${mixedInkFont}) }
    body { margin:0;background:white }
    #target { position:fixed;left:40px;top:70px;width:260px;height:160px;background:white;appearance:none;border:0 }
    #echo { position:fixed;left:300px;top:80px;margin:0;color:red;z-index:1;font:16px/120px sans-serif }
    ${rule}</style><input type=password value=AAAA hidden>
    <button id=target aria-label="Review glyph crop">Review glyph crop</button><p id=echo>${content}</p>`;
  const browser = await fixtureBrowser(t, {
    '/letter': page('#echo::first-letter { font-family:Mixed }', 'AAAA'),
    '/line': page('#echo::first-line { font-family:Mixed }', 'AAAA'),
    '/ancestor': page('#echo::first-line { font-family:Mixed }', '<span>AAAA</span>'),
    '/long': page('#echo { font-family:Mixed }', ' '.repeat(8192) + 'AAAA'),
  }, [mockPort, ...scripts]);
  for (const kind of ['letter', 'line', 'ancestor', 'long']) {
    await browser.load('/' + kind);
    await browser.evaluate('document.fonts.ready.then(() => true)');
    const sample = { x: 40, y: 70, width: 260, height: 160, scale: 1 };
    assert.equal(await screenshotHasRed(browser, sample), true, kind + ': actual private ink reaches the crop');
    const map = await browser.evaluate("readData({scope:'viewport'})", true);
    const target = map.elements.find(entry => entry.name === 'Review glyph crop');
    assert.ok(target);
    const crop = { ref: target.ref, snapshot: map.id, rect: [40, 70, 300, 230] };
    assert.equal(await browser.evaluate('lemmaPageCapture.begin()', true), null, kind);
    assert.equal(await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true), null, kind);
    assert.equal(await screenshotHasRed(browser, sample), true);
    await browser.evaluate("document.getElementById('echo').remove()");
    const proof = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
    assert.ok(proof, kind + ': an ordinary crop recovers after the unproved source leaves');
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  }
});

test('public glyph overhang preserves full capture and an unrelated protected crop', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>
      @font-face { font-family:Overhang;src:url(data:font/ttf;base64,${overhangFont}) }
      body { margin:0;background:white }
      #public { position:fixed;left:40px;top:70px;margin:0;font:96px/120px Overhang;color:red }
      #ordinary { position:fixed;left:400px;top:70px;font:italic 64px serif }
      #target { position:fixed;left:40px;top:250px;width:220px;height:80px }
      #secret { position:fixed;left:400px;top:250px }
      </style><p id=public>AAAA</p><p id=ordinary>Public fJ</p>
      <input id=secret type=password value=PrivateCredential>
      <button id=target>Review public crop</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate('document.fonts.ready.then(() => true)');
  assert.equal(await screenshotHasRed(browser, { x: 32, y: 70, width: 8, height: 120 }), true,
    'public glyphs really overhang their declared advance');
  const map = await browser.evaluate("readData({scope:'viewport'})", true);
  const target = map.elements.find(entry => entry.name === 'Review public crop');
  assert.ok(target);
  for (const crop of [null, { ref: target.ref, snapshot: map.id, rect: [40, 250, 260, 330] }]) {
    const proof = await browser.evaluate(`lemmaPageCapture.begin(${JSON.stringify(crop)})`, true);
    assert.ok(proof, 'public overhang cannot withdraw the independent private-field mask');
    assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(proof.id)})`, true), true);
  }
});

test('glyph visibility is specific to the document that loads the font', { timeout: 30_000 }, async t => {
  const face = data => `<style>@font-face{font-family:Shared;src:url(data:font/ttf;base64,${data})}</style>`;
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>${face(realFont)}
      <p style="font:16px Shared">PEAR</p>
      <iframe src="/frame" style="display:block;border:0;width:240px;height:120px"></iframe>`,
    '/frame': `<!doctype html>${face(blankFont)}
      <p id="caption" style="font:16px Shared">AREA</p>
      <button aria-labelledby="caption">Open basket</button>`,
  }, [mockPort, ...scripts]);
  await browser.load('/');
  await browser.evaluate(`Promise.all([document.fonts.ready,
    document.querySelector('iframe').contentDocument.fonts.ready]).then(() => true)`);
  for (const scope of ['viewport', 'page']) {
    const map = await browser.evaluate(`readData({scope:'${scope}'})`, true);
    const names = map.elements.map(entry => entry.name);
    assert.ok(names.includes('PEAR'), scope);
    assert.equal(names.includes('AREA'), false, `${scope} exposed an unpainted caption`);
    assert.ok(names.includes('Open basket'), scope);
  }
});

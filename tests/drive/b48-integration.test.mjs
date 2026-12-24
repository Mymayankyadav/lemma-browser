// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  // The CDP fixture does not have Gecko's add-on DOM accessor.
  `Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', { get() { return this.shadowRoot; } });`,
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'frame-map.js', 'settle.js', 'page-map.js', 'page-input.js'].map(
    file => readFile(new URL(file, root), 'utf8'),
  )),
  'const editorEvents = [];',
];

const page = `<!doctype html><title>B48 integration</title>
<style>body{margin:0} #canvas{display:block;width:200px;height:80px;background:#246} .row{height:40px}</style>
<button id="plain" style="width:120px;height:32px">Details</button>
<canvas id="canvas" width="200" height="80"></canvas>
<form id="search" action="/search" method="get"><input id="q" name="q" aria-label="Query" style="width:140px;height:28px"></form>
<input id="secret" type="password" value="FixturePass" aria-label="Pass" style="width:140px;height:28px">
<label id="plainlabel" for="q">Query label</label>
<div id="react" onclick="window.hit = 1" style="width:140px;height:30px">Div button</div>
<iframe id="opaque" sandbox src="/frame" style="width:200px;height:90px;border:0"></iframe>`;

const call = (browser, operation, options) => browser.evaluate(
  `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)}, e => editorEvents.push(e))`, true,
);

// The viewport's visual size, so a test can name a point as a fraction of it (what the host sends).
const fraction = async (browser, selector, dx = 0.5, dy = 0.5) => browser.evaluate(`(() => {
  const box = document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();
  const view = window.visualViewport;
  return { fx: (box.left + box.width * ${dx}) / view.width, fy: (box.top + box.height * ${dy}) / view.height };
})()`, true);

test('published targets and frame routes outlive eight other reads without expanding ordinary history', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  const state = await browser.evaluate(`(async () => {
    const node = document.querySelector('#opaque');
    const frameReports = [{ node, frameId: 7, origin: 'https://booking.example', documentId: 'doc-1',
      reply: { id: '111-222-333:1', elements: [
        { ref: 'e1', role: 'button', name: 'Book now', rect: [10, 20, 90, 50] },
        { ref: 'e2', role: 'button', name: 'Cancel', rect: [10, 55, 90, 80] },
      ] } }];
    const map = await lemmaPageMap.read({ scope: 'page', frameReports });
    const ref = map.elements.find(e => e.name === 'Details').ref;
    const book = map.elements.find(e => e.name === 'Book now').ref;
    const routes = lemmaPageMap.publishSnapshot?.(map.id);
    const point = lemmaPageMap.registerPointTarget(document.querySelector('#plain'), []);
    const ordinary = [];
    for (let i = 0; i < 9; i++) ordinary.push((await lemmaPageMap.read({ scope: 'page' })).id);
    const failed = lemmaPageMap.publishSnapshot?.(ordinary[0]);
    return { id: map.id, ref, routes, failed, book, ordinary,
      live: !!lemmaPageMap.currentTarget(ref, map.id),
      route: lemmaPageMap.frameRoute(book, map.id)?.snapshot,
      point: !!lemmaPageMap.currentTarget(point.ref, point.snapshot),
      history: ordinary.map(id => !!lemmaPageMap.currentTarget(ref, id)) };
  })()`, true);
  assert.equal(state.live, true, 'the exact published target must survive');
  assert.equal(state.point, true);
  assert.equal(state.route, '111-222-333:1');
  assert.deepEqual(state.routes, [{ frameId: 7, origin: 'https://booking.example', documentId: 'doc-1', snapshot: state.route }]);
  assert.equal(state.failed, null);
  assert.deepEqual(state.history, [false, ...Array(8).fill(true)]);
  const prepared = await call(browser, 'input-prepare', { action: 'click', snapshot: state.id, ref: state.ref });
  assert.ok(prepared.ticket, 'the original ref reaches real input preparation');
  const later = await browser.evaluate(`(async () => {
    const { id, ref, book, ordinary } = ${JSON.stringify(state)};
    const next = ordinary.at(-1);
    const routes = lemmaPageMap.publishSnapshot(next);
    for (let i = 0; i < 9; i++) await lemmaPageMap.mediaInfo();
    const obsolete = !!lemmaPageMap.currentTarget(ref, id) || !!lemmaPageMap.frameRoute(book, id);
    lemmaPageMap.publishSnapshot(null, id);
    const retained = !!lemmaPageMap.currentTarget(ref, next);
    lemmaPageMap.publishSnapshot(null, next);
    return { routes, obsolete, retained, released: !lemmaPageMap.currentTarget(ref, next) };
  })()`, true);
  assert.deepEqual(later, { routes: [], obsolete: false, retained: true, released: true });
});

test('a point step resolves the element under the point into the ordinary prepare path', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');

  // A button: the description is the ref step's, with a ticket, a synthetic ref and its own snapshot.
  const tap = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, '#plain') });
  assert.equal(tap.eligible, true);
  assert.equal(tap.role, 'button');
  assert.equal(tap.name, 'Details');
  assert.match(tap.ref, /^e[1-9][0-9]*$/);
  assert.match(tap.snapshot, /^[0-9-]+:[1-9][0-9]*$/);
  assert.ok(tap.ticket > 0 && Array.isArray(tap.rect) && tap.view);
  // The ticket works through the existing proof: validate returns the same description (the fence is armed).
  assert.equal((await call(browser, 'input-validate', { ticket: tap.ticket })).name, 'Details');

  // A canvas has no role. It is a region that can still be tapped, never a refusal and never NAVIGATE-shaped.
  const canvas = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, '#canvas') });
  assert.equal(canvas.role, 'region');
  assert.equal(canvas.eligible, true);
  assert.equal(canvas.destination, null);

  // A div with a click handler resolves to itself (a nested span would resolve to it too).
  const react = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, '#react') });
  assert.equal(react.role, 'button');
  assert.equal(react.eligible, true);

  // A secret field is described as sensitive and is never eligible.
  const secret = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, '#secret') });
  assert.equal(secret.sensitive, true);
  assert.equal(secret.eligible, false);
  assert.doesNotMatch(JSON.stringify(secret), /FixturePass/);

  // A label activates another control: refused rather than bypassing the proof.
  const label = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, '#plainlabel') });
  assert.equal(label.eligible, false);

  // A sandboxed (opaque) frame has no document here: the bridge, not this script, names its origin.
  const frame = await browser.evaluate(`(() => {
    const result = lemmaPageInput.handle('input-point-prepare', ${JSON.stringify({ kind: 'tap', ...await fraction(browser, '#opaque') })}, () => {});
    return { unresolved: result.unresolved, hasNode: Boolean(result.frameNode) };
  })()`, true);
  assert.deepEqual(frame, { unresolved: true, hasNode: true });

  // Outside the view, malformed and unknown kinds are refused.
  assert.equal(await call(browser, 'input-point-prepare', { kind: 'tap', fx: 2, fy: 0.1 }), null);
  assert.equal(await call(browser, 'input-point-prepare', { kind: 'fling', fx: 0.1, fy: 0.1 }), null);
});

test('a point names the same element again and a replaced element differently', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<p>Frame</p>' }, scripts);
  await browser.load('/');
  const point = { kind: 'tap', ...await fraction(browser, '#plain') };
  const first = await call(browser, 'input-point-prepare', point);
  const again = await call(browser, 'input-point-prepare', point);
  assert.equal(first.name, 'Details');
  assert.equal(again.ref, first.ref);
  assert.notEqual(again.snapshot, first.snapshot);
  await browser.evaluate("const old = document.querySelector('#plain'); old.replaceWith(old.cloneNode(true))");
  const replaced = await call(browser, 'input-point-prepare', point);
  assert.equal(replaced.name, 'Details');
  assert.notEqual(replaced.ref, first.ref);
});

test('a drag names where it ends and refuses a private or foreign drop', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  const from = await fraction(browser, '#plain');
  const ok = await call(browser, 'input-point-prepare', { kind: 'drag', ...from, toFx: (await fraction(browser, '#canvas')).fx, toFy: (await fraction(browser, '#canvas')).fy });
  assert.equal(ok.eligible, true);
  const onSecret = await call(browser, 'input-point-prepare', { kind: 'drag', ...from, toFx: (await fraction(browser, '#secret')).fx, toFy: (await fraction(browser, '#secret')).fy });
  assert.equal(onSecret, null);
  assert.equal(await call(browser, 'input-point-prepare', { kind: 'drag', ...from }), null);
});

test('a key is prepared for the focused element only, and verified again at delivery', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');

  // Nothing focused: not_focused.
  await browser.evaluate('document.activeElement && document.activeElement.blur()');
  assert.deepEqual(await call(browser, 'input-key-prepare', { key: 'Enter' }), { code: 'not_focused' });

  // A secret field: secure_field, with no description and no ticket.
  await browser.evaluate("document.querySelector('#secret').focus()");
  assert.deepEqual(await call(browser, 'input-key-prepare', { key: 'Enter' }), { code: 'secure_field', sensitive: true });
  assert.deepEqual(await call(browser, 'input-key-prepare', { text: 'hunter2' }), { code: 'secure_field', sensitive: true });

  // A plain field: a ticket bound to that exact node, in its form.
  await browser.evaluate("document.querySelector('#q').focus()");
  const prepared = await call(browser, 'input-key-prepare', { key: 'Enter' });
  assert.equal(prepared.eligible, true);
  assert.equal(prepared.plainEditor, true);
  assert.equal(prepared.form.method, 'get');
  assert.match(prepared.form.uri, /\/search$/);
  assert.equal(await call(browser, 'input-key-verify', { ticket: prepared.ticket, first: true }), true);
  assert.equal(await call(browser, 'input-key-verify', { ticket: prepared.ticket }), true);
  // The boundary arms for the proved key only (the arm itself needs the document-start boundary).
  assert.equal(await call(browser, 'input-key-arm', { ticket: prepared.ticket }), true);

  // Focus moves: the recipient is no longer the proved one, so nothing is delivered.
  await browser.evaluate("document.querySelector('#plain').focus()");
  assert.equal(await call(browser, 'input-key-verify', { ticket: prepared.ticket }), false);
  // A ticket from another preparation does not verify.
  assert.equal(await call(browser, 'input-key-verify', { ticket: prepared.ticket + 7 }), false);

  // Typed text is the ordinary type preparation on the focused plain editor.
  await browser.evaluate("document.querySelector('#q').focus()");
  const typing = await call(browser, 'input-key-prepare', { text: 'Pune' });
  assert.equal(typing.eligible, true);
  assert.equal(typing.sensitive, false);
  assert.doesNotMatch(JSON.stringify(typing), /Pune/);
  const validated = await call(browser, 'input-validate', { ticket: typing.ticket });
  assert.equal(validated.focusedEditor, true);
});

test('a key is held to the proved key and recipient by the document boundary', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  await browser.evaluate("document.querySelector('#q').focus(); window.keys = []; document.querySelector('#q').addEventListener('keydown', e => window.keys.push(e.key))");
  const prepared = await call(browser, 'input-key-prepare', { key: 'Enter' });
  assert.equal(await call(browser, 'input-key-arm', { ticket: prepared.ticket }), true);
  assert.equal(prepared.form.method, 'get');
  // A trusted Escape is not the proved key. It never reaches the page.
  await browser.command('Input.dispatchKeyEvent', { type: 'rawKeyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await browser.command('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  assert.deepEqual(await browser.evaluate('window.keys'), []);
});

test('listener evidence comes only from the privileged query and is bounded per map', { timeout: 60_000 }, async t => {
  const many = Array.from({ length: 3300 }, (_, index) => `<div class="p" id="p${index}" style="width:20px;height:20px;display:inline-block">x</div>`).join('');
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><title>Listeners</title>
    <div id="listened" aria-label="Listened action" style="width:90px;height:24px">Listened action</div>
    <div id="silent" aria-label="Silent text" style="width:90px;height:24px">Silent text</div>${many}` }, [
    ...scripts,
    `window.queries = 0;
     Object.defineProperty(globalThis, 'lemmaNativeListeners', { value: node => { window.queries++; return node.id === 'listened'; } });`,
  ]);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope: 'page'})", true);
  const clickable = map.elements.filter(entry => entry.role === 'clickable').map(entry => entry.name);
  assert.ok(clickable.includes('Listened action'), JSON.stringify(clickable));
  assert.ok(!clickable.includes('Silent text'));
  assert.ok(await browser.evaluate('window.queries', true) <= 3000, 'at most 3000 checks per map');
  // A page cannot supply the evidence: a property it sets on the node is not consulted.
  await browser.evaluate("document.querySelector('#silent').lemmaNativeListener = true; window.queries = 0");
  const again = await browser.evaluate("lemmaPageMap.read({scope: 'page'})", true);
  assert.ok(!again.elements.some(entry => entry.name === 'Silent text' && entry.role === 'clickable'));
});

test('without the privileged query a page script listener is not evidence', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><div id="d" aria-label="Scripted" style="width:90px;height:24px">Scripted</div>
    <script>document.getElementById('d').addEventListener('click', () => {});</script>` }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope: 'page'})", true);
  assert.ok(!map.elements.some(entry => entry.role === 'clickable' && entry.name === 'Scripted'));
});

test('cross-origin frames are stitched with one ref counter, offset rects and the browser-reported origin', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const node = document.querySelector('#opaque');
    const box = node.getBoundingClientRect();
    const reply = { id: '111-222-333:1', elements: [
      { ref: 'e1', role: 'button', name: 'Book now', rect: [10, 20, 90, 50], where: 'in_view' },
      { ref: 'e2', role: 'textbox', name: 'Guests', type: 'number', rect: [10, 60, 90, 80], value: 'FixturePass' },
      { ref: 'e3', role: 'frame', name: 'nested' },
    ] };
    const frameReports = [{ node, frameId: 7, origin: 'https://booking.example', documentId: 'doc-1', reply }];
    const map = await lemmaPageMap.read({ scope: 'page', screenshotMarks: true, frameReports });
    return { map, left: box.left, top: box.top };
  })()`, true);
  const { map, left, top } = result;
  const entries = map.elements;
  const refs = entries.map(entry => entry.ref);
  assert.equal(new Set(refs).size, refs.length, 'refs are unique across the page and its frames');
  const book = entries.find(entry => entry.name === 'Book now');
  const guests = entries.find(entry => entry.name === 'Guests');
  assert.equal(book.frame, 'https://booking.example');
  assert.equal(guests.frame, 'https://booking.example');
  assert.ok(!entries.some(entry => entry.name === 'nested'), 'a nested frame has no independent proof');
  const placeholder = entries.find(entry => entry.name === 'Frame (not readable)' && entry.role === 'frame');
  assert.ok(placeholder?.unreadable, 'Part E Done 5: an unproved nested frame still has a generic placeholder');
  assert.equal(placeholder.frame, undefined, 'the parent origin must not be reported as the nested origin');
  assert.equal(await browser.evaluate(`lemmaPageMap.frameRoute(${JSON.stringify(placeholder.ref)}, ${JSON.stringify(map.id)})`, true), null);
  assert.deepEqual(book.rect.map(Math.round), [10, 20, 90, 50].map((value, index) => Math.round(value + (index % 2 ? top : left))));
  assert.ok(!entries.find(entry => entry.name === 'Details').frame, 'the top document has no frame origin');
  assert.equal(JSON.stringify(map).includes('FixturePass'), false, 'the top document screens what a frame sends');
  // The frame's iframe is listed for the screenshot with the origin the browser reported, in view.
  assert.equal(map.frames.length, 1);
  assert.equal(map.frames[0].origin, 'https://booking.example');
  // Without marks no rect and no frame list leave the page.
  const plain = await browser.evaluate(`lemmaPageMap.read({ scope: 'page', frameReports: [{ node: document.querySelector('#opaque'),
    frameId: 7, origin: 'https://booking.example', documentId: 'doc-1', reply: { id: '1-2-3:1', elements: [
      { ref: 'e1', role: 'button', name: 'Book now', rect: [10, 20, 90, 50] }] } }] })`, true);
  assert.ok(!('frames' in plain));
  assert.ok(plain.elements.filter(entry => entry.frame).every(entry => !('rect' in entry)));
  // The frame's own refs are never the page's: a route binds each page ref to that frame's document.
  const route = await browser.evaluate(`lemmaPageMap.frameRoute(${JSON.stringify(plain.elements.find(entry => entry.frame).ref)}, ${JSON.stringify(plain.id)})`, true);
  assert.deepEqual({ frameId: route.frameId, origin: route.origin, documentId: route.documentId, localRef: route.localRef },
    { frameId: 7, origin: 'https://booking.example', documentId: 'doc-1', localRef: 'e1' });
});

test('a frame that did not answer is listed as not readable with no children', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  const map = await browser.evaluate(`lemmaPageMap.read({ scope: 'page', screenshotMarks: true, frameReports: [{
    node: document.querySelector('#opaque'), frameId: 9, origin: 'https://slow.example', documentId: null, reply: null }] })`, true);
  const frame = map.elements.find(entry => entry.role === 'frame');
  assert.equal(frame.name, 'https://slow.example (not readable)');
  assert.equal(frame.unreadable, true);
  assert.ok(!map.elements.some(entry => entry.frame));
  assert.equal(map.frames[0].origin, 'https://slow.example');
  // A frame the browser holds no origin for is black in a screenshot: its origin is null.
  const unknown = await browser.evaluate(`lemmaPageMap.read({ scope: 'page', screenshotMarks: true, frameReports: [] })`, true);
  assert.equal(unknown.frames[0].origin, null);
  assert.equal(unknown.elements.find(entry => entry.role === 'frame').name, 'Frame (not readable)');
});

test('Part E Done 2: an authenticated nested control is clipped at every ancestor and keeps the leaf origin', {
  timeout: 30_000,
}, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<button>Outer</button>' }, scripts);
  await browser.load('/');
  const result = await browser.evaluate(`(async () => {
    const node = document.querySelector('#opaque');
    const box = node.getBoundingClientRect();
    const report = { node, frameId: 7, origin: 'https://outer.example', documentId: 'outer-doc',
      reply: { id: '111-222-333:1', elements: [{ ref: 'e1', role: 'frame', rect: [20, 20, 180, 85] }],
        embeddings: [{ref:'e1', frameId:9}] },
      children: [{ ref: 'e1', frameId: 9, origin: 'https://leaf.example', documentId: 'leaf-doc',
        box: [20, 20, 180, 85], clip: [35, 20, 150, 80], reply: { id: '111-222-333:2', elements: [
          { ref: 'e1', role: 'button', name: 'Apply nested choice', rect: [5, 4, 155, 63] },
        ] } }],
    };
    const map = await lemmaPageMap.read({ scope: 'viewport', screenshotMarks: true, frameReports: [report] });
    const target = map.elements.find(entry => entry.name === 'Apply nested choice');
    const route = target && lemmaPageMap.frameRoute(target.ref, map.id);
    return { target, route, ids: map.elements.map(entry => entry.ref), origin: map.frames[0].origin,
      left: box.left, top: box.top };
  })()`, true);
  assert.equal(result.target.frame, 'https://leaf.example');
  assert.deepEqual(result.target.rect, [35 + result.left, 24 + result.top, 150 + result.left, 80 + result.top]);
  assert.equal(result.route.documentId, 'leaf-doc');
  assert.equal(result.route.path[0].documentId, 'outer-doc');
  assert.equal(new Set(result.ids).size, result.ids.length);
  assert.equal(result.origin, null, 'an opaque ancestor with nested content must be covered in screenshots');
});

test('Part D Done 4: the viewport budget keeps in-view frame targets ahead of below-viewport top targets', {
  timeout: 30_000,
}, async t => {
  const filler = Array.from({ length: 300 }, (_, i) =>
    `<button aria-label="Long page option ${i}: Mumbai to Pune via the main station">Option ${i}</button>`).join('');
  const browser = await fixtureBrowser(t, { '/': `<!doctype html>
    <button>Top action</button><iframe sandbox src="/frame" style="display:block;width:300px;height:160px"></iframe>
    <div style="margin-top:1200px">${filler}</div>`, '/frame': '<button>Frame action</button>' }, scripts);
  await browser.load('/');
  const map = await browser.evaluate(`lemmaPageMap.read({ scope: 'page', frameReports: [{
    node: document.querySelector('iframe'), origin: 'https://booking.example', frameId: 7, documentId: 'doc',
    reply: { id: '1-2-3:1', elements: [{ ref: 'e1', role: 'button', name: 'Frame action', rect: [10, 10, 120, 40] }] }
  }] })`, true);
  assert.equal(map.truncated, true);
  const frame = map.elements.findIndex(entry => entry.name === 'Frame action');
  const below = map.elements.findIndex(entry => entry.where === 'below');
  assert.ok(frame >= 0 && below > frame, 'the frame action must precede spending tokens below the viewport');
  assert.equal(map.elements[frame].where, 'in_view');
});

test('Part D Done 1–2: a mapped label clicks its proved ordinary input and refuses private or ambiguous associations', {
  timeout: 30_000,
}, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html>
    <style>label{display:inline-block;width:200px;height:25px} div{margin:10px}</style>
    <div><label for="direct">Direct trains only</label><input id="direct" aria-label="Direct option" type="checkbox"></div>
    <div><label for="password">Private field label</label><input id="password" type="password"></div>
    <div><label for="ambiguous">Ambiguous choice</label>
      <input id="ambiguous" aria-label="First choice" type="checkbox"><input id="ambiguous" type="checkbox"></div>` }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({ scope: 'page' })", true);
  const prepare = name => {
    const entry = map.elements.find(entry => entry.name === name && entry.role === 'clickable');
    assert.ok(entry, `the map exposes ${name}`);
    return call(browser, 'input-prepare', { action: 'click', snapshot: map.id, ref: entry.ref });
  };
  assert.equal((await prepare('Ambiguous choice'))?.eligible, false);
  const privateLabel = map.elements.find(entry => entry.name === 'Private field label' && entry.role === 'clickable');
  if (privateLabel) {
    const privateTarget = await call(browser, 'input-prepare', { action: 'click', snapshot: map.id, ref: privateLabel.ref });
    assert.equal(privateTarget?.eligible === true, false);
  } else {
    const point = await call(browser, 'input-point-prepare', { kind: 'tap', ...await fraction(browser, 'label[for=password]') });
    assert.equal(point?.eligible === true, false);
  }
  const ordinary = await prepare('Direct trains only');
  assert.equal(ordinary.eligible, true);
  assert.equal(ordinary.role, 'checkbox');
  assert.equal(ordinary.type, 'checkbox');
  assert.match(ordinary.name, /Direct trains only.*Direct option/, 'classification sees both names');
  const hit = await call(browser, 'input-validate', { ticket: ordinary.ticket });
  assert.ok(hit?.eligible);
  const [left, top, right, bottom] = hit.rect;
  const pointer = { x: (left + right) / 2, y: (top + bottom) / 2, button: 'left', clickCount: 1 };
  await browser.command('Input.dispatchMouseEvent', { ...pointer, type: 'mousePressed', buttons: 1 });
  await browser.command('Input.dispatchMouseEvent', { ...pointer, type: 'mouseReleased', buttons: 0 });
  assert.equal(await browser.evaluate("document.querySelector('#direct').checked"), true);
  assert.equal((await call(browser, 'input-effect', { ticket: ordinary.ticket })).effective, true);
});

test('editor zoom changes settlement even without a DOM mutation and settles only on stable geometry', async t => {
  const browser = await fixtureBrowser(t, { '/': '<!doctype html><input><button>Apply</button>' }, scripts);
  await browser.command('Emulation.setDeviceMetricsOverride', { width:390, height:844, deviceScaleFactor:2, mobile:true });
  await browser.load('/');
  const before = await browser.evaluate('lemmaPageSettle.start().mutationRevision', true);
  const scale = await browser.evaluate('visualViewport.scale');
  await browser.command('Emulation.setPageScaleFactor', { pageScaleFactor:1.5 });
  assert.notEqual(await browser.evaluate('visualViewport.scale'), scale);
  const zoomed = await browser.evaluate('lemmaPageSettle.sample().mutationRevision', true);
  assert.ok(zoomed > before, 'viewport movement must reset the quiet window');
  assert.equal(await browser.evaluate('lemmaPageSettle.sample().mutationRevision', true), zoomed);
  await browser.evaluate('lemmaPageSettle.stop()', true);
});

test('the settle witness counts DOM change and treats an opaque frame as unproved unless its own witness is supplied', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': page, '/frame': '<!doctype html><button>Inside</button>' }, scripts);
  await browser.load('/');
  // Without the frame witness an opaque frame makes quiet unprovable.
  assert.equal(await browser.evaluate('lemmaPageSettle.start()', true), null);
  const witnessed = await browser.evaluate('lemmaPageSettle.start({ allowOpaque: true })', true);
  assert.equal(witnessed.opaqueFrames.length, 1);
  const before = await browser.evaluate('lemmaPageSettle.sample().mutationRevision', true);
  assert.equal(await browser.evaluate('lemmaPageSettle.sample().mutationRevision', true), before);
  await browser.evaluate("document.body.append(document.createElement('p'))");
  assert.ok(await browser.evaluate('lemmaPageSettle.sample().mutationRevision', true) > before);
  await browser.evaluate('lemmaPageSettle.stop()', true);
  assert.equal(await browser.evaluate('lemmaPageSettle.sample()', true), null);
});

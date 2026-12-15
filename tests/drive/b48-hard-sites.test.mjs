// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { once } from 'node:events';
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

test('the child proves its own editor and refuses a pointer delivered to its neighbour', async t => {
  const child = createServer((_request, reply) => {
    reply.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    reply.end(`<!doctype html><form><label for="city">Frame city</label><input id="city" type="text">
        <button type="button">Apply frame form</button></form>`);
  });
  child.listen(0, '127.0.0.1');
  await once(child, 'listening');
  t.after(() => { child.closeAllConnections(); child.close(); });
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><iframe style="border:0" width="300" height="250"
          src="http://127.0.0.1:${child.address().port}/"></iframe>`,
  }, scripts);
  await browser.load('/');
  const { frameTree } = await browser.command('Page.getFrameTree');
  const { executionContextId } = await browser.command('Page.createIsolatedWorld', {
    frameId: frameTree.childFrames[0].frame.id, worldName: 'lemma-fixture',
  });
  const query = async expression => {
    const { result, exceptionDetails } = await browser.command('Runtime.evaluate', {
      contextId: executionContextId, expression, awaitPromise: true, returnByValue: true,
    });
    assert.ifError(exceptionDetails);
    return result.value;
  };
  const [left, top] = await browser.evaluate(`(() => {
    const box = document.querySelector('iframe').getBoundingClientRect();
    return [box.left, box.top];
  })()`);
  const [ticket, field, neighbour] = await query(`(async () => {
    const map = await lemmaPageMap.read({scope:'viewport'});
    const field = map.elements.find(entry => entry.name === 'Frame city' && entry.role === 'textbox');
    const prepared = lemmaPageInput.handle('input-prepare', {
      action: 'type', text: 'Pune', ref: field.ref, snapshot: map.id,
    });
    const ticket = prepared.ticket;
    const validated = lemmaPageInput.handle('input-validate', { ticket });
    const hit = lemmaPageInput.handle('input-hit', { ticket, leased: true });
    const box = document.querySelector('button').getBoundingClientRect();
    return [ticket, validated && hit.rect, [box.left, box.top, box.right, box.bottom]];
  })()`);
  const status = () => query(`lemmaPageInput.handle('input-editor',{ ticket:${ticket}, traceEditor:true })`);
  const click = async ([x, y, right, bottom]) => {
    for (const type of ['mousePressed', 'mouseReleased']) {
      await browser.command('Input.dispatchMouseEvent', {
        type, button:'left', clickCount:1, x:left + (x + right) / 2, y:top + (y + bottom) / 2,
      });
    }
  };
  assert.deepEqual(await status(), { focused: false, waiting: 'pointer' });
  await click(field);
  await new Promise(resolve => setTimeout(resolve, 450));
  assert.deepEqual(await status(), { focused: true });
  assert.equal(await query(`lemmaPageInput.handle('input-editor',{ ticket:${ticket + 1}, traceEditor:true })`), null);
  assert.equal(await query(`lemmaPageInput.handle('input-prove',{ ticket:${ticket + 1} })`), 'sensitive');
  // The focus-ring allowance is confined to the release comparison.
  assert.equal(await query(`lemmaPageMap.liveNames(lemmaPageMap.redactionSecrets())(
    document.querySelector('input'), 'textbox', false)`), '');
  await click(neighbour);
  assert.deepEqual(await status(), { focused: false, waiting: 'boundary' });
  assert.equal(await query(`lemmaPageInput.handle('input-editor',{ ticket:${ticket} })`), null);
  assert.equal(await query("document.querySelector('input').value"), '');
});

test('release rejects a changed label, another cover, an author outline and a reclassified editor', async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>label{display:inline-block;width:72px}</style>
        <label for="city">Frame city</label><input id="city" type="text">`,
  }, scripts);
  for (const change of [
    "document.querySelector('label').textContent = 'New city'",
    "document.body.appendChild(document.createElement('div')).style.cssText='position:absolute;inset:0 auto auto 0;background:white;width:100px;height:40px'",
    "document.querySelector('input').style.outline = '6px solid black'",
    "document.querySelector('input').type = 'password'",
  ]) {
    await browser.load('/');
    await browser.evaluate(`document.getElementById('city').addEventListener('focus', () => { ${change}; })`);
    const [ticket, [l, top, r, bottom]] = await browser.evaluate(`(async () => {
      const map = await lemmaPageMap.read({scope:'viewport'});
      const field = map.elements.find(entry => entry.role === 'textbox' && entry.name === 'Frame city');
      const { ticket } = lemmaPageInput.handle('input-prepare', {
        action: 'type', text: 'Pune', ref: field.ref, snapshot: map.id,
      });
      return [ticket, lemmaPageInput.handle('input-validate', { ticket }).rect];
    })()`, true);
    for (const type of ['mousePressed', 'mouseReleased']) {
      await browser.command('Input.dispatchMouseEvent', {
        type, button:'left', clickCount:1, x:(l + r) / 2, y:(top + bottom) / 2,
      });
    }
    const proof = await browser.evaluate(`lemmaPageInput.handle('input-editor',{ticket:${ticket},traceEditor:true})`, true);
    assert.deepEqual(proof, { focused: false, waiting: 'boundary' }, change);
    assert.equal(await browser.evaluate(`lemmaPageInput.handle('input-prove',{ticket:${ticket}})`, true), 'sensitive');
    assert.equal(await browser.evaluate("document.querySelector('input').value"), '');
  }
});

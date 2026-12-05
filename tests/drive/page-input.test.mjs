// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js', 'page-input.js'].map(
  file => readFile(new URL(file, root), 'utf8'),
));
const html = await readFile(new URL('../../testing/fixtures/bf2-input.html', import.meta.url), 'utf8');

test('boundary registrations authorize only live frame routes in the requesting top-level tab', async () => {
  let register, check;
  const browser = { runtime: {
    onConnect: { addListener: listener => { register = listener; } },
    onMessage: { addListener: listener => { check = listener; } },
  } };
  const registry = await readFile(new URL('input-boundary-registry.js', root), 'utf8');
  runInNewContext(registry, { browser });
  function connect(tab, frameId) {
    let disconnect;
    register({ name: 'lemma-input-boundary', sender: { tab: { id: tab }, frameId },
      onDisconnect: { addListener: listener => { disconnect = listener; } } });
    return () => disconnect();
  }
  const ready = (tab, frames, frameId = 0) => check(
    { type: 'lemma-input-route-ready', frames }, { tab: { id: tab }, frameId },
  );
  const first = connect(7, 9);
  connect(7, 13);
  connect(8, 15);
  assert.equal(await ready(7, [9, 13]), true);
  assert.equal(await ready(7, [9, 15]), false);
  assert.equal(await ready(7, [9], 13), false);
  const replacement = connect(7, 9);
  first();
  assert.equal(await ready(7, [9, 13]), true);
  replacement();
  assert.equal(await ready(7, [9, 13]), false);
});

test('input proofs reject stale and sensitive targets and distinguish actual browser input from script effects', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': html }, [...scripts, 'const editorEvents = [];']);
  await browser.load('/');
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)},${JSON.stringify(options)}, e => editorEvents.push(e))`, true,
  );
  const page = async () => browser.evaluate("lemmaPageMap.read({scope: 'page'})", true);
  const awaitRef = async name => {
    const snapshot = await page();
    const node = snapshot.elements.find(entry => entry.name === name && entry.role !== 'text');
    assert.ok(node, name);
    return { node, snapshot: snapshot.id };
  };
  async function prepare(name, action, options = {}) {
    const { node, snapshot } = await awaitRef(name);
    const result = await call('input-prepare', { action, snapshot, ref: node.ref, ...options });
    assert.ok(result, name);
    return result;
  }
  async function tap(proof) {
    const [left, top, right, bottom] = proof.rect;
    const x = (left + right) / 2;
    const y = (top + bottom) / 2;
    await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', button: 'left', x, y, clickCount: 1 });
    await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', button: 'left', x, y, clickCount: 1 });
  }

  const sensitive = await prepare('Sensitive field', 'type');
  assert.equal(sensitive.sensitive, true);
  assert.equal(sensitive.eligible, false);
  assert.equal(await call('input-validate', { ticket: sensitive.ticket }), null);
  assert.equal(JSON.stringify(sensitive).includes('OnlyFixtureKnows'), false);
  const stale = await prepare('Activate result', 'click');
  await browser.evaluate("document.querySelector('#click').style.marginLeft = '48px'");
  assert.equal(await call('input-validate', { ticket: stale.ticket }), null);
  await browser.evaluate("document.querySelector('#click').style.marginLeft = ''");

  const click = await prepare('Activate result', 'click');
  const clickTicket = { ticket: click.ticket };
  const clickProof = await call('input-validate', { ...clickTicket, requestClick: true });
  await browser.evaluate("document.querySelector('#click').click()");
  assert.deepEqual(await browser.evaluate('editorEvents', true), []);
  assert.deepEqual(await call('input-effect', clickTicket), { effective: false });
  await tap(clickProof);
  assert.deepEqual(await call('input-effect', clickTicket), { effective: true });
  const [requestClick] = await browser.evaluate('editorEvents.splice(0)', true);
  assert.equal(requestClick.event, 'request-click');
  assert.ok(Math.abs(requestClick.time - Date.now()) < 5_000);

  const type = await prepare('Shelf', 'type');
  const typeTicket = { ticket: type.ticket };
  const typeProof = await call('input-validate', typeTicket);
  assert.equal(await call('input-editor', typeTicket), null);
  await tap(typeProof);
  assert.equal(await call('input-editor', typeTicket), null);
  await new Promise(resolve => setTimeout(resolve, 425));
  assert.deepEqual(await call('input-editor', typeTicket), { focused: true });
  await browser.evaluate("document.querySelector('#plain').setAttribute('autocomplete','current-password')");
  assert.equal(await call('input-editor', typeTicket), null);
  assert.deepEqual(await browser.evaluate('editorEvents', true), [
    { event: 'editor-invalidated', ticket: type.ticket },
  ]);
  await browser.evaluate("document.querySelector('#plain').removeAttribute('autocomplete')");
  assert.equal(await call('input-editor', typeTicket), null);

  const editable = await prepare('Shelf', 'type');
  const editableTicket = { ticket: editable.ticket };
  await tap(await call('input-validate', editableTicket));
  await new Promise(resolve => setTimeout(resolve, 425));
  assert.deepEqual(await call('input-editor', editableTicket), { focused: true });
  await browser.command('Input.insertText', { text: 'Gecko fixture text' });
  assert.deepEqual(await call('input-effect', { ...editableTicket, text: 'Gecko fixture text' }), { effective: true });
  assert.deepEqual(await call('input-effect', { ...editableTicket, text: 'Different text' }), { effective: false });
  assert.equal(await browser.evaluate("document.querySelector('#plain').value"), 'Gecko fixture text');

  const check = await prepare('Mark fixture', 'check', { checked: true });
  const checkTicket = { ticket: check.ticket };
  await tap(await call('input-validate', checkTicket));
  assert.deepEqual(await call('input-effect', checkTicket), { effective: true });
  assert.equal(await browser.evaluate("document.querySelector('#check').checked"), true);

  const { node, snapshot } = await awaitRef('Section');
  assert.deepEqual(node.options.map(option => option.name), ['Red', 'Green']);
  const green = node.options.find(option => option.name === 'Green');
  const select = await call('input-prepare', { action: 'select', snapshot, ref: node.ref, option: green.ref });
  assert.equal(select.choice, 'Green');
  assert.equal(select.eligible, true);
  await browser.evaluate("document.querySelector('#choice').options[2].value = 'replacement'");
  assert.equal(await call('input-validate', { ticket: select.ticket }), null);
  const replacement = await call('input-prepare', { action: 'select', snapshot, ref: node.ref, option: green.ref });
  await browser.evaluate("document.querySelector('#choice').disabled = true");
  assert.equal(await call('input-validate', { ticket: replacement.ticket }), null);

  const edition = await awaitRef('Edition');
  const [print, digital] = edition.node.options;
  assert.equal(print.name, digital.name);
  const duplicate = await call('input-prepare', {
    action: 'select', snapshot: edition.snapshot, ref: edition.node.ref, option: digital.ref,
  });
  assert.equal(duplicate.eligible, true);
  assert.equal(duplicate.choiceId, '2');
  assert.equal(duplicate.already, false);

  const download = await prepare('Download fixture', 'download');
  assert.equal(download.eligible, true);
  assert.match(download.destination, /\/bf2-download\.txt$/);
  const element = await awaitRef('Activate result');
  const readTarget = await call('input-locate', { ref: element.node.ref, describe: true });
  assert.equal(readTarget.name, 'Activate result');
  assert.equal(readTarget.snapshot, element.snapshot);
});

test('a live input fence stops a replaced hit before page capture listeners or controls', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>button { position:fixed;left:40px;top:40px;width:160px;height:42px }</style>
      <button id="intended">Verified control</button><button id="stray" hidden>Different control</button>
      <script>
        window.strayEvents = [];
        for (const type of ['pointerdown','pointerup','mousedown','mouseup','click']) {
          window.addEventListener(type, e => { if (e.target.id === 'stray') strayEvents.push(type); }, true);
        }
      </script>`,
  }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const target = map.elements.find(entry => entry.name === 'Verified control');
  const call = (name, args) => browser.evaluate(`lemmaPageInput.handle(${JSON.stringify(name)}, ${JSON.stringify(args)})`, true);
  const prepare = () => call('input-prepare', { action: 'click', ref: target.ref, snapshot: map.id });
  const ticket = { ticket: (await prepare()).ticket };
  const valid = await call('input-validate', ticket);
  const [left, top, right, bottom] = valid.rect;
  const x = (left + right) / 2, y = (top + bottom) / 2;
  await browser.evaluate("document.querySelector('#intended').style.left = '240px'; document.querySelector('#stray').hidden = false;");
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', button: 'left', x, y, clickCount: 1 });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', button: 'left', x, y, clickCount: 1 });
  assert.deepEqual(await browser.evaluate('strayEvents'), []);
  assert.equal(await call('input-hit', ticket), null);
  assert.deepEqual(await call('input-effect', ticket), { effective: false });
});

test('the input fence covers a sibling frame loaded after validation and permits a verified frame target', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><button style="position:fixed;left:40px;top:40px;width:160px;height:42px">Verified control</button>`,
    '/frame': `<!doctype html><button style="width:100%;height:80px">Frame control</button>
      <script>
        window.trustedEvents = [];
        for (const type of ['pointerdown','mousedown','click']) {
          window.addEventListener(type, e => { if (e.isTrusted) trustedEvents.push(type); }, true);
        }
      </script>`,
  }, scripts);
  await browser.load('/');
  const call = (name, args) => browser.evaluate(`lemmaPageInput.handle(${JSON.stringify(name)}, ${JSON.stringify(args)})`, true);
  async function validate(name) {
    const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
    const target = map.elements.find(entry => entry.name === name);
    const { ticket } = await call('input-prepare', { action: 'click', ref: target.ref, snapshot: map.id });
    return { ticket, proof: await call('input-validate', { ticket }) };
  }
  async function tap({ rect: [left, top, right, bottom] }) {
    const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
    await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
    await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  }
  const top = await validate('Verified control');
  await browser.evaluate(`new Promise(resolve => {
    const frame = document.createElement('iframe');
    frame.src = '/frame';
    frame.style.cssText = 'position:fixed;left:36px;top:30px;width:175px;height:110px;z-index:1;border:0';
    frame.onload = resolve;
    document.body.append(frame);
  })`);
  await tap(top.proof);
  const frameEvents = () => browser.evaluate("document.querySelector('iframe').contentWindow.trustedEvents");
  assert.deepEqual(await frameEvents(), []);
  assert.equal(await browser.evaluate("document.querySelector('iframe').inert"), false);
  const framed = await validate('Frame control');
  await tap(framed.proof);
  assert.deepEqual(await frameEvents(), ['pointerdown', 'mousedown', 'click']);
  assert.deepEqual(await call('input-effect', { ticket: framed.ticket }), { effective: true });
});

test('a sandboxed frame cannot take trusted input from an armed element and regains owner input after clear', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><button style="position:fixed;left:40px;top:40px;width:160px;height:42px">Verified control</button>
      <script>
        window.embeddedEvents = [];
        window.addEventListener('message', event => {
          if (event.source === document.querySelector('iframe')?.contentWindow) embeddedEvents.push(event.data);
        });
      </script>`,
    '/opaque': `<!doctype html><button style="width:100%;height:80px">Opaque control</button>
      <script>
        for (const type of ['pointerdown','mousedown','click']) {
          window.addEventListener(type, event => { if (event.isTrusted) parent.postMessage(type, '*'); }, true);
        }
      </script>`,
  }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const target = map.elements.find(entry => entry.name === 'Verified control');
  const call = (name, args) => browser.evaluate(`lemmaPageInput.handle(${JSON.stringify(name)}, ${JSON.stringify(args)})`, true);
  const { ticket } = await call('input-prepare', { action: 'click', ref: target.ref, snapshot: map.id });
  const proof = await call('input-validate', { ticket });
  const [left, top, right, bottom] = proof.rect;
  const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
  await browser.evaluate(`new Promise(resolve => {
    document.querySelector('button').style.left = '300px';
    const frame = document.createElement('iframe');
    frame.src = '/opaque';
    frame.sandbox.add('allow-scripts');
    frame.style.cssText = 'position:fixed;left:36px;top:30px;width:175px;height:110px;z-index:1;border:0';
    frame.onload = resolve;
    document.body.append(frame);
  })`);
  assert.equal(await browser.evaluate("document.querySelector('iframe').inert"), true);
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  assert.deepEqual(await browser.evaluate('embeddedEvents'), []);
  assert.equal(await call('input-hit', { ticket }), null);
  await call('input-clear', { ticket });
  assert.equal(await browser.evaluate("document.querySelector('iframe').inert"), false);
  await browser.evaluate('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))');
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  const ownerEvents = await browser.evaluate('new Promise(resolve => setTimeout(() => resolve(embeddedEvents), 50))');
  assert.deepEqual(ownerEvents, ['pointerdown', 'mousedown', 'click']);
});

test('approval proofs show actual hidden payload controls and revoke on a hidden nonce change', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><form action="/submit" method="post">
      <input type="hidden" name="quantity" value="2">
      <input type="hidden" name="action" value="catalogue">
      <input type="hidden" name="method" value="standard">
      <input type="hidden" name="elements" value="selected">
      <input type="hidden" name="ownerDocument" value="synthetic">
      <input type="hidden" name="nonce" value="FixtureNonce">
      <button name="intent" value="add">Review item</button>
    </form><a href="/submit">Ordinary link</a>`,
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope: 'viewport'})", true);
  const button = page.elements.find(entry => entry.name === 'Review item');
  const link = page.elements.find(entry => entry.name === 'Ordinary link');
  assert.match(button.form.action, /\/submit$/);
  assert.equal(button.form.method, 'post');
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)},${JSON.stringify(options)})`, true,
  );
  const options = { snapshot: page.id, ref: button.ref, action: 'click' };
  const prepared = await call('input-prepare', options);
  assert.equal(prepared.eligible, true);
  assert.match(prepared.form.uri, /\/submit$/);
  assert.equal(prepared.form.method, 'post');
  assert.deepEqual(prepared.form.fields, [
    { name: 'quantity', value: '2', masked: false },
    { name: 'action', value: 'catalogue', masked: false },
    { name: 'method', value: 'standard', masked: false },
    { name: 'elements', value: 'selected', masked: false },
    { name: 'ownerDocument', value: 'synthetic', masked: false },
    { name: 'nonce', value: '••••', masked: true },
    { name: 'intent', value: 'add', masked: false },
  ]);
  assert.equal(JSON.stringify(prepared).includes('FixtureNonce'), false);
  await browser.evaluate("document.querySelector('[name=nonce]').value = 'DifferentNonce'");
  assert.equal(await call('input-validate', { ticket: prepared.ticket }), null);
  const current = await call('input-prepare', options);
  await browser.evaluate("document.querySelector('[name=quantity]').value = '5'");
  assert.equal(await call('input-validate', { ticket: current.ticket }), null);
  const arbitrary = await call('input-prepare', { snapshot: page.id, ref: link.ref, action: 'download' });
  assert.equal(arbitrary.eligible, false);
});

test('the held request sees fields added by the browser formdata event', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html>
      <form action="/submitted"><input name="query" value="fiction"><button>Search catalogue</button></form>
      <script>document.querySelector('form').addEventListener('formdata', event =>
        event.formData.append('sort', 'price'));</script>`,
    '/submitted': '<!doctype html><title>Received</title>',
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const button = page.elements.find(entry => entry.name === 'Search catalogue');
  const action = { snapshot: page.id, ref: button.ref, action: 'click' };
  const prepared = await browser.evaluate(`lemmaPageInput.handle('input-prepare', ${JSON.stringify(action)})`, true);
  assert.deepEqual(prepared.form.fields.map(({ name, value }) => [name, value]), [['query', 'fiction']]);
  const proof = await browser.evaluate(`lemmaPageInput.handle('input-validate', {ticket:${prepared.ticket}})`, true);
  const [left, top, right, bottom] = proof.rect;
  const point = { button: 'left', clickCount: 1, x: (left + right) / 2, y: (top + bottom) / 2 };
  await browser.command('Fetch.enable', { patterns: [{ urlPattern: '*/submitted*' }] });
  const intercepted = browser.event('Fetch.requestPaused');
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
  const released = browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  const { requestId, request } = await intercepted;
  assert.equal(request.method, 'GET');
  assert.deepEqual([...new URL(request.url).searchParams], [['query', 'fiction'], ['sort', 'price']]);
  assert.ok(!browser.requests.some(path => path.startsWith('/submitted')));
  const didLoad = browser.event('Page.loadEventFired');
  await browser.command('Fetch.continueRequest', { requestId });
  await Promise.all([didLoad, released]);
  assert.deepEqual(browser.requests.filter(path => path.startsWith('/submitted')), ['/submitted?query=fiction&sort=price']);
});

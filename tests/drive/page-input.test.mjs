// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { randomUUID, webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  // The CDP fixture does not have Gecko's add-on DOM accessor.
  `Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', { get() { return this.shadowRoot; } });`,
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js', 'page-input.js'].map(
    file => readFile(new URL(file, root), 'utf8'),
  )),
];
const html = await readFile(new URL('../../testing/fixtures/bf2-input.html', import.meta.url), 'utf8');

async function nativeEditorActor(extension) {
  const source = await readFile(new URL('native-editor-child.sys.mjs', root), 'utf8');
  return runInNewContext(source.replace('export class ', 'class ') + '\nLemmaNativeEditorChild;', {
    JSWindowActorChild: class {},
    ChromeUtils: { importESModule: () => ({ ExtensionProcessScript: { getExtensionChild: () => extension } }) },
    Cu: {
      waiveXrays: value => value, unwaiveXrays: value => value,
      exportFunction: (fn, target, { defineAs } = {}) => {
        if (defineAs) Object.defineProperty(target, defineAs, { value: fn });
        return fn;
      },
    },
  });
}

test('a Companion shield seals only after its document paint is acknowledged and rejects a subsequent transaction', async () => {
  let notifyPaint, shield, removed = false;
  const view = { width: 100, height: 100, pageLeft: 0, pageTop: 0 };
  const utils = { lastTransactionId: 20, paintCount: 3, isMozAfterPaintPending: false };
  const window = { visualViewport: view, windowUtils: utils, windowRoot: {
    addEventListener(type, listener) { assert.equal(type, 'MozAfterPaint'); notifyPaint = listener; },
    removeEventListener() {},
  } };
  window.top = window;
  window.document = { defaultView: window,
    insertAnonymousContent: () => ({ root: { appendChild(element) { shield = element; } } }),
    removeAnonymousContent() { removed = true; },
    createElementNS: (namespace, tag) => ({ namespace, tag, style: {}, setAttribute() {}, children: [],
      appendChild(child) { this.children.push(child); } }),
  };
  const sandbox = {};
  const Actor = await nativeEditorActor({ getContext: () => ({ sandbox }) });
  const actor = new Actor();
  actor.contentWindow = window;
  assert.equal(actor.receiveMessage({ name: 'Bind', data: 'page-map@lemma.invalid' }), true);
  const regions = [[12, 18, 46, 32, '#000000'], [2, 2, 10, 10, '#234567'], [90, 2, 98, 10, '#456789'],
    [2, 90, 10, 98, '#765432'], [90, 90, 98, 98, '#987654']];
  const cover = sandbox.lemmaNativeCompanionCover(JSON.stringify({ ...view, regions }));
  assert.equal(shield.tag, 'div');
  assert.equal(shield.namespace, 'http://www.w3.org/1999/xhtml');
  assert.equal(shield.children.length, regions.length);
  for (const [index, box] of shield.children.entries()) {
    const [left, top, right, bottom, color] = regions[index];
    assert.equal(box.tag, 'div');
    for (const [prop, value] of Object.entries({ left, top, width: right - left, height: bottom - top })) {
      assert.ok(box.style.cssText.includes(`${prop}:${value}px!important`));
    }
    assert.ok(box.style.cssText.includes(`background-color:${color}!important`));
  }
  assert.equal(cover('seal'), 'pending');
  utils.lastTransactionId++;
  utils.paintCount++;
  notifyPaint({ target: {}, isTrusted: true, transactionId: 21 });
  notifyPaint({ target: window, isTrusted: false, transactionId: 21 });
  assert.equal(cover('seal'), 'pending');
  utils.isMozAfterPaintPending = true;
  notifyPaint({ target: window, isTrusted: true, transactionId: 21 });
  assert.equal(cover('seal'), 'pending');
  utils.isMozAfterPaintPending = false;
  assert.equal(cover('seal'), true);
  assert.equal(cover('verify'), true);
  utils.lastTransactionId++;
  assert.equal(cover('verify'), false);
  assert.deepEqual(JSON.parse(cover('counters')), [20, 3, 21, 4, 1, 22, 4, 21, 1, 0]);
  utils.paintCount++;
  notifyPaint({ target: window, isTrusted: true, transactionId: 22, clientRects: [{}] });
  assert.equal(cover('verify'), false);
  assert.deepEqual(JSON.parse(cover('counters')), [20, 3, 21, 4, 1, 22, 5, 22, 2, 1]);
  assert.equal(cover('release'), true);
  assert.equal(removed, true);
});

test('a tab input lease locks the live frame set and keeps new documents locked until release', async () => {
  let register, check;
  const browser = { runtime: {
    onConnect: { addListener: listener => { register = listener; } },
    onMessage: { addListener: listener => { check = listener; } },
  } };
  const registry = await readFile(new URL('input-boundary-registry.js', root), 'utf8');
  runInNewContext(registry, { browser, setTimeout, clearTimeout });
  function connect(tab, frameId, relay = true) {
    let disconnect, receive;
    const status = [];
    register({ name: 'lemma-input-boundary', sender: { tab: { id: tab }, frameId },
      postMessage: message => status.push(message.blocked),
      onMessage: { addListener: listener => { receive = listener; } },
      onDisconnect: { addListener: listener => { disconnect = listener; } } });
    receive({ type: 'ready', relay });
    return { disconnect, status, acknowledge: token => receive({ type: 'locked', token }) };
  }
  const fence = (tab, frames, token, frameId = 0) => check(
    { type: 'lemma-input-fence', frames, token }, { tab: { id: tab }, frameId },
  );
  const first = connect(7, 9);
  const target = connect(7, 13);
  const elsewhere = connect(8, 15);
  assert.equal(await fence(7, [9, 15], 'external'), false);
  assert.equal(await fence(7, [9], 'child', 13), false);
  const armed = fence(7, [9, 13], 'owned');
  assert.deepEqual(first.status, [false, true]);
  assert.deepEqual(target.status, [false, false]);
  assert.deepEqual(elsewhere.status, [false]);
  const newDocument = connect(7, 17, false);
  assert.deepEqual(newDocument.status, [true]);
  first.acknowledge('owned');
  target.acknowledge('owned');
  assert.equal(await armed, true);
  const replacement = connect(7, 13);
  target.disconnect();
  assert.deepEqual(replacement.status, [true]);
  assert.equal(await check({ type: 'lemma-input-release', token: 'owned' }, { tab: { id: 7 }, frameId: 0 }), true);
  assert.deepEqual(newDocument.status, [true, false]);
  assert.deepEqual(replacement.status, [true, false]);
});

test('the privileged WindowRoot denies releases after capture loss until its lease is cleared', async () => {
  class Event {
    constructor(type) { this.type = type; }
    preventDefault() { this.defaultPrevented = true; }
    stopImmediatePropagation() { this.stopped = true; }
  }
  function surface() {
    const listeners = [];
    const root = {
      addEventListener(type, fn, options, untrusted = false) {
        assert.equal(options.capture, true);
        assert.equal(options.mozSystemGroup, undefined);
        listeners.push({ type, fn, untrusted });
      },
      removeEventListener(type, fn) {
        const index = listeners.findIndex(item => item.type === type && item.fn === fn);
        if (index >= 0) listeners.splice(index, 1);
      },
      dispatch(event, target) {
        event.originalTarget = target;
        for (const item of [...listeners]) {
          if (item.type === event.type && (event.isTrusted || item.untrusted)) item.fn(event);
          if (event.stopped) break;
        }
        return event;
      },
    };
    const window = { Event, windowRoot: root };
    const doc = { defaultView: window };
    const surface = { captured: true, reachesRoot: true, win: window, doc };
    window.document = doc;
    window.sandbox = { lemmaAttestInputCapture: (_target, stamp, windowOnly) => {
      assert.equal(windowOnly, true);
      return surface.captured ? stamp : null;
    } };
    surface.node = {
      ownerDocument: doc,
      getRootNode: () => doc,
      dispatchEvent: event => { if (surface.reachesRoot) root.dispatch(event, surface.node); },
    };
    surface.send = (type, isTrusted = true) => root.dispatch(Object.assign(new Event(type), { isTrusted }), surface.node);
    return surface;
  }
  const main = surface();
  main.win.top = main.win;
  const frame = surface();
  main.node.contentDocument = frame.doc;
  const extension = { getContext: window => ({ sandbox: window.sandbox }) };
  const Actor = await nativeEditorActor(extension);
  const actor = new Actor();
  actor.contentWindow = main.win;
  assert.equal(actor.receiveMessage({ name: 'Bind', data: 'page-map@lemma.invalid' }), true);
  const arm = main.win.sandbox.lemmaNativeInputFence;
  let live = true;
  let rejected = 0;
  const install = () => arm([main.node, frame.node], [main.doc, frame.doc],
    () => live, () => { rejected++; });
  frame.reachesRoot = false;
  assert.equal(install(), null);
  frame.reachesRoot = true;
  const release = install();
  assert.equal(typeof release, 'function');
  assert.equal(frame.send('pointerdown').stopped, undefined);
  assert.equal(frame.send('pointerup').stopped, undefined);
  assert.equal(main.send('pointerup').stopped, true);

  // The frame keeps the original document and target. Its Window capture has
  // been removed, as when document.open() puts that same node back in its tree.
  frame.captured = false;
  assert.equal(frame.send('touchend', false).stopped, undefined);
  assert.equal(frame.send('touchend').defaultPrevented, true);
  assert.equal(frame.send('click').stopped, true);
  assert.equal(rejected, 3);
  release();
  assert.equal(frame.send('click').stopped, undefined);
  frame.captured = true;
  const clear = install();
  assert.equal(typeof clear, 'function');
  live = false;
  assert.equal(frame.send('pointerup').defaultPrevented, true);
  assert.equal(frame.send('mouseup').stopped, true);
  actor.didDestroy();
  assert.equal(frame.send('click').stopped, undefined);
  assert.equal(main.send('click').stopped, undefined);
});

test('the privileged actor reads the native worker controller only for the current top document', async () => {
  const scriptURL = 'https://fixture.test/worker.js';
  const worker = { scriptURL };
  const document = {};
  const sandbox = { navigator: {} };
  const native = {
    document, sandbox, navigator: { serviceWorker: { controller: worker } },
    wrappedJSObject: { navigator: { serviceWorker: { controller: { scriptURL: 'https://fixture.test/other.js' } } } },
  };
  document.defaultView = native;
  native.top = native;
  const extension = { getContext: window => ({ sandbox: window.sandbox }) };
  const Actor = await nativeEditorActor(extension);
  const actor = new Actor();
  const bind = { name: 'Bind', data: 'page-map@lemma.invalid' };
  actor.contentWindow = native;
  assert.equal(actor.receiveMessage(bind), true);
  assert.equal(sandbox.navigator.serviceWorker, undefined);
  const controller = sandbox.lemmaNativeWorkerController;
  assert.equal(controller(), scriptURL);
  assert.equal(actor.receiveMessage(bind), true);
  assert.equal(sandbox.lemmaNativeWorkerController, controller);

  native.navigator.serviceWorker.controller = null;
  assert.equal(controller(), null);
  native.navigator.serviceWorker.controller = worker;
  const child = { ...native, sandbox: {}, top: native };
  native.top = child;
  assert.equal(controller(), null);
  native.top = native;
  actor.contentWindow = child;
  assert.equal(controller(), null);
  assert.equal(actor.receiveMessage(bind), false);
  assert.equal(child.sandbox.lemmaNativeWorkerController, undefined);
  actor.contentWindow = native;
  native.document = {};
  assert.equal(controller(), null);
  native.document = document;
  native.sandbox = { lemmaNativeEditor() {}, lemmaNativeInputFence() {} };
  assert.equal(actor.receiveMessage(bind), false);
});

test('clearing an expired held-input ticket removes its fence and preserves a newer ticket', () => {
  const location = new URL('https://fixture.test/');
  const root = { prepend(element) { element.isConnected = true; element.parentNode = this; } };
  const doc = {
    location, documentElement: root, addEventListener() {}, querySelectorAll: () => [],
    defaultView: { customElements: { define() {} }, HTMLElement: class {} },
    createElement: () => ({ style: { setProperty() {} }, remove() { this.isConnected = false; } }),
    lemmaInputBoundary: { captures: () => true, arm: () => () => {} },
  };
  const node = {
    localName: 'button', baseURI: location.href, matches: () => false, getAttribute: () => null,
    getRootNode: () => doc,
  };
  doc.elementFromPoint = () => node;
  const item = { node, frames: [] };
  const timers = new Set();
  const leases = new Set();
  const input = runInNewContext(scripts.at(-1) + '\nlemmaPageInput;', {
    document: doc, location, AbortController, crypto: webcrypto, exportFunction() {},
    Node: { ELEMENT_NODE: 1 },
    MutationObserver: class { observe() {} disconnect() {} },
    setTimeout(callback) { timers.add(callback); return callback; },
    clearTimeout(callback) { timers.delete(callback); },
    lemmaPageMap: {
      currentTarget: () => item, viewport: () => ({ left: 0, top: 0 }), viewportRect: () => [10, 10, 40, 40],
      roleOf: () => 'button', redactionSecrets: () => [], unprovedNames: () => [], liveNames: () => () => 'Update cart',
    },
    pagePrivacy: { ownerDocument: () => doc, sensitive: () => false, safeUrl: address => address },
    lemmaNativeInputFence(_route, _documents, usable) {
      leases.add(usable);
      return () => leases.delete(usable);
    },
  });
  const prepare = () => {
    const { ticket } = input.handle('input-prepare', { action: 'click', ref: 'b', snapshot: 'page' });
    assert.ok(input.handle('input-validate', { ticket, requestClick: true }));
    assert.equal(input.handle('input-hit', { ticket }).durableCapture, true);
    assert.equal(leases.size, 1);
    return ticket;
  };
  const held = prepare();
  const [deadline] = timers;
  const [heldFence] = leases;
  assert.equal(heldFence('pointerdown'), true);
  deadline();
  assert.equal(heldFence('pointerdown'), false);
  assert.equal(leases.size, 1);
  input.handle('input-clear', { ticket: held });
  assert.equal(leases.size, 0);

  const superseded = prepare();
  const current = prepare();
  const [currentFence] = leases;
  input.handle('input-clear', { ticket: superseded });
  assert.deepEqual([...leases], [currentFence]);
  assert.equal(currentFence('pointerdown'), true);
  input.handle('input-clear', { ticket: current });
  assert.equal(leases.size, 0);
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

  const sensitive = await prepare('Sensitive field', 'type', { text: 'Public catalogue search' });
  assert.equal(sensitive.sensitive, true);
  assert.equal(sensitive.eligible, false);
  assert.equal(await call('input-validate', { ticket: sensitive.ticket }), null);
  assert.equal(JSON.stringify(sensitive).includes('OnlyFixtureKnows'), false);
  const privateText = await prepare('Shelf', 'type', { text: 'Search for OnlyFixtureKnows' });
  assert.equal(privateText.sensitive, true);
  assert.equal(privateText.eligible, false);
  assert.equal(await call('input-validate', { ticket: privateText.ticket }), null);
  assert.doesNotMatch(JSON.stringify(privateText), /OnlyFixtureKnows/);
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

  const type = await prepare('Shelf', 'type', { text: 'Science' });
  const typeTicket = { ticket: type.ticket };
  const typeProof = await call('input-validate', typeTicket);
  assert.equal(await call('input-editor', typeTicket), null);
  await tap(typeProof);
  assert.equal(await call('input-editor', typeTicket), null);
  await new Promise(resolve => setTimeout(resolve, 425));
  assert.deepEqual(await call('input-editor', typeTicket), { focused: true });
  await browser.evaluate("document.querySelector('#plain').setAttribute('autocomplete','current-password')");
  assert.equal(await call('input-editor', typeTicket), null);
  assert.equal(await call('input-commit', { ...typeTicket, text: 'Science' }), 'sensitive');
  assert.equal(await browser.evaluate("document.querySelector('#plain').value"), '');
  assert.deepEqual(await browser.evaluate('editorEvents', true), [
    { event: 'editor-invalidated', ticket: type.ticket },
  ]);
  await browser.evaluate("document.querySelector('#plain').removeAttribute('autocomplete')");
  assert.equal(await call('input-editor', typeTicket), null);

  const editable = await prepare('Shelf', 'type', { text: 'Gecko fixture text' });
  const editableTicket = { ticket: editable.ticket };
  await tap(await call('input-validate', editableTicket));
  await new Promise(resolve => setTimeout(resolve, 425));
  assert.deepEqual(await call('input-editor', editableTicket), { focused: true });
  const nonce = randomUUID();
  const edit = { ...editableTicket, nonce, text: 'Gecko fixture text' };
  assert.equal(await call('input-prove', { ...editableTicket, nonce }), 'sensitive');
  assert.equal(await call('input-commit', edit), 'sensitive');
  assert.equal(await call('input-commit', edit), false);
  assert.equal(await call('input-validate', editableTicket), null);
  assert.deepEqual(await call('input-effect', edit), { effective: false });
  assert.deepEqual(await browser.evaluate("[document.querySelector('#plain').value, state.input]"), ['', 0]);

  const switched = await prepare('Switch focused editor', 'type', { text: 'Library' });
  const switchedTicket = { ticket: switched.ticket };
  await tap(await call('input-validate', switchedTicket));
  await new Promise(resolve => setTimeout(resolve, 425));
  assert.deepEqual(await call('input-editor', switchedTicket), { focused: true });
  await browser.evaluate("document.querySelector('#next-editor').hidden = false; document.querySelector('#next-editor').focus()");
  assert.equal(await call('input-commit', { ...switchedTicket, text: 'Library' }), 'sensitive');
  assert.equal(await browser.evaluate("document.activeElement.id"), 'next-editor');
  assert.equal(await browser.evaluate("document.querySelector('#next-editor').value"), '');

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

test('an approval caption needs a live privacy proof even when its bounds stay fixed', { timeout: 30_000 }, async t => {
  const caption = 'Review fixture catalogue';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><button id="target" aria-label="${caption}">${caption}</button>
      <input id="credential" type="password" hidden><script>
        window.valueEvents = [];
        for (const type of ['input', 'change']) document.addEventListener(type, () => valueEvents.push(type));
      </script>`,
  }, scripts);
  await browser.load('/');
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true,
  );
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const target = page.elements.find(element => element.name === caption);
  assert.ok(target);
  const ref = { snapshot: page.id, ref: target.ref };
  const prep = await call('input-prepare', { action: 'click', ...ref });
  assert.ok(prep?.eligible);
  const ticket = { ticket: prep.ticket };
  const geometry = await call('input-locate', ref);
  assert.ok(geometry?.rect);
  const describe = () => call('input-locate', { ...ref, describe: true });
  const description = { ...geometry, role: 'button', name: caption, snapshot: page.id };
  assert.deepEqual(await describe(), description);
  assert.equal(await call('input-screen', ticket), true);
  assert.equal(await call('input-screen', { ticket: prep.ticket + 1 }), false);

  await browser.evaluate(`document.querySelector('#credential').value = ${JSON.stringify(caption)}`);
  assert.deepEqual(await browser.evaluate('window.valueEvents'), []);
  assert.equal(await browser.evaluate("document.querySelector('#target').textContent"), caption);
  assert.deepEqual(await call('input-locate', ref), geometry);
  assert.equal(await call('input-screen', ticket), false);
  assert.deepEqual(await describe(), { ...description, name: '••••' });

  await browser.evaluate("const target = document.querySelector('#target'); target.replaceWith(target.cloneNode(true));");
  assert.equal(await call('input-locate', ref), null);
  assert.equal(await describe(), null);
  assert.equal(await call('input-screen', ticket), false);
});

test('a trusted native select keeps its private choice proof through picker-covered release', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': '<!doctype html><label>Section <select><option>Red</option><option>Green</option></select></label>',
  }, scripts);
  await browser.load('/');
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true,
  );
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const select = page.elements.find(entry => entry.role === 'combobox');
  assert.ok(select);
  const green = select.options.find(option => option.name === 'Green');
  const prepared = await call('input-prepare', { action: 'select', snapshot: page.id, ref: select.ref, option: green.ref });
  const ticket = { ticket: prepared.ticket };
  const valid = await call('input-validate', ticket);
  assert.ok(await call('input-hit', ticket));
  const [left, top, right, bottom] = valid.rect;
  const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  assert.equal(await browser.evaluate("document.querySelector('select').matches(':open')"), true);
  assert.deepEqual(await call('input-confirm-choice', ticket), { choiceId: prepared.choiceId });
  await browser.evaluate("document.querySelector('select').options[1].value = 'different'");
  assert.equal(await call('input-confirm-choice', ticket), null);
  await browser.command('Input.dispatchKeyEvent', { type: 'keyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
  await browser.command('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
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

test('post-press metadata changes are denied in release capture with unchanged hit geometry', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>button { position:fixed;left:40px;top:40px;width:180px;height:42px }</style>
      <form action="/initial" method="post"><input name="item" value="one"><button id="target">Read details</button></form>
      <script>
        window.events = [];
        const button = document.querySelector('#target');
        button.addEventListener('pointerdown', event => {
          if (!event.isTrusted) return;
          events.push('down');
          if (location.search === '?case=name') button.textContent = 'Confirm order';
          else if (location.search === '?case=field') button.form.elements.namedItem('item').value = 'different';
          else button.form.action = '/changed';
        });
        for (const type of ['pointerup', 'mouseup', 'click', 'submit']) window.addEventListener(type, event => {
          if (event.isTrusted) events.push(type);
          event.preventDefault();
        }, true);
      </script>`,
  }, scripts);
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true,
  );
  for (const mutation of ['action', 'name', 'field']) {
    await browser.load('/?case=' + mutation);
    const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
    const target = page.elements.find(entry => entry.name === 'Read details' && entry.role === 'button');
    assert.ok(target);
    const prep = await call('input-prepare', { action: 'click', ref: target.ref, snapshot: page.id });
    const ticket = { ticket: prep.ticket };
    const valid = await call('input-validate', ticket);
    assert.ok(await call('input-hit', ticket));
    const [left, top, right, bottom] = valid.rect;
    const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
    await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
    assert.deepEqual(await browser.evaluate('events'), ['down'], mutation);
    await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
    assert.deepEqual(await browser.evaluate('events'), ['down'], mutation);
    assert.deepEqual(await call('input-effect', ticket), { effective: false });
  }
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

test('a new embedded document waits for its isolated input status before receiving a trusted tap', { timeout: 30_000 }, async t => {
  const runtime = `if (window !== window.top) {
    globalThis.browser = { runtime: { connect: () => ({
      onMessage: { addListener(listener) {
        window.addEventListener('message', event => {
          if (event.source === parent && event.data === 'fixture-unlocked') listener({blocked:false});
        });
      } }, onDisconnect: { addListener() {} }, postMessage() {}, disconnect() {},
    }) } };
  }`;
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><div id="panel"></div><script>
      window.observed = [];
      window.addEventListener('message', e => { if (e.source === window.embedded) observed.push(e.data); });
    </script>`,
    '/embedded': `<!doctype html><button style="width:180px;height:72px">Embedded fixture</button>
      <script>addEventListener('pointerdown', e => { if (e.isTrusted) parent.postMessage('pressed','*'); }, true);</script>`,
  }, [runtime, ...scripts]);
  await browser.load('/');
  await browser.evaluate(`new Promise(resolve => {
    const root = document.querySelector('#panel').attachShadow({mode:'closed'});
    const frame = document.createElement('iframe');
    frame.src = '/embedded';
    frame.sandbox.add('allow-scripts');
    frame.onload = resolve;
    root.append(frame);
    window.embedded = frame.contentWindow;
  })`);
  async function tap() {
    for (const type of ['mousePressed', 'mouseReleased']) {
      await browser.command('Input.dispatchMouseEvent', { type, button: 'left', x: 80, y: 43, clickCount: 1 });
    }
    return browser.evaluate('new Promise(resolve => setTimeout(() => resolve(observed), 50))');
  }
  assert.deepEqual(await tap(), []);
  await browser.evaluate("embedded.postMessage('fixture-unlocked', '*')");
  assert.deepEqual(await tap(), ['pressed']);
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

test('form preparation masks an entire card-pattern field and hands it to the owner', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><form action="/submit">
      <input type="hidden" name="shelf-123456" value="fiction">
      <input type="hidden" name="fixture[0000-0000-0000-0000]" value="paper">
      <input type="hidden" name="reference" value="0000 0000 0000 0000">
      <button>Review catalogue</button></form>`,
  }, scripts);
  await browser.load('/');
  const map = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const options = { action: 'click', snapshot: map.id, ref: map.elements.find(x => x.name === 'Review catalogue').ref };
  const proof = await browser.evaluate(`lemmaPageInput.handle('input-prepare', ${JSON.stringify(options)})`, true);
  assert.equal(proof.eligible, false);
  assert.equal(proof.sensitive, true);
  assert.deepEqual(proof.form.fields, [
    { name: 'shelf-123456', value: 'fiction', masked: false },
    { name: '••••', value: '••••', masked: true },
    { name: 'reference', value: '••••', masked: true },
  ]);
});

test('overlapping exact credentials are masked in map titles and attribute names', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><title>Catalogue OrchidGlassCanary</title>
      <input type="password" value="OrchidGlass" hidden>
      <input type="password" value="GlassCanary" hidden>
      <button aria-label="Open OrchidGlassCanary">Open details</button>
      <button aria-label="Browse shelves">Browse shelves</button>`,
  }, scripts);
  await browser.load('/');
  for (const scope of ['page', 'viewport']) {
    const map = await browser.evaluate(`lemmaPageMap.read({scope:'${scope}'})`, true);
    assert.equal(map.title, 'Catalogue ••••');
    assert.deepEqual(map.elements.filter(entry => entry.role === 'button').map(entry => entry.name).sort(),
      ['Browse shelves', 'Open ••••']);
  }
});

test('IDNA hostnames stay out of displayed URLs and approval addresses', { timeout: 30_000 }, async t => {
  const unicode = 'https://shelf.café.fixture.test/catalogue';
  const idn = new URL(unicode).href;
  const publicUrl = 'https://public.fixture.test/catalogue';
  const page = `<!doctype html><link rel="icon" href="data:,"><title>Fixture catalogue</title>
    <input type="password" value="café" hidden>
    <a href="${unicode}">IDN shelf</a><a href="${publicUrl}">Public shelf</a>`;
  const browser = await fixtureBrowser(t, { '/': page }, scripts);
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true);
  async function verify(sourceVisible) {
    const current = await browser.evaluate('location.href');
    const map = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
    assert.equal(map.url, sourceVisible ? current : null);
    assert.equal(map.originVisible, sourceVisible);
    assert.deepEqual(await call('input-origins', { destination: idn }), { source: sourceVisible, destination: false });
    assert.deepEqual(await call('input-origins', { destination: publicUrl }), { source: sourceVisible, destination: true });
    for (const [name, destination, display] of [['IDN shelf', idn, null], ['Public shelf', publicUrl, publicUrl]]) {
      const link = map.elements.find(entry => entry.role === 'link' && entry.name === name);
      assert.equal(link.href, display);
      const target = await call('input-prepare', { action: 'click', snapshot: map.id, ref: link.ref });
      assert.equal(target.destination, destination);
      assert.equal(target.displayAddress, display);
      assert.equal(target.displaySource, sourceVisible ? new URL('/', current).href : null);
    }
  }
  await browser.load('/');
  await verify(true);

  // Fulfill the synthetic IDN navigation locally, while retaining its real browser origin.
  await browser.command('Fetch.enable', { patterns: [{ urlPattern: idn, resourceType: 'Document' }] });
  const paused = browser.event('Fetch.requestPaused');
  const loaded = browser.event('Page.loadEventFired');
  const navigating = browser.command('Page.navigate', { url: idn });
  const { requestId, request } = await paused;
  assert.equal(request.url, idn);
  await browser.command('Fetch.fulfillRequest', { requestId, responseCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }],
    body: Buffer.from(page).toString('base64') });
  await Promise.all([loaded, navigating]);
  assert.equal(await browser.evaluate('location.href'), idn);
  await verify(false);
});

test('variation selectors cannot expose codes or passwords in maps, typing and form previews', { timeout: 30_000 }, async t => {
  const password = 'For\u{e0100}est-Key';
  const code = '381\u180f642';
  const ordinary = 'forest-key';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><title>Catalogue ${code}</title>
      <input type="password" value="Forest-Key" hidden>
      <input autocomplete="one-time-code" value="381642" hidden>
      <p>Echo ${password}</p><p>Public\u{e01ef} catalogue</p>
      <button aria-label="Details ${code}">Details</button>
      <input aria-label="Shelf search">
      <form action="/submit" method="post">
        <input type="hidden" name="note" value="${password}">
        <input type="hidden" name="${code}" value="catalogue">
        <input type="hidden" name="series" value="${ordinary}">
        <button>Review fields</button>
      </form>`,
  }, scripts);
  await browser.load('/');
  const read = scope => browser.evaluate(`lemmaPageMap.read({scope:'${scope}'})`, true);
  const map = await read('page');
  for (const snapshot of [map, await read('viewport')]) {
    assert.equal(snapshot.title, 'Catalogue ••••');
    assert.doesNotMatch(JSON.stringify(snapshot.elements), /\p{Variation_Selector}|Forest-Key|381642/u);
    assert.ok(snapshot.elements.some(entry => entry.role === 'text' && entry.name === '••••'));
    assert.ok(snapshot.elements.some(entry => entry.role === 'text' && entry.name === 'Public catalogue'));
    assert.ok(snapshot.elements.some(entry => entry.role === 'button' && entry.name === 'Details ••••'));
  }
  const prepare = (name, action, options = {}) => browser.evaluate(`lemmaPageInput.handle('input-prepare',
    ${JSON.stringify({ action, snapshot: map.id, ref: map.elements.find(entry => entry.name === name).ref, ...options })})`, true);
  for (const text of [password, code]) {
    const target = await prepare('Shelf search', 'type', { text });
    assert.equal(target.sensitive, true);
    assert.equal(target.eligible, false);
  }
  assert.equal((await prepare('Shelf search', 'type', { text: ordinary })).eligible, true);
  const form = await prepare('Review fields', 'click');
  assert.equal(form.sensitive, true);
  assert.equal(form.eligible, false);
  assert.deepEqual(form.form.fields, [
    { name: 'note', value: '••••', masked: true },
    { name: '••••', value: '••••', masked: true },
    { name: 'series', value: ordinary, masked: false },
  ]);
});

test('known grouped codes are masked in maps, capture, typing and form previews', { timeout: 30_000 }, async t => {
  const groupedCode = '٣٨١–٦٤٢';
  const mixedCode = '३８१ ‑ ٦४٢';
  const ordinaryNumber = '٣٨١–٦٤٣';
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><title>Catalogue ${groupedCode}</title>
      <input id="code" autocomplete="one-time-code" value="381642" hidden>
      <p id="hint">Catalogue code ${mixedCode}</p><p id="ordinary">Shelf number ${ordinaryNumber}</p>
      <button aria-labelledby="hint">Details</button>
      <input aria-label="Shelf search" autocomplete="section-381-642 off">
      <input aria-label="Public reference" autocomplete="section-381-643 off">
      <form action="/submit" method="post">
        <input type="hidden" name="note" value="${groupedCode}">
        <input type="hidden" name="${mixedCode}" value="catalogue">
        <input type="hidden" name="order" value="${ordinaryNumber}">
        <button>Review fields</button>
      </form>`,
  }, [...scripts, 'globalThis.browser = { dom: { openOrClosedShadowRoot: element => element.shadowRoot } };']);
  await browser.load('/');
  const read = scope => browser.evaluate(`lemmaPageMap.read({scope:${JSON.stringify(scope)}})`, true);
  const map = await read('page');
  for (const snapshot of [map, await read('viewport')]) {
    assert.equal(snapshot.title, 'Catalogue ••••');
    const elements = JSON.stringify(snapshot.elements);
    for (const display of ['381-642', groupedCode, mixedCode]) assert.ok(!elements.includes(display), display);
    assert.ok(snapshot.elements.some(entry => entry.role === 'button' && entry.name === '••••'));
    assert.ok(snapshot.elements.some(entry => entry.role === 'text' && entry.name === `Shelf number ${ordinaryNumber}`));
    assert.equal(snapshot.elements.find(entry => entry.name === 'Shelf search').autocomplete, 'off');
    assert.equal(snapshot.elements.find(entry => entry.name === 'Public reference').autocomplete, 'section-381-643 off');
  }
  const covered = await browser.evaluate(`(() => {
    const plan = lemmaPageMap.screenshotMask();
    if (!plan) return null;
    const covers = id => {
      const range = document.createRange();
      range.selectNodeContents(document.getElementById(id));
      const rect = range.getBoundingClientRect();
      return plan.rectangles.some(([left, top, right, bottom]) =>
        left <= rect.left && top <= rect.top && right >= rect.right && bottom >= rect.bottom);
    };
    return [covers('hint'), covers('ordinary')];
  })()`, true);
  assert.deepEqual(covered, [true, false]);

  const prepare = (name, action, options = {}) => browser.evaluate(`lemmaPageInput.handle('input-prepare',
    ${JSON.stringify({ action, snapshot: map.id, ref: map.elements.find(entry => entry.name === name).ref, ...options })})`, true);
  const privateText = await prepare('Shelf search', 'type', { text: mixedCode });
  assert.equal(privateText.sensitive, true);
  assert.equal(privateText.eligible, false);
  assert.equal((await prepare('Shelf search', 'type', { text: ordinaryNumber })).eligible, true);
  const form = await prepare('Review fields', 'click');
  assert.equal(form.sensitive, true);
  assert.equal(form.eligible, false);
  assert.deepEqual(form.form.fields, [
    { name: 'note', value: '••••', masked: true },
    { name: '••••', value: '••••', masked: true },
    { name: 'order', value: ordinaryNumber, masked: false },
  ]);
});

test('card numbers beside numeric metadata are hidden in maps and captures and refused in typing and form previews', { timeout: 30_000 }, async t => {
  const hyphenated = '0000‑0000‑0000‑0000';
  const mixed = '0000 ‑ 0000 ‑ 0000 ‑ 0000';
  const fullwidth = '００００－００００－００００－００００';
  const compact = '4111111111111111 2026';
  const grouped = '4111 1111 1111 1111 2026';
  const short = '123456789012';
  const long = '12345678901234567890';
  const capture = await readFile(new URL('page-capture.js', root), 'utf8');
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><title>Library ${grouped}</title>
      <p id="hint">Catalogue reference ${fullwidth}</p><button aria-labelledby="hint">Details</button>
      <p id="compact">Card ${compact}</p><p id="grouped">Card ${grouped}</p>
      <p>Item ${short}</p><p id="inventory">Inventory ${long}</p><input aria-label="Shelf search">
      <form action="/submit" method="post">
        <input type="hidden" name="record[${hyphenated}]" value="catalogue">
        <input type="hidden" name="reference" value="${compact}">
        <input type="hidden" name="batch[${grouped}]" value="fixture">
        <input type="hidden" name="item" value="${short}"><button>Review item</button>
      </form>`,
  }, [...scripts, capture]);
  await browser.load('/');
  assert.deepEqual(await browser.evaluate('lemmaPageMap.redactionSecrets(true)', true), []);
  const read = scope => browser.evaluate(`lemmaPageMap.read({scope:${JSON.stringify(scope)}})`, true);
  const map = await read('page');
  for (const snapshot of [map, await read('viewport')]) {
    assert.equal(snapshot.title, 'Library ••••');
    assert.doesNotMatch(snapshot.elements.map(entry => entry.name).join('\n'), /0000‑0000|００００－００００|4111/);
    assert.ok(snapshot.elements.some(entry => entry.role === 'button' && entry.name === '••••'));
    assert.ok(snapshot.elements.some(entry => entry.name === `Item ${short}`));
    assert.ok(snapshot.elements.some(entry => entry.name === `Inventory ${long}`));
  }
  const plan = await browser.evaluate('lemmaPageCapture.begin()', true);
  assert.ok(plan);
  const { data } = await browser.command('Page.captureScreenshot', { format: 'png' });
  const covered = await browser.evaluate(`(async () => {
    const image = new Image();
    image.src = 'data:image/png;base64,${data}';
    await image.decode();
    const context = new OffscreenCanvas(image.width, image.height).getContext('2d');
    context.drawImage(image, 0, 0);
    const { color, view } = ${JSON.stringify(plan)};
    const sx = image.width / view.width, sy = image.height / view.height;
    return ['compact', 'grouped', 'inventory'].map(id => {
      const range = document.createRange();
      range.selectNodeContents(document.getElementById(id));
      const { left, top, right, bottom } = range.getBoundingClientRect();
      const x = Math.ceil((left - view.left) * sx), y = Math.ceil((top - view.top) * sy);
      const width = Math.floor((right - view.left) * sx) - x, height = Math.floor((bottom - view.top) * sy) - y;
      const pixels = context.getImageData(x, y, width, height).data;
      return pixels.every((channel, index) => channel === (index % 4 === 3 ? 255 : color[index % 4]));
    });
  })()`);
  assert.equal(await browser.evaluate(`lemmaPageCapture.end(${JSON.stringify(plan.id)})`, true), true);
  assert.deepEqual(covered, [true, true, false]);

  const prepare = (name, action, options = {}) => browser.evaluate(`lemmaPageInput.handle('input-prepare',
    ${JSON.stringify({ action, snapshot: map.id, ref: map.elements.find(entry => entry.name === name).ref, ...options })})`, true);
  for (const text of [hyphenated, mixed, fullwidth, compact, grouped]) {
    const checkout = await prepare('Shelf search', 'type', { text });
    assert.equal(checkout.sensitive, true);
    assert.equal(checkout.eligible, false);
  }
  for (const text of [short, long]) assert.equal((await prepare('Shelf search', 'type', { text })).eligible, true);
  const form = await prepare('Review item', 'click');
  assert.equal(form.sensitive, true);
  assert.equal(form.eligible, false);
  assert.deepEqual(form.form.fields, [
    { name: '••••', value: '••••', masked: true },
    { name: 'reference', value: '••••', masked: true },
    { name: '••••', value: '••••', masked: true },
    { name: 'item', value: short, masked: false },
  ]);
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

test('point hit describes a shadow control and a same-origin frame without arming a ticket', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><div id="host" style="position:fixed;left:20px;top:20px"></div>
      <iframe src="/point-frame" style="position:fixed;left:20px;top:120px;width:200px;height:80px;border:0"></iframe>
      <label for="secret" style="position:fixed;left:250px;top:20px;width:120px;height:50px">Secret control</label>
      <input id="secret" type="password" value="PointFixtureSecret" hidden>
      <script>
        const shadow = document.querySelector('#host').attachShadow({mode:'open'});
        shadow.innerHTML = '<button style="width:160px;height:60px"><span>Shadow control</span></button>';
      </script>`,
    '/point-frame': '<!doctype html><style>body{margin:0}</style><button style="width:180px;height:60px">Frame control</button>',
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  assert.ok(page);
  const hit = (x, y) => browser.evaluate(
    `lemmaPageInput.handle('input-point-hit', ${JSON.stringify({x, y})})`, true,
  );
  const shadow = await hit(100, 50);
  assert.equal(shadow.resolved, true);
  assert.equal(shadow.role, 'button');
  assert.equal(shadow.name, 'Shadow control');
  assert.equal(shadow.eligible, false);
  assert.equal(shadow.ticket, undefined);
  const framed = await hit(100, 150);
  assert.equal(framed.resolved, true);
  assert.equal(framed.role, 'button');
  assert.equal(framed.name, 'Frame control');
  assert.equal(framed.frameOrigin, await browser.evaluate('location.origin'));
  assert.equal(framed.eligible, false);
  const secret = await hit(300, 40);
  assert.equal(secret.sensitive, true);
  assert.equal(secret.eligible, false);
  assert.doesNotMatch(JSON.stringify(secret), /PointFixtureSecret/);
  assert.equal(await hit(-1, 50), null);
});

test('point hit with nothing under the point returns no authorized target', () => {
  const input = runInNewContext(scripts.at(-1) + '\nlemmaPageInput;', {
    document: { elementFromPoint: () => null },
    lemmaPageMap: { viewport: () => ({ left: 0, top: 0, width: 100, height: 100 }), redactionSecrets: () => [] },
  });
  const result = input.handle('input-point-hit', { x: 20, y: 20 });
  assert.equal(result.resolved, false);
  assert.equal(result.eligible, false);
  assert.equal(result.ticket, undefined);
});

test('B48 focused read binds only the live public editor and never returns a secret', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><input id="shelf" aria-label="Shelf search">
      <input id="other" aria-label="Other search">
      <input id="secret" type="password" value="PrivateFixtureCanary">`,
  }, scripts);
  await browser.load('/');
  const call = options => browser.evaluate(
    `lemmaPageInput.handle('input-focused', ${JSON.stringify(options)})`, true);
  const map = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  const ref = map.elements.find(entry => entry.name === 'Shelf search').ref;
  const options = { action: 'type', text: 'Books', snapshot: map.id, ref };
  await browser.evaluate("document.querySelector('#shelf').focus()");
  const publicTarget = await call(options);
  assert.equal(publicTarget.eligible, true);
  assert.equal(publicTarget.ref, ref);
  assert.equal(publicTarget.snapshot, map.id);
  assert.equal(publicTarget.plainEditor, true);
  await browser.evaluate("document.querySelector('#other').focus()");
  const different = await call(options);
  assert.equal(different.ref, null);
  assert.equal(different.snapshot, null);
  await browser.evaluate("document.querySelector('#secret').focus()");
  const secret = await call(options);
  assert.deepEqual(secret, { code: 'secure_field', sensitive: true });
  assert.ok(!JSON.stringify(secret).includes('PrivateFixtureCanary'));
  await browser.evaluate("document.activeElement.blur()");
  assert.deepEqual(await call(options), { code: 'not_focused' });
});

test('B48 a mapped inline custom click uses the ordinary button classifier and input proof', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>.custom{display:block;width:180px;height:36px}</style>
      <div id="custom" class="custom" onclick="window.customClicks++" aria-label="Read catalogue">Read catalogue</div>
      <button type="button" aria-label="Read catalogue">Read catalogue</button>
      <script>window.customClicks = 0</script>`,
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const custom = page.elements.find(entry => entry.role === 'clickable');
  const native = page.elements.find(entry => entry.role === 'button');
  assert.ok(custom);
  assert.ok(native);
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true,
  );
  const prepare = target => call('input-prepare', { action: 'click', snapshot: page.id, ref: target.ref });
  const ordinary = await prepare(native);
  const prepared = await prepare(custom);
  assert.equal(prepared.eligible, true);
  for (const key of ['role', 'type', 'name', 'sensitive', 'eligible', 'destination', 'form', 'downloadTarget']) {
    assert.deepEqual(prepared[key], ordinary[key], key);
  }
  const ticket = { ticket: prepared.ticket };
  const proof = await call('input-validate', ticket);
  assert.ok(proof);
  assert.ok(await call('input-hit', ticket));
  const [left, top, right, bottom] = proof.rect;
  const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
  await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
  await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
  assert.equal(await browser.evaluate('customClicks'), 1);
  assert.deepEqual(await call('input-effect', ticket), { effective: true });

  const stale = await prepare(custom);
  await browser.evaluate("document.querySelector('#custom').removeAttribute('onclick')");
  assert.equal(await call('input-validate', { ticket: stale.ticket }), null);
});

test('B48 a list item, article, heading or region with its own action takes an ordinary click', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>.act{display:block;width:200px;height:36px;margin:4px}</style>
      <button type="button">Reference</button>
      <ul><li class="act" onclick="taps.push('item')" aria-label="Choose seat">Choose seat</li></ul>
      <article class="act" onclick="taps.push('article')"><b>Open article</b></article>
      <h2 class="act" onclick="taps.push('heading')">Open heading</h2>
      <div class="act" role="region" onclick="taps.push('region')" aria-label="Open region">Region</div>
      <div class="act" onclick="taps.push('outer')" aria-label="Open outer"><h3 style="cursor:pointer;margin:0">Outer heading</h3></div>
      <ul><li id="holds" class="act" onclick="taps.push('holds')">Row <button type="button">Remove</button></li></ul>
      <script>window.taps = []</script>`,
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
  const call = (operation, options) => browser.evaluate(
    `lemmaPageInput.handle(${JSON.stringify(operation)}, ${JSON.stringify(options)})`, true,
  );
  const prepare = entry => call('input-prepare', { action: 'click', snapshot: page.id, ref: entry.ref });
  const ordinary = await prepare(page.elements.find(entry => entry.role === 'button' && entry.name === 'Reference'));
  for (const name of ['Choose seat', 'Open article', 'Open heading', 'Open region', 'Open outer']) {
    const entry = page.elements.find(entry => entry.role === 'clickable' && entry.name === name);
    assert.ok(entry, name);
    const prepared = await prepare(entry);
    assert.equal(prepared?.eligible, true, name);
    for (const key of ['role', 'type', 'sensitive', 'destination', 'form', 'downloadTarget']) {
      assert.deepEqual(prepared[key], ordinary[key], `${name} ${key}`);
    }
    const ticket = { ticket: prepared.ticket };
    const proof = await call('input-validate', ticket);
    assert.ok(proof, name);
    assert.ok(await call('input-hit', ticket), name);
    const [left, top, right, bottom] = proof.rect;
    const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
    await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
    await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
    assert.deepEqual(await call('input-effect', ticket), { effective: true }, name);
  }
  assert.deepEqual(await browser.evaluate('taps'), ['item', 'article', 'heading', 'region', 'outer']);
  const holds = await browser.evaluate(`(() => {
    const map = lemmaPageMap.read({scope:'viewport'});
    return map.elements.filter(entry => lemmaPageMap.currentTarget(entry.ref, map.id)?.node.id === 'holds')
      .map(entry => entry.role);
  })()`, true);
  assert.deepEqual(holds, ['listitem'], 'A result that holds a control is not a control itself');
});

test('B58 the map and the live check give one role and name to an element inside or outside a tappable one', { timeout: 60_000 }, async t => {
  const inner = {
    listitem: text => `<ul><li $>${text}</li></ul>`, article: text => `<article $>${text}</article>`,
    heading: text => `<h2 $>${text}</h2>`, region: text => `<div role="region" $>${text}</div>`,
    img: text => `<div role="img" $>${text}</div>`, plain: text => `<div $>${text}</div>`,
  };
  const own = { none: '', onclick: 'onclick="void 0"', tabindex: 'tabindex="0"', cursor: 'style="cursor:pointer"' };
  const outer = {
    none: ['', ''], text: ['<div onclick="void 0">', '</div>'], label: ['<div tabindex="0" aria-label="Outer">', '</div>'],
    scroller: ['<div tabindex="0" style="overflow:auto;height:30px">', '</div>'],
    result: ['<article onclick="void 0">', '</article>'], link: ['<a href="/next">', '</a>'],
  };
  const cases = [];
  for (const [kind, markup] of Object.entries(inner)) for (const [action, attribute] of Object.entries(own)) {
    for (const [holder, [open, close]] of Object.entries(outer)) for (const named of ['text', 'label']) {
      const attributes = `id="${kind}-${action}-${holder}-${named}" ${attribute} ${named === 'label' ? 'aria-label="Labelled"' : ''}`;
      cases.push(open + markup(named === 'text' ? 'Blue mug' : '').replace('$', attributes) + close);
    }
  }
  const pages = {};
  for (let start = 0; start < cases.length; start += 24) {
    pages[`/${start}`] = '<!doctype html><style>body{columns:3;margin:0} ul{margin:0;padding:0} [id]{display:block;width:140px;' +
      'height:24px;margin:0;font-size:12px;overflow:hidden}</style>' + cases.slice(start, start + 24).join('');
  }
  const browser = await fixtureBrowser(t, pages, scripts);
  const roles = {};
  for (const path of Object.keys(pages)) {
    await browser.load(path);
    const rows = await browser.evaluate(`(() => {
      const shown = entry => [entry.role === 'clickable' ? 'button' : entry.role, entry.name];
      const live = (map, entry) => {
        const found = lemmaPageInput.handle('input-locate', { ref: entry.ref, snapshot: map.id, describe: true });
        return found && [found.role, found.name];
      };
      const mapped = map => map.elements.map(entry => ({ entry, id: lemmaPageMap.currentTarget(entry.ref, map.id)?.node.id }))
        .filter(row => row.id);
      const map = lemmaPageMap.read({ scope: 'viewport' });
      const rows = mapped(map).map(({ entry, id }) => ({ id, ref: entry.ref, role: entry.role, map: shown(entry), live: live(map, entry),
        prepared: Boolean(lemmaPageInput.handle('input-prepare', { action: 'click', ref: entry.ref, snapshot: map.id })) }));
      const review = lemmaPageMap.review();
      for (const { entry, id } of mapped(review)) {
        Object.assign(rows.find(row => row.id === id), { review: shown(entry), reviewLive: live(review, entry) });
      }
      for (const row of rows) {
        // Keep the viewport map from which the element is read among the snapshots.
        const current = lemmaPageMap.read({ scope: 'viewport' });
        const item = lemmaPageMap.read({ scope: 'element', element: row.ref, snapshot: current.id });
        Object.assign(row, { item: shown(item.elements[0]), itemLive: live(item, item.elements[0]) });
      }
      return rows;
    })()`, true);
    for (const row of rows) {
      const checked = { live: row.map, item: row.map, itemLive: row.map, review: row.map, reviewLive: row.map, prepared: true };
      for (const [key, expected] of Object.entries(checked)) assert.deepEqual(row[key], expected, `${key} ${JSON.stringify(row)}`);
      roles[row.id] = row.role;
    }
  }
  for (const kind of ['listitem', 'article', 'heading', 'region', 'img']) for (const action of ['onclick', 'tabindex', 'cursor']) {
    assert.equal(roles[`${kind}-${action}-none-text`], 'clickable');
    for (const holder of ['text', 'label', 'scroller']) assert.equal(roles[`${kind}-${action}-${holder}-text`], kind, `${action} ${holder}`);
    // An outer element without a name of its own is no control on the map. The element inside keeps its action.
    assert.equal(roles[`${kind}-${action}-text-label`], 'clickable', action);
  }
});

test('B58 a point on an inner heading with its own action still describes a button', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><style>body{margin:0} li,h2{width:200px;height:40px;margin:0}</style>
    <ul style="margin:0"><li onclick="void 0"><h2 style="cursor:pointer">Place your order</h2></li></ul>` }, scripts);
  await browser.load('/');
  const seen = await browser.evaluate(`(() => {
    const map = lemmaPageMap.read({ scope: 'viewport' });
    const box = document.querySelector('h2').getBoundingClientRect();
    const view = lemmaPageMap.viewport();
    const point = lemmaPageInput.handle('input-point-prepare', { kind: 'tap',
      fx: (box.left + 20) / view.width, fy: (box.top + 20) / view.height });
    const located = lemmaPageInput.handle('input-locate', { ref: point.ref, snapshot: point.snapshot, describe: true });
    return { roles: map.elements.map(entry => entry.role), point: [point.role, point.type, point.name, point.eligible],
      located: [located.role, located.name], valid: Boolean(lemmaPageInput.handle('input-validate', { ticket: point.ticket })) };
  })()`, true);
  assert.deepEqual(seen, { roles: ['list', 'clickable', 'heading'], point: ['button', 'button', 'Place your order', true],
    located: ['button', 'Place your order'], valid: true });
});

test('B58 Enter follows the control it presses', { timeout: 60_000 }, async t => {
  const field = type => `<input id="f" name="f" type="${type}" aria-label="Coupon code">`;
  const button = name => `<button>${name}</button>`;
  const form = (body, attributes = 'method="post" action="/submit"') => `<form id="form" ${attributes}>${body}</form>`;
  const cases = {
    ...Object.fromEntries(['text', 'search', 'email', 'number', 'date', 'checkbox', 'radio'].map(type =>
      [type, [form(field(type) + button('Place order')), 'Place order']])),
    outside: [form(field('text')) + '<button form="form">Pay now</button>', 'Pay now'],
    'a field outside': ['<input id="f" form="form" aria-label="Coupon code">' + form(button('Log in')), 'Log in'],
    'the first of two': [form(field('text') + button('Create account') + button('Cancel')), 'Create account'],
    'not the plain button': [form(field('text') + '<button type="button">Help</button>' + button('Place order')), 'Place order'],
    input: [form(field('text') + '<input type="submit" value="Place order" style="width:200px;height:40px">'), 'Place order'],
    'two fields and an image': [form(field('text') + '<input aria-label="Note"><input type="image" alt="Place order">'), 'Place order'],
    'an image before a button': [form(field('text') + '<input type="image" alt="Pay now" formaction="/other">' + button('Help')), 'Pay now', '/other'],
    'a button that is not shown': [form(field('text') + '<button style="display:none">Place order</button>'), 'Place order'],
    'an input that is not shown': [form(field('text') + '<input type="submit" value="Pay now" hidden>'), 'Pay now'],
    'a labelled button': [form(field('text') + '<button aria-label="Place order">Go</button>'), 'Place order'],
    'no name': [form(field('text') + '<button><svg width="9" height="9"></svg></button>'), ''],
    'a search': [form(field('search') + button('Search'), 'action="/find"'), 'Search', '/find', 'get'],
    'an icon search': [form(field('search') + '<input type="image" alt="">', 'action="/find"'), '', '/find', 'get'],
    'no button': [form(field('text')), null],
    'no button, a checkbox': [form('<input id="f" type="checkbox" aria-label="Gift"><input aria-label="Note">'), null],
    'no button, a number': [form(field('number') + '<input aria-label="Note">'), null],
  };
  const browser = await fixtureBrowser(t, Object.fromEntries(Object.entries(cases).map(([, [body]], index) =>
    ['/' + index, `<!doctype html><title>Enter</title>${body}`])), scripts);
  const keys = (key, select = '#f') => browser.evaluate(`(() => {
    document.querySelector(${JSON.stringify(select)}).focus();
    return lemmaPageInput.handle('input-key-prepare', { key: ${JSON.stringify(key)} });
  })()`, true);
  for (const [index, [what, [, name, path = '/submit', method = 'post']]] of Object.entries(cases).entries()) {
    await browser.load('/' + index);
    const enter = await keys('Enter');
    assert.equal(enter?.eligible, true, what);
    const shown = name !== null && !what.endsWith('is not shown') && name;
    assert.deepEqual(enter.reached, name === null ? undefined :
      { role: 'button', name: shown || '', ...(shown === false && { unproved: [name] }),
        ...(what === 'a labelled button' && { unproved: ['Go'] }) }, what);
    assert.deepEqual([new URL(enter.form.uri).pathname, enter.form.method], [path, method], what);
    assert.notEqual(enter.name, name, what);
    assert.equal((await keys('Space')).reached, undefined, what);
  }

  // The proof covers the button: another name, or another first button, ends the prepared press.
  const changed = async change => {
    await browser.load('/0');
    const { ticket } = await keys('Enter');
    const verify = () => browser.evaluate(`lemmaPageInput.handle('input-key-verify', { ticket: ${ticket}, first: true })`, true);
    assert.equal(await verify(), true);
    await browser.evaluate(`{ ${change} }`);
    return verify();
  };
  assert.equal(await changed(`document.querySelector('button').textContent = 'Search'`), false);
  assert.equal(await changed(`document.querySelector('form').prepend(Object.assign(document.createElement('button'), { textContent: 'Search' }))`), false);

  // A name that repeats a secret is masked, and such a press is refused.
  await browser.load('/0');
  const masked = await browser.evaluate(`(() => {
    document.body.insertAdjacentHTML('beforeend', '<input type="password" value="Zx7Vault">');
    document.querySelector('button').textContent = 'Use Zx7Vault';
    document.querySelector('#f').focus();
    return lemmaPageInput.handle('input-key-prepare', { key: 'Enter' });
  })()`, true);
  assert.equal(masked.eligible, false);
  assert.doesNotMatch(JSON.stringify(masked), /Zx7Vault/);

  // A focused button presses itself, and its own focus ring does not hide what it is.
  const own = Object.keys(cases).indexOf('not the plain button');
  for (const key of ['Enter', 'Space']) {
    for (const [selector, name] of [['button[type="button"]', 'Help'], ['button:not([type])', 'Place order']]) {
      await browser.load('/' + own);
      const pressed = await keys(key, selector);
      assert.deepEqual([pressed.role, pressed.name, pressed.unproved], ['button', '', [name]], key);
    }
  }
});

test('B58 a step reads every name of its control', { timeout: 60_000 }, async t => {
  const cover = '<span style="position:absolute;inset:0;background:#fff;pointer-events:none"></span>';
  const under = body => `<div style="position:relative;width:200px;height:40px">${body}${cover}</div>`;
  const shadow = 'style="box-shadow:0 1px 3px #0005"';
  const cases = [
    ['<button id="c" type="button">Place order</button>', 'Place order'],
    ['<button id="c" type="button"><svg width="16" height="16"><rect width="16" height="16"/></svg></button>', ''],
    ['<button id="c" type="button"><i>&#xE145;</i></button>', '\uE145'],
    [under('<button id="c" type="button">Place order</button>'), '', ['Place order']],
    [`<form method="post" action="/go">${under('<button id="c">Place order</button>')}</form>`, '', ['Place order']],
    [under('<input id="c" type="button" value="Pay now">'), '', ['Pay now']],
    [under('<div id="c" role="button" tabindex="0">Place order</div>'), '', ['Place order']],
    [under('<div id="c" onclick="void 0">Place order</div>'), '', ['Place order']],
    [under('<a id="c" href="/go">Log in</a>'), '', ['Log in']],
    [under('<div id="c" role="slider" tabindex="0">Slide to pay</div>'), '', ['Slide to pay']],
    [under('<b id="n">Pay now</b><button id="c" type="button" aria-labelledby="n">&nbsp;</button>'), '', ['Pay now']],
    [`<button id="c" type="button" ${shadow}>Place order</button>`, '', ['Place order']],
    [`<button id="c" type="button" ${shadow}>Volume</button>`, '', ['Volume']],
    ['<button id="c" type="button" style="background:linear-gradient(#fff,#eee)">Place order</button>', '', ['Place order']],
    ['<div style="opacity:.9"><button id="c" type="button">Place order</button></div>', '', ['Place order']],
    ['<button id="c" type="button">Place <span style="color:transparent">order</span></button>', 'Place', ['Place order']],
    ['<button id="c" type="button" aria-label="Continue">Buy now</button>', 'Continue', ['Buy now']],
    ['<button id="c" type="button"><img alt="Place order" width="40" height="20"></button>', '', ['Place order']],
    ['<button id="c" type="button"><svg width="16" height="16"><title>Pay now</title><rect width="16" height="16"/></svg></button>', '', ['Pay now']],
    ['<button id="c" type="button"><svg width="16" height="16"><rect width="16" height="16"/></svg><span style="display:none">Place order</span></button>', '', ['Place order']],
    ['<button id="c" type="button"><span style="display:none">Pay now</span>Continue</button>', 'Continue'],
    ['<style>#c::before { content:"Place order" }</style><button id="c" type="button"></button>', '', ['Place order']],
    ['<button id="c" type="button"><i>&#xE145;</i><span style="display:none">Place order</span></button>', '\uE145', ['\uE145 Place order']],
    ['<a id="c" href="/go">Shoes <img alt="Remove a stain" width="40" height="20"></a>', '', ['Shoes', 'Shoes Remove a stain']],
    ['<button id="c" type="button"><svg width="16" height="16"></svg><iframe srcdoc="Place order" hidden></iframe></button>', ''],
    ...['Delete', 'Send', 'Add to cart', 'Create account', 'Edit profile'].map(name =>
      [`<button id="c" type="button" ${shadow}>${name}</button>`, '', [name]]),
  ];
  const at = (id = 'c') => `(() => { const box = document.getElementById('${id}').getBoundingClientRect();
    return [(box.left + box.width / 2) / visualViewport.width, (box.top + box.height / 2) / visualViewport.height]; })()`;
  const browser = await fixtureBrowser(t, Object.fromEntries(cases.map(([body], index) => ['/' + index,
    `<!doctype html><title>Names</title><style>*{margin:0}#c{min-width:60px;min-height:30px}</style>${body}<p id="from">From</p>`])), scripts);
  for (const [index, [body, name, unproved]] of cases.entries()) {
    await browser.load('/' + index);
    const steps = await browser.evaluate(`(async () => {
      const [fx, fy] = ${at()}, [startX, startY] = ${at('from')};
      const map = await lemmaPageMap.read({ scope: 'viewport' });
      const entry = map.elements.find(entry => lemmaPageMap.currentTarget(entry.ref, map.id)?.node.id === 'c');
      return { tap: lemmaPageInput.handle('input-point-prepare', { kind: 'tap', fx, fy }),
        click: entry && lemmaPageInput.handle('input-prepare', { action: 'click', snapshot: map.id, ref: entry.ref }),
        drag: lemmaPageInput.handle('input-point-prepare', { kind: 'drag', fx: startX, fy: startY, toFx: fx, toFy: fy })?.reached };
    })()`, true);
    for (const [step, control] of Object.entries(steps)) {
      if (step === 'click' && !control) continue;
      assert.deepEqual([control?.name, control?.unproved], [name, unproved], step + ' ' + body);
    }
  }

  // The proof covers these names too.
  const shadowed = cases.findIndex(([body]) => body.includes(shadow));
  await browser.load('/' + shadowed);
  const { ticket } = await browser.evaluate(`(() => { const [fx, fy] = ${at()};
    return lemmaPageInput.handle('input-point-prepare', { kind: 'tap', fx, fy }); })()`, true);
  await browser.evaluate(`document.querySelector('#c').textContent = 'Volume'`);
  assert.equal(await browser.evaluate(`lemmaPageInput.handle('input-validate', { ticket: ${ticket} })`, true), null);
});

test('B58 a name that cannot be screened stays in the page', { timeout: 30_000 }, async t => {
  const value = 'Zx7Vault91';
  const shadow = 'style="box-shadow:0 1px 3px #0005"';
  const cases = {
    whole: `<button id="c" type="button" ${shadow}>Use ${value}</button>`,
    attribute: `<button id="c" type="button" aria-label="Use this"><img alt="${value}" width="40" height="20"></button>`,
    parts: `<button id="c" type="button" ${shadow}><b>Zx7V</b><b>ault91</b></button>`,
    'parts of a line': `<p><span id="c" role="button" tabindex="0" ${shadow}>Zx7Va</span><span ${shadow}>ult91</span></p>`,
    'not shown': '<button id="c" type="button"><svg width="16" height="16"></svg><span hidden>Zx7Vau</span></button>',
    'not shown among words': '<button id="c" type="button"><svg width="16" height="16"></svg><span hidden>Use <b>Zx7Vau</b></span></button>',
    ordinary: `<button id="c" type="button" ${shadow}>Card •••• 4242</button>`,
  };
  const browser = await fixtureBrowser(t, Object.fromEntries(Object.entries(cases).map(([, body], index) => ['/' + index,
    `<!doctype html><title>Names</title><input type="password" value="${value}">${body}`])), scripts);
  for (const [index, what] of Object.keys(cases).entries()) {
    await browser.load('/' + index);
    const tap = await browser.evaluate(`(() => { const box = document.querySelector('#c').getBoundingClientRect();
      return lemmaPageInput.handle('input-point-prepare', { kind: 'tap', fx: (box.left + box.width / 2) / visualViewport.width,
        fy: (box.top + box.height / 2) / visualViewport.height }); })()`, true);
    assert.deepEqual(tap?.unproved, [what === 'ordinary' ? 'Card •••• 4242' : null], what);
    assert.doesNotMatch(JSON.stringify(tap), /Zx7|ault91/, what);
  }
});

test('B58 a drag names the control it ends on', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><title>Drag</title>
    <style>body > * { display:block; width:180px; height:40px; margin:4px }</style>
    <div id="from"></div><button id="button">Slide to pay</button><a id="link" href="/order">Place order</a>
    <div id="slider" role="slider" aria-label="Volume" tabindex="0"></div><div id="zone" aria-label="Drop here">Drop here</div>` }, scripts);
  await browser.load('/');
  const drag = (from, to) => browser.evaluate(`(() => {
    const at = selector => { const box = document.querySelector(selector).getBoundingClientRect();
      return [(box.left + box.width / 2) / visualViewport.width, (box.top + box.height / 2) / visualViewport.height]; };
    const [fx, fy] = at('${from}'), [toFx, toFy] = at('${to}');
    return lemmaPageInput.handle('input-point-prepare', { kind: 'drag', fx, fy, toFx: toFx + 0.001, toFy });
  })()`, true);
  const ends = { '#button': { role: 'button', name: 'Slide to pay' }, '#link': { role: 'link', name: 'Place order' },
    '#slider': { role: 'slider', name: 'Volume' }, '#zone': undefined, '#from': undefined };
  for (const [to, reached] of Object.entries(ends)) {
    const prepared = await drag('#from', to);
    assert.equal(prepared.eligible, true, to);
    assert.deepEqual(prepared.reached, reached, to);
  }
  const { ticket } = await drag('#from', '#button');
  assert.ok(await browser.evaluate(`lemmaPageInput.handle('input-validate', { ticket: ${ticket} })`, true));
  await browser.evaluate(`document.querySelector('#button').textContent = 'Place order'`);
  assert.equal(await browser.evaluate(`lemmaPageInput.handle('input-validate', { ticket: ${ticket} })`, true), null);
});

test('B48 custom targets with ambiguous activation or redacted names remain ineligible', { timeout: 30_000 }, async t => {
  const browser = await fixtureBrowser(t, {
    '/': `<!doctype html><style>.custom{display:block;width:180px;height:36px}</style>
      <input type="password" value="FixturePrivateValue" hidden>
      <div class="custom" onclick="void 0" aria-label="Open FixturePrivateValue">Open</div>
      <label class="custom" for="password" aria-label="Credential label">Credential label</label>
      <input id="password" type="password">
      <form><div class="custom" onclick="void 0" aria-label="Form action">Form action</div></form>
      <div class="custom" onclick="void 0" aria-label="Outer action">
        <button type="button">Nested control</button>
      </div>`,
  }, scripts);
  await browser.load('/');
  const page = await browser.evaluate("lemmaPageMap.read({scope:'page'})", true);
  assert.doesNotMatch(JSON.stringify(page), /FixturePrivateValue/);
  for (const name of ['Open ••••', 'Credential label', 'Form action', 'Outer action']) {
    const target = page.elements.find(entry => entry.role === 'clickable' && entry.name === name);
    assert.ok(target, name);
    const options = { action: 'click', snapshot: page.id, ref: target.ref };
    const prepared = await browser.evaluate(`lemmaPageInput.handle('input-prepare', ${JSON.stringify(options)})`, true);
    assert.ok(prepared, name);
    assert.equal(prepared.eligible, false, name);
    if (name === 'Credential label') assert.equal(prepared.sensitive, true);
    assert.equal(await browser.evaluate(`lemmaPageInput.handle('input-validate', {ticket:${prepared.ticket}})`, true), null);
  }
});

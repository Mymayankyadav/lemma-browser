// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext } from 'node:vm';

const source = file => readFile(new URL(file, import.meta.url), 'utf8');
const [autofillSource, fieldsSource, inputSource, bridgeSource, overrides] = await Promise.all([
  source('../../secure-fill/web/native-autofill.sys.mjs'),
  source('../../secure-fill/web/fill-fields.js'),
  source('../../secure-fill/web/secure-input.js'),
  source('../../guard-extension/pagemap/lemma-page-map/bridge.js'),
  source('../../secure-fill/page-map-overrides.json').then(JSON.parse),
]);
let bridge = bridgeSource;
for (const [before, after] of Object.entries(overrides['bridge.js'])) {
  assert.equal(bridge.split(before).length, 2);
  bridge = bridge.replace(before, () => after);
}

class EditEvent {
  constructor(type, options) {
    this.type = type;
    Object.assign(this, options);
  }
  stopImmediatePropagation() { this.stopped = true; }
}

// Separate Gecko's chrome capture from the system group, so a page input
// listener can keep the latter pending while a nested checkpoint runs.
function eventTarget() {
  const listeners = [];
  return {
    addEventListener(type, fn, options) { listeners.push({ type, fn, system: options?.mozSystemGroup === true }); },
    removeEventListener(type, fn) {
      const index = listeners.findIndex(listener => listener.type === type && listener.fn === fn);
      if (index >= 0) listeners.splice(index, 1);
    },
    dispatch(event, system = false) {
      event.stopped = false;
      for (const listener of [...listeners]) {
        if (listener.type === event.type && listener.system === system) listener.fn(event);
        if (event.stopped) break;
      }
      return event;
    },
  };
}

function renderer() {
  const chrome = eventTarget();
  const window = { ...eventTarget(), windowRoot: chrome, Event: EditEvent };
  const location = new URL('https://fixture.invalid/sign-in');
  const document = { ...eventTarget(), defaultView: window, location, readyState: 'complete', hasFocus: () => true };
  window.document = document;
  const field = {
    ownerGlobal: window, ownerDocument: document, getRootNode: () => document,
    parentElement: {}, isConnected: true, localName: 'input', type: 'password', maxLength: -1,
    value: '', name: 'password', editor: { composing: false }, matches: () => false,
    getAttributeNames: () => ['name'], getAttribute(name) { return this[name] ?? null; },
    focus() { document.activeElement = this; },
    dispatchEvent(probe) {
      probe.originalTarget = this;
      chrome.dispatch(probe);
      chrome.dispatch(probe, true);
    },
  };
  const uuid = 'fixture-password-id';
  const actor = { _autofillInfos: new WeakMap([[field, { uuid }]]),
    _autofillElements: new Map([[uuid, { get: () => field }]]) };
  window.windowGlobalChild = { getActor: () => actor };
  const messages = [];
  let listen;
  const port = {
    onMessage: { addListener(fn) { listen = fn; } },
    onDisconnect: { addListener() {} },
    postMessage(value) { messages.push(JSON.parse(value)); },
    disconnect() { messages.push({ event: 'disconnect' }); },
  };
  const map = {
    currentTarget: () => ({ node: field, snapshotId: 'read', frames: [] }),
    parentOf: () => null, viewportRect: () => [0, 0, 80, 32],
    viewport: () => ({}), redactionSecrets: () => [], retire() {},
  };
  const context = createContext({
    window, document, location, crypto: webcrypto, performance, AbortController,
    requestAnimationFrame: () => 1, cancelAnimationFrame() {}, queueMicrotask,
    MutationObserver: class { observe() {} disconnect() {} },
    browser: { runtime: { connectNative: () => port, onMessage: { addListener() {} } } },
    Cu: {
      unwaiveXrays: value => value,
      exportFunction(fn, sandbox, { defineAs }) { Object.defineProperty(sandbox, defineAs, { value: fn }); },
    },
    pagePrivacy: {
      sensitive: () => false, declaredAutocomplete: () => ['current-password'], referencedLabels: () => [],
      plain: value => value ?? '', ownerDocument: node => node.ownerDocument,
      safeUrl: value => value, secretValue: node => node.value,
    },
    lemmaNativeEditor: (elements, documents, nonce) => nonce,
    lemmaPageInput: { retire() {} }, lemmaPageMap: map,
    lemmaPageCapture: { clear() {} },
  });
  const evaluate = text => runInContext(text, context);
  evaluate(autofillSource.replace('export function ', 'function ') + '\ninstallSecureAutofill(globalThis, document);');
  for (const script of [fieldsSource, inputSource, bridge]) evaluate(script);

  let serial = 0;
  function send(operation, options) {
    const request = ++serial;
    void listen({ request, operation: `input-secure-${operation}`, options });
    return () => messages.find(message => message.request === request)?.data;
  }
  function arm() {
    const { ticket } = send('prepare', { ref: 'field', snapshot: 'read', kind: 'password' })();
    assert.equal(send('password', { ticket })(), uuid);
    assert.equal(send('password-dispatch', { ticket })(), true);
    assert.equal(send('password-prove', { ticket })(), true);
    assert.equal(send('password-commit', { ticket, budgetMillis: 1_200 })(), true);
    return ticket;
  }
  const resolveDataset = () => actor._autofillElements.get(uuid).get();
  const edit = (type, options) => chrome.dispatch(new EditEvent(type, { isTrusted: true, originalTarget: field, ...options }));
  function pagehide(isTrusted, { blockDefault = false, originalTarget = document } = {}) {
    const event = new EditEvent('pagehide', { isTrusted, originalTarget });
    if (!blockDefault) window.dispatch(event);
    chrome.dispatch(event, true);
  }
  return { arm, send, resolveDataset, field, edit, chrome, pagehide, messages, evaluate };
}

const checkpoint = () => new Promise(resolve => setImmediate(resolve));

test('the native fence suppresses pre-edit callbacks and retirement waits for the page input handler', async () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  assert.equal(fixture.resolveDataset(), fixture.field);
  assert.equal(fixture.resolveDataset(), null);
  for (const type of ['beforeinput', 'textInput', 'compositionupdate', 'compositionend', 'selectionchange']) {
    assert.equal(fixture.edit(type).stopped, true, type);
  }
  assert.equal(fixture.edit('input', { inputType: 'insertCompositionText', isComposing: true }).stopped, true);
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);

  fixture.field.value = 'SyntheticFixturePassword';
  const input = fixture.edit('input', { inputType: 'insertReplacementText' });
  assert.equal(input.stopped, false);
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), true);
  fixture.pagehide(false);
  fixture.pagehide(true, { blockDefault: true, originalTarget: {} });
  assert.equal(fixture.send('password-filled', { ticket })(), false);
  fixture.pagehide(true, { blockDefault: true });
  await checkpoint();
  assert.equal(fixture.messages.some(message => message.event === 'secure-editor-retired'), false);
  assert.equal(fixture.messages.some(message => message.event === 'disconnect'), false);

  fixture.chrome.dispatch(input, true);
  await checkpoint();
  assert.deepEqual(fixture.messages.slice(-2), [{ event: 'secure-editor-retired', ticket }, { event: 'disconnect' }]);
  assert.equal(fixture.edit('beforeinput').stopped, false);
});

test('only a trusted replacement on the approved field marks a completed password fill', async () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  assert.equal(fixture.resolveDataset(), fixture.field);
  fixture.edit('input', { inputType: 'insertReplacementText', isTrusted: false });
  fixture.edit('input', { inputType: 'insertReplacementText', originalTarget: {} });
  fixture.edit('input', { inputType: 'insertText' });
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);
  assert.equal(fixture.send('password-filled', { ticket })(), false);

  fixture.field.value = 'SyntheticFixturePassword';
  const input = fixture.edit('input', { inputType: 'insertReplacementText' });
  fixture.chrome.dispatch(input, true);
  assert.equal(fixture.send('password-filled', { ticket })(), false);
  await checkpoint();
  assert.equal(fixture.send('password-filled', { ticket })(), true);
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), true);
});

test('a consumed dataset without a native write settles its clear and releases the native fence', async () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  assert.equal(fixture.resolveDataset(), fixture.field);
  const cleared = fixture.send('clear', { ticket });
  assert.equal(cleared(), undefined);
  await checkpoint();
  assert.equal(cleared(), true);
  assert.equal(fixture.field.value, '');
  assert.equal(fixture.edit('beforeinput').stopped, false);
  assert.equal(fixture.resolveDataset(), null);
  assert.equal(fixture.send('password-filled', { ticket })(), null);
});

test('a composing or repurposed editor cannot receive the Gecko dataset', () => {
  for (const change of [field => { field.editor.composing = true; }, field => { field.type = 'file'; }]) {
    const fixture = renderer();
    const ticket = fixture.arm();
    change(fixture.field);
    assert.equal(fixture.resolveDataset(), null);
    assert.equal(fixture.field.value, '');
    assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), true);
    assert.equal(fixture.send('clear', { ticket })(), true);
    assert.equal(fixture.edit('beforeinput').stopped, false);
    assert.ok(fixture.messages.some(message => message.event === 'editor-invalidated' && message.ticket === ticket));
  }
});

test('trusted pagehide acknowledges a revoked ticket before disconnecting the original port', () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  fixture.pagehide(true);
  assert.deepEqual(fixture.messages.slice(-2), [{ event: 'secure-editor-retired', ticket }, { event: 'disconnect' }]);
  assert.equal(fixture.resolveDataset(), null);
  assert.equal(fixture.field.value, '');
});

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

function renderer({ kind = 'password', pageInput = () => {}, pagePreEdit = () => {},
  beforeNativeAuthorization = () => {}, redactionSecrets = () => [] } = {}) {
  const chrome = eventTarget();
  const window = { ...eventTarget(), windowRoot: chrome, Event: EditEvent };
  const location = new URL('https://fixture.invalid/sign-in');
  const document = { ...eventTarget(), defaultView: window, location, readyState: 'complete', hasFocus: () => true };
  window.document = document;
  const field = {
    ownerGlobal: window, ownerDocument: document, getRootNode: () => document,
    parentElement: {}, isConnected: true, localName: 'input', type: kind === 'password' ? 'password' : 'text', maxLength: -1,
    value: '', name: kind, selectionStart: null, editor: { composing: false }, matches: () => false,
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
    _autofillElements: new Map([[uuid, { get: () => field }]]),
    additions: 0, onFocus() {},
    async addElement(form) {
      assert.ok(form.elements.includes(field));
      const uuid = `fixture-password-retry-${++this.additions}`;
      this._autofillInfos.set(field, { uuid });
      this._autofillElements.set(uuid, { get: () => field });
      await Promise.resolve();
    },
  };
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
    viewport: () => ({}), redactionSecrets: () => redactionSecrets(field), retire() {},
  };
  const context = createContext({
    window, document, location, crypto: webcrypto, performance, AbortController,
    lemmaNativeRenderer: () => 'e1111111-b222-4333-a444-b55555555555',
    requestAnimationFrame: () => 1, cancelAnimationFrame() {}, queueMicrotask,
    MutationObserver: class { observe() {} disconnect() {} },
    browser: { runtime: { connectNative(app) {
      if (app === 'lemma.page_map') return port;
      assert.equal(app, 'lemma.companion');
      // BF6 opens a second native channel. Its listener must not replace the
      // page-map receiver exercised by the secure-fill fixture.
      return { onMessage: { addListener() {} }, onDisconnect: { addListener() {} }, disconnect() {} };
    }, onMessage: { addListener() {} } } },
    Cu: {
      unwaiveXrays: value => value,
      exportFunction(fn, sandbox, { defineAs }) { Object.defineProperty(sandbox, defineAs, { value: fn }); },
    },
    ChromeUtils: { importESModule() { return { FormLikeFactory: {
      createFromField: node => ({ elements: [node] }), createFromForm: form => form,
    } }; } },
    pagePrivacy: {
      sensitive: () => false, declaredAutocomplete: () => [kind === 'password' ? 'current-password' : 'one-time-code'], referencedLabels: () => [],
      plain: value => value ?? '', ownerDocument: node => node.ownerDocument,
      safeUrl: value => value, secretValue: node => node.value,
    },
    lemmaNativeEditor(elements, documents, nonce, digit, authorize) {
      if (digit === undefined) return nonce;
      if (authorize() !== true) return false;
      for (const type of ['beforeinput', 'textInput']) {
        const preEdit = new EditEvent(type, { isTrusted: true, originalTarget: field, inputType: 'insertText', data: digit });
        chrome.dispatch(preEdit);
        if (!preEdit.stopped) pagePreEdit(field, preEdit);
        chrome.dispatch(preEdit, true);
        beforeNativeAuthorization(field, preEdit);
        if (authorize() !== true) return false;
      }
      field.value += digit;
      const input = new EditEvent('input', { isTrusted: true, originalTarget: field, inputType: 'insertText', data: digit });
      chrome.dispatch(input);
      pageInput(field, input);
      chrome.dispatch(input, true);
      return true;
    },
    lemmaPageInput: { retire() {}, describeSecureTarget: ({ node }, secrets = map.redactionSecrets()) => ({
      name: secrets.reduce((label, secret) => label.replaceAll(secret, '••••'), node.name),
      type: node.type, rect: [0, 0, 80, 32],
    }) },
    lemmaPageMap: map,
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
  function dispatchPassword() {
    const { ticket } = send('prepare', { ref: 'field', snapshot: 'read', kind: 'password' })();
    const identity = send('password', { ticket })();
    assert.equal(identity, actor._autofillInfos.get(field).uuid);
    assert.equal(send('password-dispatch', { ticket })(), true);
    return { ticket, identity };
  }
  function arm() {
    const { ticket } = dispatchPassword();
    assert.equal(send('password-prove', { ticket })(), true);
    assert.equal(send('password-commit', { ticket, budgetMillis: 1_200 })(), true);
    return ticket;
  }
  const resolveDataset = (id = actor._autofillInfos.get(field).uuid) => actor._autofillElements.get(id).get();
  const edit = (type, options) => chrome.dispatch(new EditEvent(type, { isTrusted: true, originalTarget: field, ...options }));
  function pagehide(isTrusted, { blockDefault = false, originalTarget = document } = {}) {
    const event = new EditEvent('pagehide', { isTrusted, originalTarget });
    if (!blockDefault) window.dispatch(event);
    chrome.dispatch(event, true);
  }
  return { arm, dispatchPassword, send, resolveDataset, field, edit, chrome, pagehide, messages, evaluate, actor, uuid };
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

test('a completed password replacement stays acknowledged when the page consumes or removes the field', async () => {
  for (const consume of [field => { field.value = ''; }, field => { field.value = ''; field.name = 'consumed'; },
    field => { field.isConnected = false; }]) {
    const fixture = renderer();
    const ticket = fixture.arm();
    assert.equal(fixture.resolveDataset(), fixture.field);
    fixture.field.value = 'SyntheticFixturePassword';
    const input = fixture.edit('input', { inputType: 'insertReplacementText' });
    consume(fixture.field);
    assert.equal(fixture.send('password-filled', { ticket })(), false);
    fixture.chrome.dispatch(input, true);
    await checkpoint();
    assert.equal(fixture.send('password-filled', { ticket })(), true);
    assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);
    assert.equal(fixture.send('clear', { ticket })(), true);
  }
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

test('a dataset whose field moved to a different document reports refusal and leaves it empty', () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  fixture.field.ownerDocument = { ...fixture.field.ownerDocument, location: new URL('https://other.invalid/') };
  assert.equal(fixture.resolveDataset(), null);
  assert.equal(fixture.send('password-filled', { ticket })(), false);
  assert.equal(fixture.field.value, '');
});

test('trusted pagehide acknowledges a revoked ticket before disconnecting the original port', () => {
  const fixture = renderer();
  const ticket = fixture.arm();
  fixture.pagehide(true);
  assert.deepEqual(fixture.messages.slice(-2), [{ event: 'secure-editor-retired', ticket }, { event: 'disconnect' }]);
  assert.equal(fixture.resolveDataset(), null);
  assert.equal(fixture.field.value, '');
});

test('a fresh password approval renews the native Add identity without reviving its old dataset', async () => {
  const fixture = renderer();
  const first = fixture.arm();
  const firstId = fixture.actor._autofillInfos.get(fixture.field).uuid;
  fixture.field.editor.composing = true;
  assert.equal(fixture.resolveDataset(), null);
  assert.equal(fixture.send('clear', { ticket: first })(), true);
  fixture.field.editor.composing = false;
  const second = fixture.arm();
  const freshId = fixture.actor._autofillInfos.get(fixture.field).uuid;
  assert.notEqual(firstId, fixture.uuid);
  assert.notEqual(freshId, firstId);
  assert.equal(fixture.actor.additions, 2);
  assert.equal(fixture.resolveDataset(fixture.uuid), null);
  assert.equal(fixture.resolveDataset(firstId), null);
  assert.equal(fixture.resolveDataset(freshId), fixture.field);
  fixture.field.value = 'SyntheticFixturePassword';
  const input = fixture.edit('input', { inputType: 'insertReplacementText' });
  fixture.chrome.dispatch(input, true);
  await checkpoint();
  assert.equal(fixture.send('password-filled', { ticket: second })(), true);
});

test('separate sibling password approvals renew the consumed form-root callback', async () => {
  const fixture = renderer();
  const first = fixture.field;
  const sibling = { ...first, name: 'sibling-password' };
  const form = { elements: [first, sibling] };
  first.form = sibling.form = form;
  const { actor } = fixture;
  actor._autofillInfos.set(sibling, { uuid: 'fixture-sibling-before' });
  actor._autofillElements.set('fixture-sibling-before', { get: () => sibling });
  let callback;
  // Gecko caches sibling field identities, while Java consumes the Add callback
  // at the shared form root. Every Add replaces that one-shot callback.
  actor.addElement = async added => {
    assert.equal(added, form);
    const generation = ++actor.additions;
    for (const field of added.elements) {
      if (actor._autofillInfos.has(field)) continue;
      const uuid = `fixture-form-${generation}-${field.name}`;
      actor._autofillInfos.set(field, { uuid });
      actor._autofillElements.set(uuid, { get: () => field });
    }
    let consumed = false;
    callback = id => {
      assert.equal(consumed, false, 'Gecko Add callbacks can be consumed only once');
      consumed = true;
      return actor._autofillElements.get(id)?.get() ?? null;
    };
  };
  const reserve = fixture.evaluate('reserveAutofillTarget');
  const firstRequest = reserve(actor, first, () => true, () => {}, () => {});
  assert.ok(firstRequest);
  const firstCallback = callback;
  const siblingBefore = actor._autofillInfos.get(sibling).uuid;
  assert.equal(firstCallback(firstRequest.uuid), first);
  await checkpoint();
  firstRequest.retire();

  const secondRequest = reserve(actor, sibling, () => true, () => {}, () => {});
  assert.ok(secondRequest);
  assert.notEqual(callback, firstCallback);
  assert.notEqual(secondRequest.uuid, siblingBefore);
  assert.equal(actor.additions, 2);
  assert.equal(actor._autofillElements.get(firstRequest.uuid).get(), null);
  assert.equal(actor._autofillElements.get(siblingBefore).get(), null);
  assert.equal(callback(secondRequest.uuid), sibling);
  await checkpoint();
  secondRequest.retire();
});

test('cancelling before any Android response retires that manager identity and its late dataset', async () => {
  const fixture = renderer();
  const first = fixture.dispatchPassword();
  assert.notEqual(first.identity, fixture.uuid);
  assert.equal(fixture.actor.additions, 1);
  // Save the actual response thunk without invoking it. Clear must disable it
  // before a later manager request, even though no Gecko delivery has started.
  const stale = fixture.actor._autofillElements.get(first.identity);
  assert.equal(fixture.send('clear', { ticket: first.ticket })(), true);
  assert.equal(stale.get(), null);
  assert.equal(fixture.resolveDataset(first.identity), null);

  const second = fixture.dispatchPassword();
  assert.notEqual(second.identity, first.identity);
  assert.equal(fixture.actor.additions, 2);
  assert.equal(fixture.send('password-prove', { ticket: second.ticket })(), true);
  assert.equal(fixture.send('password-commit', { ticket: second.ticket, budgetMillis: 1_200 })(), true);
  assert.equal(fixture.resolveDataset(first.identity), null);
  assert.equal(fixture.field.value, '');
  assert.equal(fixture.resolveDataset(second.identity), fixture.field);
  fixture.field.value = 'SyntheticFixturePassword';
  const input = fixture.edit('input', { inputType: 'insertReplacementText' });
  fixture.chrome.dispatch(input, true);
  await checkpoint();
  assert.equal(fixture.send('password-filled', { ticket: second.ticket })(), true);
});

function fillCode(fixture, code = '5937') {
  const { ticket } = fixture.send('prepare', { ref: 'field', snapshot: 'read', kind: 'code' })();
  assert.equal(fixture.send('start', { ticket, count: code.length })(), true);
  let committed = 0;
  for (const [index, digit] of [...code].entries()) {
    const nonce = webcrypto.randomUUID();
    if (!fixture.send('prove', { ticket, index, nonce })()) break;
    if (fixture.send('commit', { ticket, index, nonce, digit: Number(digit), budgetMillis: 1_200 })() !== true) break;
    committed++;
  }
  return committed;
}

test('a refused OTP digit never reaches page beforeinput or legacy textInput handlers', () => {
  const preEdits = [];
  const pageDigits = [];
  const fixture = renderer({ kind: 'code',
    pagePreEdit(_field, event) { pageDigits.push(event.data); },
    beforeNativeAuthorization(field, event) {
      preEdits.push(event.type);
      if (event.type === 'textInput') field.name = 'revoked-at-the-native-edit';
    },
  });
  assert.equal(fillCode(fixture), 0);
  assert.deepEqual(preEdits, ['beforeinput', 'textInput']);
  assert.deepEqual(pageDigits, []);
  assert.equal(fixture.field.value, '');
  assert.equal(fixture.edit('beforeinput').stopped, false);
});

test('a digit that changes public redaction does not revoke unchanged approved metadata', () => {
  const fixture = renderer({ kind: 'code', redactionSecrets: field => [...field.value] });
  fixture.field.name = 'Digit 1';
  assert.equal(fillCode(fixture, '1937'), 4);
  assert.equal(fixture.field.value, '1937');
});

test('a page consuming the final trusted code input preserves success and closes publication', () => {
  let consumed = false;
  const fixture = renderer({ kind: 'code', pageInput(field) {
    if (field.value.length === 4) {
      consumed = field.value === '5937';
      field.value = '';
    }
  } });
  assert.equal(fillCode(fixture), 4);
  assert.equal(consumed, true);
  assert.equal(fixture.field.value, '');
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);
});

test('consuming an early code digit prevents the remaining edits', () => {
  let edits = 0;
  const fixture = renderer({ kind: 'code', pageInput(field) { edits++; field.value = ''; } });
  assert.equal(fillCode(fixture), 1);
  assert.equal(edits, 1);
  assert.equal(fixture.evaluate('lemmaFillFields.hasProof()'), false);
});

test('the final trusted code input can update the fragment before its completion reply', () => {
  const fixture = renderer({ kind: 'code', pageInput(field) {
    if (field.value.length === 4) field.ownerDocument.location.hash = 'verified';
  } });
  assert.equal(fillCode(fixture), 4);
  assert.equal(fixture.field.value, '5937');
  const completed = fixture.messages.at(-1);
  assert.equal(completed.data, true);
  assert.equal(completed.document, 'https://fixture.invalid/sign-in#verified');
});

test('a synthetic or mismatched input cannot acknowledge a code delivery', () => {
  const fixture = renderer({ kind: 'code' });
  fixture.evaluate(`globalThis.codeReceipt = edit => lemmaNativeCodeReceipt([lemmaPageMap.currentTarget().node], [document], '5', edit, () => true)`);
  for (const change of [{ isTrusted: false }, { data: '9' }, { inputType: 'insertReplacementText' }, { originalTarget: {} }]) {
    assert.equal(fixture.evaluate('codeReceipt')(() => {
      fixture.edit('input', { inputType: 'insertText', data: '5', ...change });
      return true;
    }), false);
  }
});

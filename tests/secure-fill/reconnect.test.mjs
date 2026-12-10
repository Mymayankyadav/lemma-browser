// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { randomUUID, webcrypto } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext } from 'node:vm';

const source = path => readFile(new URL(path, import.meta.url), 'utf8');
const [fields, input, originalBridge, overrides] = await Promise.all([
  source('../../secure-fill/web/fill-fields.js'),
  source('../../secure-fill/web/secure-input.js'),
  source('../../guard-extension/pagemap/lemma-page-map/bridge.js'),
  source('../../secure-fill/page-map-overrides.json').then(JSON.parse),
]);
let bridge = originalBridge;
for (const [before, after] of Object.entries(overrides['bridge.js'])) {
  assert.equal(bridge.split(before).length, 2);
  bridge = bridge.replace(before, () => after);
}

function renderer() {
  const ports = [];
  const reconnect = [];
  const nativeMessages = [];
  const pagehide = [];
  let requestId = 0;
  function connectNative(app) {
    if (app === 'lemma.companion') {
      return { onMessage: { addListener() {} }, onDisconnect: { addListener() {} }, disconnect() {} };
    }
    assert.equal(app, 'lemma.page_map');
    let receive;
    let detached;
    let connected = true;
    let silentlyDropped = false;
    const messages = [];
    const port = {
      messages,
      onMessage: { addListener(listener) { receive = listener; } },
      onDisconnect: { addListener(listener) { detached = listener; } },
      postMessage(message) {
        assert.ok(connected, 'an old port cannot carry a reply');
        if (!silentlyDropped) messages.push(JSON.parse(message));
      },
      silentlyDropMessages() { silentlyDropped = true; },
      disconnect() {
        connected = false;
        detached();
      },
      send(operation, options) {
        const id = ++requestId;
        const sent = receive({ request: id, operation: `input-secure-${operation}`, options });
        return { sent, reply: () => messages.find(message => message.request === id) };
      },
    };
    ports.push(port);
    return port;
  }

  const location = new URL('https://fixture.invalid/sign-in');
  const document = { location, readyState: 'complete', hasFocus: () => true,
    addEventListener() {}, removeEventListener() {} };
  const field = {
    ownerDocument: document, getRootNode: () => document, localName: 'input', type: 'text', maxLength: -1,
    value: '', name: 'code', selectionStart: null, isConnected: true,
    matches: () => false, getAttributeNames: () => ['name'], getAttribute: () => 'code',
    focus() { document.activeElement = this; },
  };
  const bounds = [0, 0, 80, 32];
  let nativeWriteObserved;
  let afterWrite = () => {};
  const context = createContext({
    window: { addEventListener(type, listener) { if (type === 'pagehide') pagehide.push(listener); } },
    document, location, crypto: webcrypto, performance,
    setTimeout: callback => reconnect.push(callback),
    browser: { runtime: {
      connectNative,
      onMessage: { addListener() {} },
      async sendNativeMessage(app, message) { nativeMessages.push({ app, ...JSON.parse(message) }); },
    } },
    pagePrivacy: {
      sensitive: () => false, declaredAutocomplete: () => ['one-time-code'], referencedLabels: () => [],
      plain: value => value ?? '', ownerDocument: node => node.ownerDocument, safeUrl: value => value,
    },
    lemmaPageInput: { retire() {}, describeSecureTarget: () => ({ type: 'text', rect: bounds }) },
    lemmaPageMap: {
      currentTarget: () => ({ node: field, snapshotId: 'read', frames: [] }),
      parentOf: () => null, viewportRect: () => bounds, viewport: () => ({}), redactionSecrets: () => [], retire() {},
    },
    lemmaPageCapture: { clear() {} },
    lemmaNativeRenderer: () => 'a1111111-b222-4333-a444-b55555555555',
    lemmaNativePageRetirement: () => true,
    lemmaNativeEditor(_elements, _documents, nonce, digit, authorize) {
      if (digit === undefined) return nonce;
      if (authorize() !== true) return false;
      field.value += digit;
      assert.equal(nativeWriteObserved(), true);
      afterWrite();
      return true;
    },
    lemmaNativeCodeReceipt(_route, _owners, _digit, edit, observed) {
      nativeWriteObserved = observed;
      return edit();
    },
  });
  for (const script of [fields, input, bridge]) runInContext(script, context);
  return {
    ports, field, nativeMessages,
    reconnect() { reconnect.shift()(); },
    hide(isTrusted) { for (const listener of pagehide) listener({ isTrusted }); },
    duringNativeEdit(callback) { afterWrite = callback; },
    prepare() {
      const result = ports[0].send('prepare', { kind: 'code', ref: 'e1', snapshot: 'read' }).reply();
      assert.equal(result.ok, true);
      return result.data;
    },
  };
}

test('the original document reconnects and clears the exact ticket after its admitted edit settles', async () => {
  const page = renderer();
  const source = page.ports[0];
  assert.ok(source.messages.every(message => message.event !== 'secure-document'));
  const { ticket, secureDocument } = page.prepare();
  assert.match(secureDocument, /^[0-9a-f-]{36}$/);
  assert.equal(source.send('start', { ticket, count: 4 }).reply().data, true);
  const nonce = randomUUID();
  assert.equal(source.send('prove', { ticket, nonce, index: 0 }).reply().data.nonce, nonce);

  let lostRecovery;
  let recovered;
  page.duringNativeEdit(() => {
    source.disconnect();
    page.reconnect();
    const replacement = page.ports[1];
    assert.deepEqual(replacement.messages.find(message => message.event === 'secure-document'), {
      event: 'secure-document', secureDocument,
    });
    assert.equal(replacement.send('current', { ticket }).reply().data, null);
    assert.equal(replacement.send('clear', { ticket: ticket + 1 }).reply().data, null);
    lostRecovery = replacement.send('clear', { ticket });
    assert.equal(lostRecovery.reply(), undefined);
    replacement.disconnect();
    page.reconnect();
    const finalPort = page.ports[2];
    assert.equal(finalPort.messages.find(message => message.event === 'secure-document').secureDocument, secureDocument);
    recovered = finalPort.send('clear', { ticket });
    assert.equal(recovered.reply(), undefined);
  });

  const original = source.send('commit', { ticket, nonce, index: 0, digit: 5, budgetMillis: 1_200 });
  assert.equal(page.field.value, '5');
  assert.equal(original.reply(), undefined);
  await lostRecovery.sent;
  assert.equal(lostRecovery.reply(), undefined);
  await recovered.sent;
  assert.equal(recovered.reply().ok, true);
  assert.equal(recovered.reply().data, true);
});

test('a different document at the same URL has a separate retirement identity', () => {
  const original = renderer().prepare();
  const replacement = renderer();
  assert.ok(replacement.ports[0].messages.every(message => message.event !== 'secure-document'));
  const another = replacement.prepare();
  assert.equal(another.ticket, original.ticket);
  assert.notEqual(another.secureDocument, original.secureDocument);
});

test('a replacement dropped before clear can reconnect and settle the original edit', async () => {
  const page = renderer();
  const source = page.ports[0];
  const { ticket, secureDocument } = page.prepare();
  assert.equal(source.send('start', { ticket, count: 4 }).reply().data, true);
  const nonce = randomUUID();
  assert.equal(source.send('prove', { ticket, nonce, index: 0 }).reply().data.nonce, nonce);
  let retired;
  page.duringNativeEdit(() => {
    source.disconnect();
    // Neither replacement receives a request before its transport drops.
    for (let index = 1; index <= 2; index++) {
      page.reconnect();
      const replacement = page.ports[index];
      assert.equal(replacement.messages.find(message => message.event === 'secure-document').secureDocument, secureDocument);
      replacement.disconnect();
    }
    page.reconnect();
    retired = page.ports[3].send('clear', { ticket });
    assert.equal(retired.reply(), undefined, 'the clear waits for the original native edit');
  });
  const original = source.send('commit', { ticket, nonce, index: 0, digit: 5, budgetMillis: 1_200 });
  assert.equal(page.field.value, '5');
  assert.equal(original.reply(), undefined);
  assert.ok(retired, 'a replacement must receive the original ticket after the earlier reconnects drop');
  await retired.sent;
  assert.equal(retired.reply().ok, true);
  assert.equal(retired.reply().data, true);
});

test('the hiding original sandbox settles its ticket even when its port cannot carry the receipt', async () => {
  for (const disconnected of [true, false]) {
    const page = renderer();
    const source = page.ports[0];
    const { ticket, secureDocument } = page.prepare();
    assert.equal(source.send('start', { ticket, count: 4 }).reply().data, true);
    const nonce = randomUUID();
    assert.equal(source.send('prove', { ticket, nonce, index: 0 }).reply().data.nonce, nonce);
    page.duringNativeEdit(() => {
      page.hide(false);
      assert.equal(source.send('current', { ticket }).reply().data, true);
      if (disconnected) source.disconnect();
      else source.silentlyDropMessages();
      page.hide(true);
      assert.deepEqual(page.nativeMessages, []);
      if (disconnected) page.reconnect();
      assert.equal(page.ports.length, 1);
    });

    const original = source.send('commit', { ticket, nonce, index: 0, digit: 5, budgetMillis: 1_200 });
    await original.sent;
    assert.equal(original.reply(), undefined);
    assert.deepEqual(page.nativeMessages, [{
      app: 'lemma.page_map', event: 'secure-document-retired', secureDocument, ticket,
    }]);
  }
});

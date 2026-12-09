// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import vm from 'node:vm';
import { bridge } from '../guard/test-bridge.mjs';

const script = await readFile(new URL('../../lookups/src/document-reader/assets/lemma-provenance-peer/peer.js',
  import.meta.url), 'utf8');
const url = 'https://images.example.com/harbour.jpg';

function observer(native) {
  let before, beforeSend, received;
  const browser = { webRequest: {
    onBeforeRequest: { addListener: listener => { before = listener; } },
    onCompleted: { addListener() {} }, onErrorOccurred: { addListener() {} },
    onBeforeSendHeaders: { addListener: listener => { beforeSend = listener; } },
    onHeadersReceived: { addListener: listener => { received = listener; } },
  }, runtime: { sendNativeMessage: native } };
  vm.runInNewContext(script, { browser });
  return { before, beforeSend, received };
}

test('an image GET is anonymous and BF3-audited before the peer observer inspects response headers', async () => {
  const guard = bridge(() => assert.fail('a read-only document never asks to write'));
  const details = { url, method: 'GET', requestId: '41', tabId: 1, type: 'main_frame' };
  await guard.configure('read-document', { document: url });
  assert.deepEqual(await guard.request({ ...details, method: 'HEAD' }), { cancel: true });
  assert.deepEqual(await guard.request(details), { cancel: false });
  const messages = [];
  const peer = observer(async (app, data) => {
    assert.equal(app, 'lemma_provenance_peer');
    assert.equal(guard.audits().at(-1).reason, 'lookup-document');
    if (data.phase === 'begin') return { attempt: 'fixture-read' };
    messages.push(JSON.parse(JSON.stringify(data)));
    return { acceptDocument: false };
  });
  assert.equal((await peer.before(details)).cancel, false);
  const headers = ['Cookie', 'Authorization', 'Proxy-Authorization', 'Referer', 'Accept'].map(name =>
    ({ name, value: 'fixture' }));
  assert.equal(peer.beforeSend({ ...details, requestHeaders: headers }).requestHeaders[0].name, 'Accept');
  assert.equal(peer.beforeSend({ ...details, requestHeaders: headers }).requestHeaders.length, 1);
  const response = { ...details, ip: '93.184.216.34', statusCode: 200, fromCache: false,
    responseHeaders: [{ name: 'Content-Type', value: 'image/JPEG; fixture=1' }] };
  assert.equal((await peer.received(response)).cancel, true);
  assert.deepEqual(await guard.headers(response), { cancel: true });
  assert.deepEqual(messages, [{ phase: 'headers', requestId: '41', attempt: 'fixture-read', url, ip: response.ip, method: 'GET', status: 200, cached: false, mime: 'image/jpeg' }]);
});

test('publisher response requires affirmative native peer proof and coherent live response metadata', async () => {
  const response = { url: 'https://creator.example.com/harbour', method: 'GET', ip: '93.184.216.34',
    statusCode: 200, fromCache: false, responseHeaders: [{ name: 'content-type', value: 'text/html' }] };
  const peer = observer(async (_app, info) => info.phase === 'begin' ? { attempt: 'creator-read' } :
    { acceptDocument: info.ip === response.ip && info.mime === 'text/html' && !info.cached });
  let id = 0;
  async function check(changes) {
    const next = { ...response, requestId: String(++id), ...changes };
    assert.equal((await peer.before(next)).cancel, false);
    return (await peer.received(next)).cancel;
  }
  assert.equal(await check({}), false);
  assert.equal(await check({ ip: '127.0.0.1' }), true);
  assert.equal(await check({ fromCache: true }), true);
  assert.equal(await check({ fromCache: undefined }), true);
  assert.equal(await check({ responseHeaders: [...response.responseHeaders,
    { name: 'Content-Type', value: 'image/png' }] }), true);
  assert.equal((await peer.received({ ...response, requestId: String(id) })).cancel, true, 'a proof cannot be replayed');
  const absent = observer(async () => { throw new Error('owner stopped'); });
  assert.equal((await absent.before(response)).cancel, true);
  assert.equal((await absent.received(response)).cancel, true);
});

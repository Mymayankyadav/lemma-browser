// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { bridge } from '../guard/test-bridge.mjs';

const site = 'https://catalogue.test';
const document = site + '/search?q=paper';
function details(path, { method = 'GET', id = '1', type = 'main_frame' } = {}) {
  return { url: new URL(path, site).href, method, requestId: id, type, tabId: 1 };
}

test('lookup mode admits one GET document and refuses the state-changing link and all secondary traffic', async () => {
  const guard = bridge(() => assert.fail('no rule result may loosen lookup mode'));
  await guard.configure('read-document', { document });
  for (const method of ['POST', 'PUT', 'DELETE', 'HEAD', 'OPTIONS']) {
    assert.deepEqual(await guard.request(details(document, { method })), { cancel: true });
    assert.equal(guard.audits().at(-1).reason, 'lookup-method');
  }
  for (const [target, type] of [
    ['/cart/add?id=5', 'main_frame'],
    ['/search?q=other', 'main_frame'],
    ['https://other.test/search?q=paper', 'main_frame'],
    [document, 'sub_frame'],
    [document, 'xmlhttprequest'],
    ['/pixel', 'image'],
  ]) {
    assert.deepEqual(await guard.request(details(target, { type })), { cancel: true });
    assert.equal(guard.audits().at(-1).reason, 'lookup-destination');
  }
  assert.deepEqual(await guard.request(details(document)), { cancel: false });
  assert.equal(guard.audits().at(-1).reason, 'lookup-document');
  assert.deepEqual(await guard.request(details(document, { id: '2' })), { cancel: true });
  assert.deepEqual(await guard.request(details('/catalogue/book-5', { id: '3' })), { cancel: true });
  await guard.configure('read-document', { document: site + '/catalogue/book-5' });
  assert.deepEqual(await guard.request(details('/catalogue/book-5', { id: '4' })), { cancel: false });
  assert.equal(guard.holds.length, 0);
});

test('only HTML arrives at the reader, with scripts, form posts and page refresh disabled', async () => {
  const guard = bridge(() => assert.fail('lookup never asks for permission to write'));
  await guard.configure('read-document', { document });
  assert.deepEqual(await guard.request(details(document)), { cancel: false });
  const html = [{ name: 'Content-Type', value: 'text/html; charset=utf-8' }];
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 302, responseHeaders: html }), { cancel: true });
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 200, responseHeaders: [] }), { cancel: true });
  const result = guard.headers({
    requestId: '1',
    statusCode: 200,
    responseHeaders: [...html, { name: 'Refresh', value: '1; url=/cart/add?id=5' }],
  });
  assert.equal(result.responseHeaders.some(header => header.name === 'Refresh'), false);
  const csp = result.responseHeaders.find(header => header.name === 'Content-Security-Policy').value;
  for (const directive of ["default-src 'none'", "script-src 'none'", "form-action 'none'", "base-uri 'none'"]) {
    assert.ok(csp.includes(directive), directive);
  }
  await guard.configure('stopped');
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 200, responseHeaders: html }), { cancel: true });
});

test('command schema closes the request shape around open and a returned-link token', async () => {
  const schema = JSON.parse(await readFile(new URL('../../lookups/lookup-command.schema.json', import.meta.url)));
  const variants = Object.fromEntries(schema.oneOf.map(variant => [variant.properties.action.const, variant]));
  assert.deepEqual(Object.keys(variants), ['open', 'follow']);
  assert.equal(variants.open.additionalProperties, false);
  assert.equal(variants.follow.additionalProperties, false);
  assert.deepEqual(variants.open.required.sort(), ['action', 'arguments']);
  assert.deepEqual(variants.follow.required.sort(), ['action', 'link']);
  assert.deepEqual(Object.keys(variants.follow.properties).sort(), ['action', 'link']);
  assert.equal(variants.open.properties.arguments.additionalProperties.type, 'string');
  assert.doesNotMatch(JSON.stringify(schema), /"click"|"type"\s*:\s*"command"|"script"|"code"/);
});

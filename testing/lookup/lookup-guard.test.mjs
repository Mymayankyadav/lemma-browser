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
  const setCookie = { name: 'Set-Cookie', value: 'catalogue=fixture' };
  const outgoing = [{ name: 'Cookie', value: 'catalogue=fixture' }];
  assert.equal(guard.sendHeaders({ ...details(document), requestHeaders: outgoing }), undefined);
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 302, responseHeaders: html }), { cancel: true });
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 200, responseHeaders: [] }), { cancel: true });
  const result = guard.headers({
    requestId: '1',
    statusCode: 200,
    responseHeaders: [...html, setCookie, { name: 'Refresh', value: '1; url=/cart/add?id=5' }],
  });
  assert.ok(result.responseHeaders.includes(setCookie));
  assert.equal(result.responseHeaders.some(header => header.name === 'Refresh'), false);
  const csp = result.responseHeaders.find(header => header.name === 'Content-Security-Policy').value;
  for (const directive of ["default-src 'none'", "script-src 'none'", "form-action 'none'", "base-uri 'none'"]) {
    assert.ok(csp.includes(directive), directive);
  }
  await guard.configure('stopped');
  assert.deepEqual(await guard.headers({ requestId: '1', statusCode: 200, responseHeaders: html }), { cancel: true });
});

const lensStart = 'https://lens.google.com/uploadbyurl?url=https%3A%2F%2Fimages.example.com%2Fharbour.jpg';
const lensRoute = 'https://www.google.com/search';
const lensResult = lensRoute + '?udm=26&request=fixture';
function redirectResponse(url, location, statusCode = 302) {
  return {
    url, requestId: '1', statusCode,
    responseHeaders: [{ name: 'Location', value: location }],
  };
}

test('lookup follows only the returned GET on the configured origin and path, once in the same navigation', async () => {
  const guard = bridge(message => {
    assert.equal(message.action, 'lookup-redirect');
    assert.equal(message.document, lensResult);
    return { id: message.id, epoch: message.epoch, decision: 'allow' };
  });
  await guard.configure('read-document', { document: lensStart, redirectRoute: lensRoute, omitCookies: true });
  assert.deepEqual(await guard.request(details(lensStart)), { cancel: false });
  const accept = { name: 'Accept', value: 'text/html' };
  const initial = [accept, { name: 'Cookie', value: 'prior=synthetic' }];
  const sentInitially = guard.sendHeaders({ ...details(lensStart), requestHeaders: initial });
  assert.deepEqual(sentInitially?.requestHeaders ?? initial, [accept]);
  assert.deepEqual(await guard.request(details(lensResult)), { cancel: true });
  const redirect = redirectResponse(lensStart, lensResult);
  const location = redirect.responseHeaders[0];
  const setCookie = { name: 'Set-Cookie', value: 'lens=synthetic; Domain=google.com; Path=/; Secure; HttpOnly' };
  redirect.responseHeaders.push(setCookie, { name: 'set-cookie', value: 'second=synthetic; Domain=google.com' });
  const admitted = await guard.headers(redirect);
  assert.deepEqual(admitted?.responseHeaders ?? redirect.responseHeaders, [location]);
  for (const other of [
    details(lensRoute + '?udm=26&request=different'),
    details(lensResult, { id: '2' }), details(lensResult, { type: 'sub_frame' }),
    details(lensResult, { method: 'POST' }), { ...details(lensResult), tabId: 2 },
  ]) assert.deepEqual(await guard.request(other), { cancel: true });
  assert.equal(guard.holds.length, 0);
  assert.deepEqual(await guard.request(details(lensResult)), { cancel: false });
  const outgoing = [accept, { name: 'cOoKiE', value: 'lens=synthetic; second=synthetic' }];
  const sent = guard.sendHeaders({ ...details(lensResult), requestHeaders: outgoing });
  assert.deepEqual(sent?.requestHeaders ?? outgoing, [accept]);
  const result = await guard.headers({
    ...details(lensResult), statusCode: 200,
    responseHeaders: [{ name: 'Content-Type', value: 'text/html' }, setCookie],
  });
  assert.equal(result.responseHeaders.some(h => h.name.toLowerCase() === 'set-cookie'), false);
  assert.equal(guard.holds.length, 1);
  assert.deepEqual(guard.audits().filter(a => a.allow).map(a => [a.method, a.destination, a.reason]), [
    ['GET', 'https://lens.google.com', 'lookup-document'], ['GET', 'https://www.google.com', 'lookup-redirect'],
  ]);
  assert.deepEqual(await guard.headers(redirectResponse(lensResult, lensRoute + '?again')), { cancel: true });
  assert.deepEqual(await guard.request(details(lensResult)), { cancel: true });
});

test('lookup denies undeclared redirects and revocation before the redirected GET', async () => {
  let permitted = true;
  const guard = bridge(message => {
    const allowed = permitted && new URL(message.document).searchParams.get('udm') === '26';
    return { id: message.id, epoch: message.epoch, decision: allowed ? 'allow' : 'block' };
  });
  async function start() {
    await guard.configure('read-document', { document: lensStart, redirectRoute: lensRoute });
    assert.deepEqual(await guard.request(details(lensStart)), { cancel: false });
  }
  for (const target of [
    'https://www.google.com/other', 'https://www.google.com/search/extra', 'https://other.example.com/search',
    'https://www.google.com:444/search', 'http://www.google.com/search', 'https://user@www.google.com/search',
    'https://www.google.com/search#section', '',
  ]) {
    await start();
    assert.deepEqual(await guard.headers(redirectResponse(lensStart, target)), { cancel: true });
    assert.deepEqual(await guard.request(details(lensResult)), { cancel: true });
  }
  await guard.configure('read-document', { document: lensStart });
  assert.deepEqual(await guard.request(details(lensStart)), { cancel: false });
  assert.deepEqual(await guard.headers(redirectResponse(lensStart, lensResult)), { cancel: true });
  await start();
  assert.deepEqual(await guard.headers(redirectResponse(lensStart, lensResult, 304)), { cancel: true });
  await start();
  const duplicate = redirectResponse(lensStart, lensResult);
  duplicate.responseHeaders.push({ name: 'Location', value: 'https://other.example.com/search' });
  assert.deepEqual(await guard.headers(duplicate), { cancel: true });
  assert.equal(guard.holds.length, 0);
  await start();
  const wrongQuery = lensRoute + '?udm=2&request=fixture';
  assert.equal(await guard.headers(redirectResponse(lensStart, wrongQuery)), undefined);
  assert.deepEqual(await guard.request(details(wrongQuery)), { cancel: true });
  assert.equal(guard.holds.at(-1).document, wrongQuery);
  await start();
  assert.equal(await guard.headers(redirectResponse(lensStart, lensResult)), undefined);
  permitted = false;
  assert.deepEqual(await guard.request(details(lensResult)), { cancel: true });
  assert.equal(guard.audits().at(-1).reason, 'rule-block');
  assert.equal(guard.audits().some(a => a.allow && a.destination === 'https://www.google.com'), false);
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

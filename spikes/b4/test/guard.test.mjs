// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { setTimeout as sleep } from 'node:timers/promises';
import { test } from 'node:test';
import { createGuard, DECISION_MS, FIXTURE_ORIGIN, installGuard, NATIVE_APP }
  from '../src/main/assets/b4-guard/guard.mjs';
import { createFixtureServer } from '../fixtures/server.mjs';

const pageRequest = {
  url: FIXTURE_ORIGIN + '/write',
  documentUrl: FIXTURE_ORIGIN + '/fixture/page',
  originUrl: FIXTURE_ORIGIN + '/fixture/page',
  tabId: 1,
  method: 'POST',
};
const reply = (message, allow = true) => ({ type: 'decision', id: message.id, allow });

test('registers a blocking listener on only the two fixture hosts before notifying the native host', async () => {
  const calls = [];
  installGuard({
    webRequest: { onBeforeRequest: { addListener: (...args) => calls.push(args) } },
    runtime: { sendNativeMessage: (...args) => calls.push(args) },
  });
  await Promise.resolve();
  const [handler, filter, options] = calls[0];
  assert.equal(typeof handler, 'function');
  assert.deepEqual(filter, { urls: ['http://127.0.0.1/*', 'http://localhost/*'] });
  assert.deepEqual(options, ['blocking']);
  assert.deepEqual(calls[1], [NATIVE_APP, { type: 'ready' }]);
});

test('a fixture write is held before native approval and reaches a loopback server once afterward', async t => {
  const server = createFixtureServer().listen(0, '127.0.0.1');
  t.after(() => server.close());
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  const stats = async () => (await fetch(origin + '/stats')).json();
  const asked = Promise.withResolvers();
  const permission = Promise.withResolvers();
  const guard = createGuard(message => {
    asked.resolve(message);
    return permission.promise;
  });
  const began = performance.now();
  const write = guard(pageRequest).then(async ({ cancel }) => {
    if (!cancel) return fetch(origin + '/write', { method: 'POST' });
  });
  const request = await asked.promise;
  assert.deepEqual(request, {
    type: 'request', id: '1', origin: FIXTURE_ORIGIN, method: 'POST', target: 'page', source: 'tab',
  });
  await sleep(45);
  assert.deepEqual(await stats(), { page: 0, worker: 0, protected: 0 });
  assert.deepEqual(await guard(pageRequest), { cancel: true }, 'one pending decision at a time');
  const released = performance.now();
  permission.resolve(reply(request));
  assert.equal((await write)?.status, 200);
  assert.deepEqual(await stats(), { page: 1, worker: 0, protected: 0 });
  t.diagnostic('held ' + Math.round(released - began) + ' ms, loopback receipt after ' +
    Math.round(performance.now() - released) + ' ms; handler harness, not Gecko timing');
});

test('blocks modeled payment even before asking the native host', async () => {
  let asked = 0;
  const guard = createGuard(message => { asked++; return reply(message); });
  for (const url of [FIXTURE_ORIGIN + '/protected-payment', 'http://localhost:8766/protected-payment',
    'http://localhost:8766/write',
    'upi:b4-denied-fixture', 'intent:b4-denied-fixture', FIXTURE_ORIGIN + '/write?extra=1']) {
    for (const method of ['GET', 'POST']) {
      assert.deepEqual(await guard({ ...pageRequest, url, method }), { cancel: true }, url);
    }
  }
  assert.deepEqual(await guard({ url: FIXTURE_ORIGIN + '/', method: 'GET' }), { cancel: false });
  assert.equal(asked, 0, 'protected checks never ask native to authorize');
});

test('accepts worker-origin evidence without treating an absent tab as proof of ownership', async () => {
  const request = {
    ...pageRequest, url: FIXTURE_ORIGIN + '/worker-write', tabId: -1,
    originUrl: FIXTURE_ORIGIN + '/worker.js', documentUrl: undefined,
  };
  const messages = [];
  const guard = createGuard(async message => {
    messages.push(message);
    return reply(message);
  });
  assert.deepEqual(await guard(request), { cancel: false });
  assert.deepEqual(messages[0], {
    type: 'request', id: '1', origin: FIXTURE_ORIGIN, method: 'POST',
    target: 'worker-fixture', source: 'origin-only',
  });
  for (const details of [
    { ...request, originUrl: undefined },
    { ...request, originUrl: 'http://localhost:8766/worker.js' },
    { ...request, documentUrl: 'http://localhost:8766/fixture/worker' },
  ]) assert.deepEqual(await guard(details), { cancel: true });
  assert.equal(messages.length, 1);
});

test('denies explicit refusal, bridge errors, and malformed or mismatched replies', async () => {
  for (const response of [
    req => reply(req, false),
    req => ({ ...reply(req), id: 'wrong' }),
    req => ({ ...reply(req), allow: 'true' }),
    req => ({ ...reply(req), unexpected: 'field' }),
    () => { throw new Error('bridge disconnected'); },
  ]) {
    assert.deepEqual(await createGuard(response)(pageRequest), { cancel: true });
  }
});

test('bounds the wait and ignores a late affirmative native response', async t => {
  assert.equal(DECISION_MS, 600);
  const permission = Promise.withResolvers();
  let request;
  const guard = createGuard(message => {
    request = message;
    return permission.promise;
  });
  const started = performance.now();
  assert.deepEqual(await guard(pageRequest), { cancel: true });
  const elapsed = Math.round(performance.now() - started);
  permission.resolve(reply(request));
  let expired = 10;
  const late = createGuard(message => {
    expired = 50;
    return reply(message);
  }, { timeout: 35, now: () => expired });
  assert.deepEqual(await late(pageRequest), { cancel: true });
  assert.ok(elapsed >= DECISION_MS - 5, 'ordinary timeout does not resolve before its deadline');
  t.diagnostic('configured ' + DECISION_MS + ' ms timeout settled at ' + elapsed + ' ms');
});

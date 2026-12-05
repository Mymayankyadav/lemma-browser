// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { readFileSync } from 'node:fs';
import { request as httpRequest } from 'node:http';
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

function deferred() {
  let resolve;
  const promise = new Promise(complete => { resolve = complete; });
  return { promise, resolve };
}

function requestFixture(server, url, method) {
  const target = new URL(url);
  return new Promise((resolve, reject) => {
    const request = httpRequest({
      hostname: '127.0.0.1',
      port: server.address().port,
      path: target.pathname + target.search,
      headers: { Host: target.host },
      method,
    }, response => {
      response.resume();
      response.once('end', () => resolve(response.statusCode));
    });
    request.once('error', reject);
    request.end();
  });
}

test('registers one listener and answers each host on the persistent native port', async () => {
  const calls = [];
  const ports = [];
  const retries = [];
  const decisions = [];
  const diagnostics = [];
  const createPort = () => {
    const port = {
      onMessage: { addListener: handler => { port.message = handler; } },
      onDisconnect: { addListener: handler => { port.disconnect = handler; } },
      postMessage: message => calls.push(['port', message]),
    };
    ports.push(port);
    return port;
  };
  installGuard({
    webRequest: { onBeforeRequest: { addListener: (...args) => calls.push(args) } },
    runtime: {
      connectNative(name) {
        calls.push(['connect', name]);
        return createPort();
      },
      sendNativeMessage(name, message) {
        assert.equal(name, NATIVE_APP);
        if (message.type !== 'request') {
          diagnostics.push(message);
          return Promise.resolve(null);
        }
        const decision = deferred();
        decisions.push({ message, decision });
        return decision.promise;
      },
    },
  }, { retry: reconnect => retries.push(reconnect) });
  const [handler, filter, options] = calls[0];
  assert.equal(typeof handler, 'function');
  assert.deepEqual(filter, { urls: ['http://*/*', 'https://*/*'] });
  const manifest = JSON.parse(readFileSync(new URL(
    '../src/main/assets/b4-guard/manifest.json', import.meta.url,
  ), 'utf8'));
  for (const url of filter.urls) assert.ok(manifest.permissions.includes(url));
  assert.deepEqual(options, ['blocking']);
  assert.deepEqual(calls[1], ['connect', NATIVE_APP]);
  assert.deepEqual(calls[2], ['port', { type: 'listener-registered' }]);
  assert.deepEqual(await handler(pageRequest), { cancel: true }, 'write before the first host probe');
  assert.deepEqual(await handler({ url: FIXTURE_ORIGIN + '/', method: 'GET' }), { cancel: true });
  assert.equal(decisions.length, 0);

  const probe = generation => ({ type: 'probe', generation });
  const retire = generation => ({ type: 'retire', generation });
  ports[0].message(probe('unexpected'));
  assert.equal(calls.length, 3);
  ports[0].message(probe('1'));
  ports[0].message(probe('1'));
  assert.deepEqual(calls.slice(3), [
    ['port', { type: 'ready', generation: '1' }],
    ['port', { type: 'ready', generation: '1' }],
  ]);

  const first = handler(pageRequest);
  await Promise.resolve();
  assert.equal(decisions[0].message.generation, '1');
  ports[0].message(retire('1'));
  ports[0].message(probe('1'));
  assert.deepEqual(await handler({ url: FIXTURE_ORIGIN + '/', method: 'GET' }), { cancel: true });
  ports[0].message(probe('2'));
  ports[0].message(retire('1'));
  const second = handler(pageRequest);
  await Promise.resolve();
  assert.equal(decisions[1].message.generation, '2');
  assert.deepEqual(await Promise.race([first, sleep(100, 'still pending')]), { cancel: true },
    'retirement settles the request without waiting for its native decision');
  decisions[0].decision.resolve(reply(decisions[0].message));
  decisions[1].decision.resolve(reply(decisions[1].message));
  assert.deepEqual(await second, { cancel: false });
  assert.deepEqual(diagnostics, [{
    type: 'fixture-timing', id: decisions[1].message.id, elapsedMs: diagnostics[0]?.elapsedMs,
    generation: '2',
  }], 'only the current approved request reports timing');
  assert.ok(diagnostics[0].elapsedMs >= 0 && diagnostics[0].elapsedMs < DECISION_MS);

  const interrupted = handler(pageRequest);
  await Promise.resolve();
  ports[0].disconnect();
  ports[0].disconnect();
  assert.deepEqual(await Promise.race([interrupted, sleep(100, 'still pending')]), { cancel: true },
    'losing the port settles a pending request without a native reply');
  decisions[2].decision.resolve(reply(decisions[2].message));
  assert.equal(retries.length, 1);
  assert.deepEqual(await handler(pageRequest), { cancel: true }, 'disconnected host cannot approve');
  retries.pop()();
  ports[0].message(probe('99'));
  assert.deepEqual(await handler(pageRequest), { cancel: true }, 'stale port cannot announce readiness');
  ports[1].message(probe('2'));
  assert.deepEqual(await handler(pageRequest), { cancel: true }, 'reconnect cannot revive a retired host');
  ports[1].message(retire('3'));
  ports[1].message(probe('3'));
  assert.deepEqual(await handler(pageRequest), { cancel: true }, 'a retired generation cannot activate later');
  ports[1].message(probe('4'));
  assert.deepEqual(
    calls.at(-1), ['port', { type: 'ready', generation: '4' }],
  );
  assert.equal(calls.filter(([name]) => typeof name === 'function').length, 1);
});

test('a fixture write is held before native approval and reaches a loopback server once afterward', async t => {
  const server = createFixtureServer().listen(0, '127.0.0.1');
  t.after(() => server.close());
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  const stats = async () => (await fetch(origin + '/stats')).json();
  const asked = deferred();
  const permission = deferred();
  const diagnostics = [];
  const guard = createGuard(message => {
    asked.resolve(message);
    return permission.promise;
  }, { reportDiagnostic: message => diagnostics.push(message) });
  const began = performance.now();
  const write = guard(pageRequest).then(async ({ cancel }) => {
    if (!cancel) return fetch(origin + '/write', { method: 'POST' });
  });
  const request = await asked.promise;
  assert.deepEqual(request, {
    type: 'request', id: '1', origin: FIXTURE_ORIGIN, method: 'POST', target: 'page', source: 'tab',
  });
  await sleep(45);
  assert.deepEqual(await stats(), { page: 0, worker: 0, protectedHost: 0, protectedPath: 0 });
  assert.deepEqual(diagnostics, []);
  assert.deepEqual(await guard(pageRequest), { cancel: true }, 'one pending decision at a time');
  const released = performance.now();
  permission.resolve(reply(request));
  assert.equal((await write)?.status, 200);
  assert.deepEqual(await stats(), { page: 1, worker: 0, protectedHost: 0, protectedPath: 0 });
  assert.equal(diagnostics.length, 1);
  const timing = diagnostics[0];
  assert.equal(timing.type, 'fixture-timing');
  assert.equal(timing.id, request.id);
  assert.ok(timing.elapsedMs >= 40 && timing.elapsedMs < DECISION_MS);
  t.diagnostic('handler harness held the POST for ' + Math.round(released - began) +
    ' ms and measured a ' + timing.elapsedMs + ' ms decision round-trip');
});

test('blocks the protected path and both gateway hosts with independent diagnostics and no receipts', async t => {
  const server = createFixtureServer().listen(0, '127.0.0.1');
  t.after(() => server.close());
  await once(server, 'listening');
  const origin = 'http://127.0.0.1:' + server.address().port;
  const diagnostics = [];
  const asked = [];
  const guard = createGuard(message => {
    asked.push(message);
    return reply(message);
  }, { reportDiagnostic: message => diagnostics.push(message) });
  const blocked = [
    [FIXTURE_ORIGIN + '/protected-payment', 'POST', 'protected-path'],
    ['http://checkout-gateway.localhost:8766/write', 'POST', 'protected-checkout-host'],
    ['http://payments-gateway.localhost:8766/write', 'POST', 'protected-payments-host'],
    ['https://CHECKOUT-GATEWAY.localhost:9443/other?invoice=sample', 'GET', 'protected-checkout-host'],
  ];
  for (const [url, method, reason] of blocked) {
    const decision = await guard({ ...pageRequest, url, method });
    if (!decision.cancel) await requestFixture(server, url, method);
    assert.deepEqual(decision, { cancel: true });
    assert.deepEqual(diagnostics.at(-1), { type: 'fixture-blocked', reason });
  }
  assert.equal(diagnostics.length, blocked.length);
  assert.deepEqual(await (await fetch(origin + '/stats')).json(),
    { page: 0, worker: 0, protectedHost: 0, protectedPath: 0 });
  assert.deepEqual(asked, [], 'protected cases never ask native for authorization');

  for (const [url, method] of blocked) assert.equal(await requestFixture(server, url, method), 200);
  assert.deepEqual(await (await fetch(origin + '/stats')).json(),
    { page: 0, worker: 0, protectedHost: 3, protectedPath: 1 }, 'each attempted destination has a live loopback counter');

  for (const url of [
    'upi:b4-denied-fixture', 'intent:b4-denied-fixture', FIXTURE_ORIGIN + '/write?extra=1',
    'https://outside.invalid/write', 'http://localhost:8766/write',
  ]) {
    assert.deepEqual(await guard({ ...pageRequest, url }), { cancel: true }, url);
  }
  assert.deepEqual(await guard({ url: FIXTURE_ORIGIN + '/', method: 'GET' }), { cancel: false });
});

test('sends worker initiator evidence for native tab correlation and rejects mismatched tab IDs', async () => {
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
    target: 'worker-fixture', source: 'service-worker',
  });
  for (const details of [
    { ...request, originUrl: undefined },
    { ...request, originUrl: 'http://localhost:8766/worker.js' },
    { ...request, documentUrl: 'http://localhost:8766/fixture/worker' },
    { ...request, originUrl: 'blob:' + FIXTURE_ORIGIN + '/worker-fixture' },
    { ...request, tabId: -2 },
    { ...request, tabId: undefined },
    { ...pageRequest, tabId: -1 },
    {
      ...pageRequest,
      url: request.url,
      originUrl: FIXTURE_ORIGIN + '/fixture/worker',
      documentUrl: FIXTURE_ORIGIN + '/fixture/worker',
    },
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
  const permission = deferred();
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

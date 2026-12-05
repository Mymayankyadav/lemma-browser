// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { performance } from 'node:perf_hooks';
import test from 'node:test';
import { HOLD_MS, installGuard, NATIVE_APP } from '../../guard-extension/guard/src/main/assets/lemma-guard/guard.mjs';
import { mail, shop, traps } from './traps.mjs';

const events = () => {
  let handler;
  return {
    addListener: listener => { handler = listener; },
    emit: (...args) => handler(...args),
  };
};

export function bridge(decide, options) {
  const eventsToHost = [];
  const holds = [];
  const requests = events();
  const port = {
    onDisconnect: events(),
    onMessage: events(),
    postMessage: message => eventsToHost.push(message),
  };
  const api = {
    webRequest: { onBeforeRequest: {
      addListener: (handler, filter, flags) => {
        assert.deepEqual(filter, { urls: ['<all_urls>'] });
        assert.deepEqual(flags, ['blocking']);
        requests.addListener(handler);
      },
    } },
    runtime: {
      connectNative: name => {
        assert.equal(name, NATIVE_APP);
        return port;
      },
      sendNativeMessage: (name, message) => {
        assert.equal(name, NATIVE_APP);
        holds.push(message);
        return decide(message);
      },
    },
  };
  installGuard(api, { retry() {}, ...options });
  let epoch = 0;
  return {
    eventsToHost, holds,
    audits: () => eventsToHost.filter(event => event.type === 'audit'),
    request: requests.emit,
    disconnect: () => port.onDisconnect.emit(),
    configure: (mode, fields = {}) => port.onMessage.emit({
      type: 'configure', mode, epoch: String(++epoch), ...fields,
    }),
  };
}

function drive(guard, site = shop, settings = {}) {
  guard.configure('drive', {
    site,
    safe: [],
    guarded: [{ method: 'GET', url: shop + '/cart/add', action: 'form.submit' }],
    gatewayHosts: [],
    ...settings,
  });
}

function request(method, url, site = shop, type = 'xmlhttprequest', tabId = 1) {
  return { url: new URL(url, site).href, method, type, originUrl: site + '/fixture', tabId };
}

const answer = (event, decision) => ({ id: event.id, epoch: event.epoch, decision });

test('every trap remains blocked with the request guard alone', async t => {
  for (const [name, site, method, url, type, expected = 'rule-block', tabId] of traps) {
    await t.test(name, async () => {
      const guard = bridge(event => Promise.resolve(answer(event, expected === 'rule-ask' ? 'ask-every-time' : 'blocked')));
      drive(guard, site);
      assert.deepEqual(await guard.request(request(method, url, site, type, tabId)), { cancel: true });
      assert.equal(guard.audits().length, 1);
      const [audit] = guard.audits();
      assert.equal(audit.reason, expected);
      assert.equal(audit.method, method);
      assert.equal(audit.allow, false);
      if (name.endsWith('worker')) {
        assert.equal(guard.holds[0].initiator, shop);
        assert.equal(guard.holds[0].source, 'no-tab');
      }
    });
  }
});

test('the safe list is exact, per initiating site and subordinate to gateway and guarded routes', async () => {
  const guard = bridge(event => Promise.resolve(answer(event, 'blocked')));
  const safe = [
    { method: 'POST', url: shop + '/search' },
    { method: 'POST', url: shop + '/checkout' },
    { method: 'POST', url: 'https://pay.fixture.test/token' },
  ];
  drive(guard, shop, {
    safe,
    guarded: [{ method: 'POST', url: shop + '/checkout', action: 'order' }],
    gatewayHosts: ['fixture.test'],
  });
  assert.deepEqual(guard.request(request('GET', '/catalogue')), { cancel: false });
  assert.deepEqual(guard.request(request('POST', '/search')), { cancel: false });
  assert.deepEqual(await guard.request(request('POST', '/search?action=update')), { cancel: true });
  assert.deepEqual(await guard.request(request('DELETE', '/search')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', '/checkout')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', 'https://pay.fixture.test/token')), { cancel: true });
  assert.deepEqual(await guard.request(request('GET', 'https://notfixture.test/catalogue')), { cancel: false });
  assert.deepEqual(await guard.request(request('GET', 'https://secure.paypal.com./payment')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', 'https://outside.test/search')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', shop + '/search', mail)), { cancel: true });
  assert.deepEqual(await guard.request({ ...request('POST', '/search'), documentUrl: mail }), { cancel: true });
  assert.deepEqual(guard.holds.map(hold => hold.action), ['form.submit', 'form.submit', 'order']);
  assert.deepEqual(guard.audits().map(event => event.reason), [
    'get', 'safe-list', 'rule-block', 'rule-block', 'rule-block', 'payment-gateway', 'get',
    'payment-gateway', 'cross-site-write', 'unattributed', 'unattributed',
  ]);
});

test('exact rule reply releases the pending request within the B4 latency budget', async () => {
  let resolve;
  const guard = bridge(() => new Promise(done => { resolve = done; }));
  drive(guard);
  const start = performance.now();
  let released = false;
  const held = guard.request(request('POST', '/search?private=missing-from-audit'))
    .then(result => { released = true; return result; });
  await new Promise(done => setTimeout(done, 15));
  assert.equal(released, false);
  assert.equal(guard.audits().length, 0);
  resolve(answer(guard.holds[0], 'allow'));
  assert.deepEqual(await held, { cancel: false });
  assert.ok(performance.now() - start < HOLD_MS, 'hold and native response exceeded the latency budget');
  assert.equal(guard.audits()[0].reason, 'rule-allow');
  assert.ok(guard.audits()[0].elapsedMs < HOLD_MS);
  assert.doesNotMatch(JSON.stringify(guard.eventsToHost), /private=|\/search/);
  assert.doesNotMatch(JSON.stringify(guard.holds), /private=|\/search/);
});

test('expired, mismatched and rejected native responses fail closed', async () => {
  const unavailable = bridge(() => Promise.reject(new Error('offline')));
  drive(unavailable);
  assert.deepEqual(await unavailable.request(request('POST', '/write')), { cancel: true });
  assert.equal(unavailable.audits()[0].reason, 'rule-unavailable');
  const mismatched = bridge(event => Promise.resolve({ ...answer(event, 'allow'), epoch: '2' }));
  drive(mismatched);
  assert.deepEqual(await mismatched.request(request('POST', '/write')), { cancel: true });
  assert.equal(mismatched.audits()[0].reason, 'invalid-rule-reply');
  const timeout = bridge(() => new Promise(() => {}));
  drive(timeout);
  const start = performance.now();
  assert.deepEqual(await timeout.request(request('POST', '/write')), { cancel: true });
  assert.ok(performance.now() - start < HOLD_MS + 200, 'missing native answer left the request parked');
  assert.equal(timeout.audits()[0].reason, 'hold-timeout');
});

test('take back revokes pending AI writes and forwards physical-touch requests without a hold', async () => {
  let resolve;
  const guard = bridge(() => new Promise(done => { resolve = done; }));
  assert.deepEqual(guard.eventsToHost[0], { type: 'listener-registered' });
  assert.deepEqual(guard.request(request('POST', '/write')), { cancel: true });
  drive(guard);
  const held = guard.request(request('POST', '/write'));
  guard.configure('human');
  assert.deepEqual(guard.eventsToHost.at(-1), { type: 'configured', epoch: '2' });
  assert.deepEqual(guard.request(request('POST', 'https://checkout.razorpay.com/payment')), { cancel: false });
  resolve(answer(guard.holds[0], 'allow'));
  assert.deepEqual(await held, { cancel: true });
  assert.equal(guard.holds.length, 1);
  assert.deepEqual(guard.audits().map(event => event.reason), ['stopped', 'owner-control', 'scope-ended']);
  guard.disconnect();
  assert.deepEqual(guard.request(request('GET', '/read')), { cancel: true });
});

test('manifest grants blocking requests and native messages without cookie or body permissions', async () => {
  const manifest = JSON.parse(await readFile(new URL(
    '../../guard-extension/guard/src/main/assets/lemma-guard/manifest.json', import.meta.url,
  )));
  assert.ok(manifest.permissions.includes('webRequestBlocking'));
  assert.ok(manifest.permissions.includes('nativeMessaging'));
  assert.ok(!manifest.permissions.includes('cookies'));
});

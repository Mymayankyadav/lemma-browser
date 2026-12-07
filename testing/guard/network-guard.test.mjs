// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { performance } from 'node:perf_hooks';
import test from 'node:test';
import { HOLD_MS } from '../../guard-extension/guard/src/main/assets/lemma-guard/guard.mjs';
import { mail, shop, traps } from './traps.mjs';

import { auditCheckpoint, auditStorage, bridge } from './test-bridge.mjs';

function drive(guard, site = shop, settings = {}) {
  return guard.configure('drive', {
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
const savedDenials = async storage => Object.values(await storage.get()).filter(value => value?.auditId);

test('every trap remains blocked with the request guard alone', async t => {
  for (const [name, site, method, url, type, expected = 'rule-block', tabId] of traps) {
    await t.test(name, async () => {
      const guard = bridge(event => Promise.resolve(answer(event, expected === 'rule-ask' ? 'ask-every-time' : 'blocked')));
      await drive(guard, site);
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

test('only exact guarded top-level POST forms and DELETE scripts can request an owned vote', async t => {
  for (const [method, type] of [['POST', 'main_frame'], ['DELETE', 'xmlhttprequest']]) {
    const guard = bridge(event => answer(event, 'blocked'));
    t.after(guard.disconnect);
    const details = { ...request(method, '/operation?item=fixture', shop, type), requestId: '42', frameId: 0 };
    const route = { method, url: details.url, action: 'form.submit' };
    await drive(guard, shop, { guarded: [route], ownedWrites: true });
    assert.deepEqual(await guard.request(details), { cancel: true });
    assert.equal(guard.holds.at(-1).type, 'hold-owned');
    assert.equal(guard.holds.at(-1).browserRequestId, details.requestId);
    assert.equal(guard.audits().at(-1).reason, 'rule-block');
    const mismatches = [
      { url: shop + '/operation?item=other' }, { frameId: 2 }, { tabId: -1, frameId: -1 },
      { type: 'sub_frame' }, { originUrl: mail }, { documentUrl: mail },
    ];
    for (const mismatch of mismatches) {
      assert.deepEqual(await guard.request({ ...details, ...mismatch }), { cancel: true });
      assert.equal(guard.holds.at(-1).type, 'hold', JSON.stringify({ method, ...mismatch }));
    }
    const otherRoutes = [shop + '/operation', details.url.replace(new URL(shop).host, new URL(shop).host.toUpperCase())];
    for (const url of otherRoutes) {
      await drive(guard, shop, { guarded: [{ ...route, url }], ownedWrites: true });
      assert.deepEqual(await guard.request(details), { cancel: true });
      assert.equal(guard.holds.at(-1).type, 'hold');
    }
  }
});

test('the safe list is exact, per initiating site and subordinate to gateway and guarded routes', async () => {
  const guard = bridge(event => Promise.resolve(answer(event, 'blocked')));
  const safe = [
    { method: 'POST', url: shop + '/search' },
    { method: 'POST', url: shop + '/checkout' },
    { method: 'POST', url: 'https://pay.fixture.test/token' },
  ];
  await drive(guard, shop, {
    safe,
    guarded: [{ method: 'POST', url: shop + '/checkout', action: 'order' }],
    gatewayHosts: ['fixture.test'],
  });
  assert.deepEqual(await guard.request(request('GET', '/catalogue')), { cancel: false });
  assert.deepEqual(await guard.request(request('POST', '/search')), { cancel: false });
  assert.deepEqual(await guard.request(request('POST', '/search?action=update')), { cancel: true });
  assert.deepEqual(await guard.request(request('DELETE', '/search')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', '/checkout')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', 'https://pay.fixture.test/token')), { cancel: true });
  assert.deepEqual(await guard.request(request('GET', 'https://notfixture.test/catalogue')), { cancel: false });
  assert.deepEqual(await guard.request(request('GET', 'https://secure.paypal.com./payment')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', 'https://outside.test/search')), { cancel: true });
  assert.deepEqual(await guard.request(request('POST', shop + '/search', mail)), { cancel: true });
  assert.deepEqual(await guard.request({ ...request('POST', '/search'), documentUrl: mail }), { cancel: true });
  assert.deepEqual(guard.holds.map(hold => hold.action), [
    'form.submit', 'form.submit', 'order', 'form.submit', 'form.submit', 'form.submit',
  ]);
  assert.deepEqual(guard.audits().map(event => event.reason), [
    'get', 'safe-list', 'rule-block', 'rule-block', 'rule-block', 'payment-gateway', 'get',
    'payment-gateway', 'rule-block', 'unattributed', 'unattributed',
  ]);
});

test('exact rule reply releases the pending request within the B4 latency budget', async () => {
  let resolve;
  const guard = bridge(() => new Promise(done => { resolve = done; }));
  await drive(guard);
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
  await drive(unavailable);
  assert.deepEqual(await unavailable.request(request('POST', '/write')), { cancel: true });
  assert.equal(unavailable.audits()[0].reason, 'rule-unavailable');
  const mismatched = bridge(event => Promise.resolve({ ...answer(event, 'allow'), epoch: '2' }));
  await drive(mismatched);
  assert.deepEqual(await mismatched.request(request('POST', '/write')), { cancel: true });
  assert.equal(mismatched.audits()[0].reason, 'invalid-rule-reply');
  const timeout = bridge(() => new Promise(() => {}));
  await drive(timeout);
  const start = performance.now();
  assert.deepEqual(await timeout.request(request('POST', '/write')), { cancel: true });
  assert.ok(performance.now() - start < HOLD_MS + 200, 'missing native answer left the request parked');
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(timeout.audits()[0].reason, 'hold-timeout');
});

test('an audit failure cancels an otherwise permitted request', async () => {
  const guard = bridge(() => assert.fail('GET has no held rule phase'), { audit: event => ({ id: event.id, epoch: event.epoch, audited: !event.allow }) });
  await drive(guard);
  assert.deepEqual(await guard.request(request('GET', '/catalogue')), { cancel: true });
  assert.equal(guard.audits()[0].reason, 'audit-unavailable');
});

test('a receipt after the request deadline remains a pre-release audit', async () => {
  let acknowledgeRelease;
  const guard = bridge(() => assert.fail('GET has no held rule phase'), {
    audit(event) {
      const reply = { id: event.id, epoch: event.epoch, audited: true };
      if (!event.allow) return reply;
      return new Promise(resolve => { acknowledgeRelease = () => resolve(reply); });
    },
  });
  await drive(guard);
  try {
    assert.deepEqual(await guard.request(request('GET', '/catalogue')), { cancel: true });
    assert.deepEqual(guard.audits().map(event => [event.type, event.reason]), [['audit-denial', 'audit-unavailable']]);
  } finally {
    acknowledgeRelease?.();
  }
  await new Promise(resolve => setImmediate(resolve));
  const [denied, preRelease] = guard.audits();
  assert.equal(preRelease.id, denied.id);
  assert.equal(preRelease.type, 'audit-before-release');
  assert.equal(preRelease.reason, 'get');
});

test('a receipt for a retired scope records why the request was canceled', async () => {
  let acknowledgeRelease;
  const guard = bridge(() => assert.fail('GET has no held rule phase'), {
    audit(event) {
      const reply = { id: event.id, epoch: event.epoch, audited: true };
      if (!event.allow) return reply;
      return new Promise(resolve => { acknowledgeRelease = () => resolve(reply); });
    },
  });
  await drive(guard);
  const result = guard.request(request('GET', '/catalogue'));
  await guard.configure('stopped');
  acknowledgeRelease();

  assert.deepEqual(await result, { cancel: true });
  assert.deepEqual(guard.audits().map(({ type, reason }) => [type, reason]), [
    ['audit-before-release', 'get'], ['audit-denial', 'scope-ended'],
  ]);
});

test('a slow denial audit shares the rule hold deadline', async () => {
  let releaseAudit;
  let attempts = 0;
  const guard = bridge(event => new Promise(resolve => {
    setTimeout(() => resolve(answer(event, 'blocked')), HOLD_MS - 250);
  }), {
    audit(event) {
      const reply = { id: event.id, epoch: event.epoch, audited: true };
      if (++attempts !== 1) return reply;
      return new Promise(resolve => { releaseAudit = () => resolve(reply); });
    },
  });
  await drive(guard);
  const start = performance.now();
  try {
    assert.deepEqual(await guard.request(request('POST', '/write')), { cancel: true });
    assert.ok(performance.now() - start < HOLD_MS + 200, 'audit extended the request hold');
    assert.equal(guard.audits().length, 0);
  } finally {
    releaseAudit?.();
  }
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(guard.audits()[0].reason, 'rule-block');
});

test('slow denial storage cannot extend a hold and the audit still arrives', async () => {
  let allowStorage;
  let available = false;
  const durable = auditStorage();
  const pendingStorage = new Promise(resolve => { allowStorage = resolve; });
  const guard = bridge(event => Promise.resolve(answer(event, 'blocked')), {
    audit: event => ({ id: event.id, epoch: event.epoch, audited: available }),
    storage: { ...durable, async set(entries) {
      if (Object.values(entries).some(value => value?.auditId)) await pendingStorage;
      await durable.set(entries);
    } },
  });
  await drive(guard);
  let watchdog;
  try {
    assert.deepEqual(await Promise.race([
      guard.request(request('POST', '/write')),
      new Promise(resolve => { watchdog = setTimeout(() => resolve(null), HOLD_MS + 200); }),
    ]), { cancel: true });
    assert.equal(guard.audits().length, 0);
  } finally {
    clearTimeout(watchdog);
    available = true;
    allowStorage();
  }
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(guard.audits()[0].reason, 'rule-block');
  assert.deepEqual(await savedDenials(durable), []);
});

test('the listener replays a denied decision after a transient audit failure', async () => {
  let attempts = 0;
  const guard = bridge(event => Promise.resolve(answer(event, 'blocked')), {
    audit: event => ({ id: event.id, epoch: event.epoch, audited: ++attempts > 1 }),
  });
  await drive(guard);
  assert.deepEqual(await guard.request(request('POST', '/write')), { cancel: true });
  assert.equal(attempts, 2);
  assert.equal(guard.audits()[0].reason, 'rule-block');
});

test('takeover retires the AI scope and leaves delayed writes fenced', async () => {
  let resolve;
  const guard = bridge(() => new Promise(done => { resolve = done; }));
  assert.deepEqual(guard.eventsToHost[0], { type: 'listener-registered' });
  await guard.configure('stopped');
  assert.deepEqual(await guard.request(request('POST', '/write')), { cancel: true });
  await drive(guard);
  const held = guard.request(request('POST', '/write'));
  await guard.configure('stopped');
  assert.ok(guard.eventsToHost.some(event => event.type === 'configured' && event.epoch === '3'));
  assert.deepEqual(await guard.request(request('POST', 'https://checkout.razorpay.com/payment')), { cancel: true });
  resolve(answer(guard.holds[0], 'allow'));
  assert.deepEqual(await held, { cancel: true });
  assert.equal(guard.holds.length, 1);
  assert.deepEqual(guard.audits().sort((a, b) => Number(a.id) - Number(b.id)).map(event => event.reason),
    ['stopped', 'scope-ended', 'stopped']);
  guard.disconnect();
  assert.deepEqual(await guard.request(request('GET', '/read')), { cancel: true });
  guard.reconnect();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(guard.audits().at(-1).reason, 'guard-offline');
});

test('a new guard instance replays every persisted offline denial', async () => {
  const storage = auditStorage();
  const guard = bridge(() => assert.fail('An offline request must never reach the rule engine'), { storage });
  await guard.configure('stopped');
  guard.disconnect();
  const requests = Array.from({ length: 257 }, () => guard.request(request('GET', '/read')));
  for (const decision of await Promise.all(requests)) assert.deepEqual(decision, { cancel: true });
  assert.equal((await savedDenials(storage)).length, requests.length);

  const restarted = bridge(() => assert.fail('Audit replay must not reach the rule engine'), { storage });
  await new Promise(resolve => setImmediate(resolve));
  const audits = restarted.audits();
  assert.equal(audits.length, requests.length);
  assert.equal(new Set(audits.map(audit => audit.auditId)).size, requests.length);
  for (const [index, audit] of audits.entries()) {
    assert.equal(audit.id, String(index + 1));
    assert.equal(audit.reason, 'guard-offline');
  }
  assert.deepEqual(await savedDenials(storage), []);
});

test('an offline denial survives restart after a transient storage write failure', async () => {
  const durable = auditStorage();
  let writes = 0;
  const guard = bridge(() => assert.fail('An offline request must never reach the rule engine'), {
    storage: { ...durable, async set(entries) {
      if (Object.values(entries).some(value => value?.auditId) && ++writes === 1) throw new Error('Synthetic local storage failure');
      await durable.set(entries);
    } },
  });
  await guard.configure('stopped');
  guard.disconnect();
  assert.deepEqual(await guard.request(request('POST', '/write')), { cancel: true });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(writes, 2);
  assert.equal((await savedDenials(durable)).length, 1);

  const restarted = bridge(() => assert.fail('Audit replay must not reach the rule engine'), { storage: durable });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(restarted.audits().length, 1);
  assert.equal(restarted.audits()[0].reason, 'guard-offline');
  assert.deepEqual(await savedDenials(durable), []);
});

test('profile replay keeps a denial with its registered route over a restart', async () => {
  const durable = auditStorage();
  const checkpoint = auditCheckpoint();
  const first = bridge(() => assert.fail('Offline requests cannot be released'), { storage: durable, checkpoint });
  await first.configure('stopped', { auditRoute: 'owner-a' });
  first.disconnect();
  assert.deepEqual(await first.request(request('GET', '/first')), { cancel: true });
  const pending = (await savedDenials(durable))[0];
  assert.equal(pending.auditRoute, 'owner-a');

  const receivedA = [];
  const receivedB = [];
  let registeredA = false;
  const second = bridge(() => assert.fail('Stopped requests cannot be released'), {
    storage: durable, checkpoint,
    audit(event) {
      if (event.auditRoute === 'owner-a' && !registeredA) return answer(event, null);
      (event.auditRoute === 'owner-a' ? receivedA : receivedB).push(event.auditId);
      return { id: event.id, epoch: event.epoch, stored: true };
    },
  });
  await second.configure('stopped', { auditRoute: 'owner-b' });
  assert.deepEqual(await second.request(request('GET', '/second')), { cancel: true });
  assert.equal(receivedA.length, 0);
  assert.equal(receivedB.length, 1);
  assert.deepEqual((await savedDenials(durable)).map(event => event.auditId), [pending.auditId]);

  registeredA = true;
  await second.configure('stopped', { auditRoute: 'owner-a' });
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(receivedA, [pending.auditId]);
  assert.equal(receivedB.length, 1);
  assert.deepEqual(await savedDenials(durable), []);
});

test('a startup denial retains the last accepted route while the next owner configures', async () => {
  const checkpoint = auditCheckpoint('owner-a');
  let announceSnapshot;
  const restarted = bridge(() => assert.fail('Startup requests cannot be released'), {
    checkpoint, announce: send => { announceSnapshot = send; },
  });
  const first = restarted.request(request('GET', '/startup'));
  const configured = restarted.configure('stopped', { auditRoute: 'owner-b' });
  announceSnapshot();
  await configured;
  assert.deepEqual(await first, { cancel: true });
  assert.deepEqual(await restarted.request(request('GET', '/new-owner')), { cancel: true });
  assert.deepEqual(restarted.audits().map(event => event.auditRoute), ['owner-a', 'owner-b']);
  assert.equal(checkpoint.read(), 'owner-b');
});

test('the next owner must be durable before the guard acknowledges it', { timeout: 2000 }, async () => {
  const durable = auditCheckpoint();
  let attempts = 0;
  let available = false;
  const checkpoint = { ...durable, write(route) {
    if (route === 'owner-b') {
      attempts += 1;
      if (!available) throw new Error('Synthetic journal failure');
    }
    durable.write(route);
  } };
  const guard = bridge(() => assert.fail('Requests cannot be held during configuration'), { checkpoint });
  await drive(guard, shop, { auditRoute: 'owner-a' });
  const configured = drive(guard, shop, { auditRoute: 'owner-b' });
  try {
    assert.equal(attempts, 1);
    assert.equal(checkpoint.read(), 'owner-a');
    assert.deepEqual(guard.eventsToHost.filter(event => event.type === 'configured').map(event => event.epoch), ['1']);
    assert.deepEqual(await guard.request(request('GET', '/during-retry')), { cancel: true });
    assert.deepEqual(guard.audits().map(event => [event.epoch, event.auditRoute, event.reason]),
      [['1', 'owner-a', 'stopped']]);
  } finally {
    available = true;
  }
  await configured;
  assert.ok(attempts >= 2);
  assert.equal(checkpoint.read(), 'owner-b');
  assert.deepEqual(await guard.request(request('GET', '/after-retry')), { cancel: false });

  guard.disconnect();
  const restarted = bridge(() => assert.fail('Startup requests cannot be released'), { checkpoint });
  assert.deepEqual(await restarted.request(request('GET', '/startup')), { cancel: true });
  assert.deepEqual(restarted.audits().map(event => event.auditRoute), ['owner-b']);
});

test('a superseded prepare cannot become the startup route after a guard restart', async () => {
  const checkpoint = auditCheckpoint();
  let acceptObsolete;
  const guard = bridge(() => assert.fail('Stopped requests cannot be held'), {
    checkpoint,
    prepare(configuration, accept) {
      if (configuration.epoch === '1') accept();
      if (configuration.epoch === '2') acceptObsolete = accept;
    },
  });
  await guard.configure('stopped', { auditRoute: 'owner-a' });
  void drive(guard, shop, { auditRoute: 'owner-b' });
  void guard.configure('stopped', { auditRoute: 'owner-a' });
  acceptObsolete();
  assert.deepEqual(guard.eventsToHost.filter(event => event.type === 'configured').map(event => event.epoch), ['1']);
  guard.disconnect();

  const restarted = bridge(() => assert.fail('Startup requests cannot be released'), { checkpoint });
  assert.deepEqual(await restarted.request(request('GET', '/startup')), { cancel: true });
  assert.deepEqual(restarted.audits().map(event => event.auditRoute), ['owner-a']);
});

test('the owner writer keeps a deadline denial when the guard restarts mid-write', async () => {
  const durable = auditStorage();
  const checkpoint = auditCheckpoint();
  let finishOwnerWrite;
  const writing = new Promise(resolve => { finishOwnerWrite = resolve; });
  const ownerA = [];
  const ownerB = [];
  const copied = [];
  const old = bridge(() => assert.fail('Offline requests cannot be released'), {
    stageWhileDisconnected: true,
    checkpoint,
    storage: { ...durable, set: entries => Object.values(entries).some(value => value?.auditId)
      ? new Promise(() => {}) : durable.set(entries) },
    audit(event) {
      copied.push(structuredClone(event));
      return writing.then(() => {
        (event.auditRoute === 'owner-a' ? ownerA : ownerB).push(event.auditId);
        return { id: event.id, epoch: event.epoch, stored: true };
      });
    },
  });
  await old.configure('stopped', { auditRoute: 'owner-a' });
  old.disconnect();
  const started = performance.now();
  assert.deepEqual(await old.request(request('GET', '/interrupted')), { cancel: true });
  assert.ok(performance.now() - started < HOLD_MS + 200);
  assert.equal(copied.length, 1);
  assert.deepEqual(await savedDenials(durable), []);
  assert.deepEqual(ownerA, []);

  const restarted = bridge(() => assert.fail('Stopped requests cannot be released'), { storage: durable, checkpoint });
  await restarted.configure('stopped', { auditRoute: 'owner-b' });
  finishOwnerWrite();
  await writing;
  assert.deepEqual(ownerA, [copied[0].auditId]);
  assert.deepEqual(ownerB, []);
});

test('browser URL canonicalization preserves a configured state-changing GET rule', async () => {
  const guard = bridge(event => Promise.resolve(answer(event, 'ask-every-time')));
  await drive(guard, shop, {
    guarded: [{ method: 'GET', url: 'https://SHOP.test:443/cart/add', action: 'form.submit' }],
  });
  assert.deepEqual(await guard.request(request('GET', '/cart/add?id=17')), { cancel: true });
  assert.equal(guard.audits().at(-1).reason, 'rule-ask');
});

test('overlapping protected routes refuse the request regardless of route order', async () => {
  const guard = bridge(() => assert.fail('ambiguous guarded route must fail closed'));
  const guarded = [
    { method: 'GET', url: shop + '/cart/add', action: 'form.submit' },
    { method: 'GET', url: shop + '/cart/add?id=17', action: 'order' },
  ];
  for (const routes of [guarded, [...guarded].reverse()]) {
    await drive(guard, shop, { guarded: routes });
    assert.deepEqual(await guard.request(request('GET', '/cart/add?id=17')), { cancel: true });
    assert.equal(guard.audits().at(-1).reason, 'guarded-overlap');
  }
  void drive(guard, shop, { guarded: [guarded[0], { ...guarded[0], url: 'https://SHOP.test:443/cart/add' }] });
  assert.notEqual(guard.eventsToHost.at(-1).epoch, '3');
  assert.deepEqual(await guard.request(request('GET', '/cart/add?id=17')), { cancel: true });
  assert.equal(guard.audits().at(-1).reason, 'stopped');
});

test('manifest grants blocking requests and native messages without cookie or body permissions', async () => {
  const manifest = JSON.parse(await readFile(new URL(
    '../../guard-extension/guard/src/main/assets/lemma-guard/manifest.json', import.meta.url,
  )));
  assert.ok(manifest.permissions.includes('webRequestBlocking'));
  assert.ok(manifest.permissions.includes('nativeMessaging'));
  assert.ok(!manifest.permissions.includes('cookies'));
});

// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/owned-request.js', import.meta.url), 'utf8');
const page = 'http://127.0.0.1:8765/bf2-approval.html';
const token = '11111111-1111-4111-8111-111111111111';
const cropProof = '111-222-333-444';

function fixture(t, screenFields = fields => ({ masks: fields.map(() => [false, false]), sourceVisible: true }), bindingToken = token) {
  let now = 10_000;
  let wallOffset = 0;
  const events = {};
  const event = name => ({ addListener(callback) { events[name] = callback; } });
  const sent = [];
  const screeningMessages = [];
  const releaseReports = [];
  const cleared = [];
  const timers = new Set();
  const port = {
    onMessage: event('reply'), onDisconnect: event('disconnect'),
    disconnects: 0,
    postMessage(wire) {
      const message = JSON.parse(wire);
      if (message.type === 'release-screened') releaseReports.push(message);
      else sent.push(message);
    },
    disconnect() { this.disconnects++; events.disconnect?.(); },
  };
  const browser = {
    runtime: { onMessage: event('arm'), connectNative: () => port },
    tabs: { async sendMessage(tabId, message, options) {
      assert.equal(tabId, 17);
      assert.deepEqual(options, { frameId: 0 });
      assert.equal(message.token, bindingToken);
      assert.equal(message.page, page);
      if (message.type === 'lemma-clear-held') {
        cleared.push(message);
        return undefined;
      }
      assert.equal(message.type, 'lemma-mask-held');
      screeningMessages.push(message);
      const proof = await screenFields(message.fields, message);
      return proof && { requestId: message.requestId, phase: message.phase, cropProof, ...proof };
    } },
    webRequest: { onBeforeRequest: event('before'), onBeforeSendHeaders: event('headers'), onBeforeRedirect: event('redirect'),
      onHeadersReceived: event('response'), onCompleted: event('completed'), onErrorOccurred: event('error') },
  };
  new Function('browser', 'Date', 'performance', 'setTimeout', 'clearTimeout', source)(browser,
    { now: () => now + wallOffset }, { now: () => now }, (action, delay) => {
      const timer = { action, at: now + delay };
      timers.add(timer);
      return timer;
    }, timer => timers.delete(timer));
  t.after(() => port.disconnect());
  const request = (overrides = {}) => ({ tabId: 17, frameId: 0, type: 'xmlhttprequest', originUrl: page,
    requestId: 'request-1', method: 'POST', url: 'http://127.0.0.1:8765/bf2-approval/allow', timeStamp: now,
    requestHeaders: [{ name: 'Content-Type', value: 'application/json' }],
    requestBody: { raw: [{ bytes: new TextEncoder().encode('{"item":"lab=book","quantity":2}').buffer }] },
    ...overrides });
  async function arm(method = 'POST', endpoint = 'http://127.0.0.1:8765/bf2-approval/allow', form = false) {
    const active = events.arm({ type: 'lemma-hold-request', page, token: bindingToken }, { url: page, frameId: 0, tab: { id: 17 } });
    assert.deepEqual(sent.shift(), { type: 'bind', token: bindingToken, page, tab: 17 });
    events.reply({ type: 'bound', method, endpoint, form });
    assert.equal(await active, true);
  }
  function dispatch() {
    now += 10;
    events.reply({ type: 'dispatch' });
    assert.deepEqual(sent.shift(), { type: 'dispatch' });
  }
  function click(time = now) {
    events.arm({ type: 'lemma-request-click', page, token: bindingToken, time }, { url: page, frameId: 0, tab: { id: 17 } });
  }
  async function preview() {
    await new Promise(resolve => setImmediate(resolve));
    return sent.shift();
  }
  function advance(milliseconds = 5) {
    now += milliseconds;
    for (const timer of timers) {
      if (now < timer.at) continue;
      timers.delete(timer);
      timer.action();
    }
    return now;
  }
  async function hold() {
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    const decision = events.headers(details);
    assert.equal((await preview()).requestId, details.requestId);
    return { details, decision };
  }
  function allowPasskey(details) {
    events.reply({ type: 'decision', requestId: details.requestId, allow: true, confirmRelease: true });
  }
  function grant(details, remainingMs = 1_000) {
    return { type: 'release-authorized', requestId: details.requestId, token: bindingToken, allow: true,
      expiresAtMs: now + wallOffset + remainingMs, remainingMs };
  }
  return { request, arm, dispatch, click, preview, advance, events, sent, port, screeningMessages, releaseReports, cleared,
    hold, allowPasskey, grant, moveWallClock: milliseconds => { wallOffset += milliseconds; } };
}

test('a passkey write can consume its grant only after release screening for the exact request', async t => {
  const { hold, allowPasskey, grant, advance, preview, events, sent, releaseReports } = fixture(t);
  const { details, decision } = await hold();
  const authorization = grant(details);
  let resolved = false;
  void decision.then(() => { resolved = true; });

  events.reply(authorization);
  allowPasskey(details);
  events.reply(authorization);
  await preview();
  assert.deepEqual(releaseReports, [{ type: 'release-screened', requestId: details.requestId, sourceVisible: true, cropProof }]);
  assert.equal(resolved, false);
  events.reply({ ...authorization, requestId: 'another-request' });
  await Promise.resolve();
  assert.equal(resolved, false);

  advance(999);
  events.reply(authorization);
  assert.deepEqual(await decision, { cancel: false });
  events.reply(authorization);
  assert.deepEqual(events.headers(details), { cancel: true });
  events.response({ ...details, statusCode: 201 });
  events.response({ ...details, statusCode: 201 });
  assert.deepEqual(sent, [{ type: 'delivered', requestId: details.requestId }]);
});

test('a consumed passkey grant cannot be replayed into another binding with the same request ID', async t => {
  const first = fixture(t);
  const original = await first.hold();
  first.allowPasskey(original.details);
  await first.preview();
  const authorization = first.grant(original.details);
  first.events.reply(authorization);
  assert.deepEqual(await original.decision, { cancel: false });

  const second = fixture(t, undefined, '22222222-2222-4222-8222-222222222222');
  const next = await second.hold();
  assert.equal(next.details.requestId, original.details.requestId);
  let resolved = false;
  void next.decision.then(() => { resolved = true; });
  second.allowPasskey(next.details);
  await second.preview();
  second.events.reply(authorization);
  await Promise.resolve();
  assert.equal(resolved, false);
  second.events.reply(second.grant(next.details));
  assert.deepEqual(await next.decision, { cancel: false });
});

test('a signed deadline reached during release screening prevents unblocking after native Allow', async t => {
  let completeScreen;
  const { hold, allowPasskey, grant, advance, preview, events, releaseReports } = fixture(t, (fields, message) => {
    const proof = { masks: fields.map(() => [false, false]), sourceVisible: true };
    if (message.phase === 'preview') return proof;
    return new Promise(resolve => { completeScreen = () => resolve(proof); });
  });
  const { details, decision } = await hold();
  const authorization = grant(details);
  let resolved = false;
  void decision.then(() => { resolved = true; });
  allowPasskey(details);
  advance(1_000);
  completeScreen();
  await preview();
  assert.equal(releaseReports.length, 1);
  assert.equal(resolved, false);
  events.reply(authorization);
  assert.deepEqual(await decision, { cancel: true });
});

test('a passkey grant expires in transit at the signed deadline even if the wall clock moves back', async t => {
  for (const wallRollback of [false, true]) {
    const { hold, allowPasskey, grant, advance, moveWallClock, preview, events, sent } = fixture(t);
    const { details, decision } = await hold();
    allowPasskey(details);
    await preview();
    const authorization = grant(details);
    advance(1_000);
    if (wallRollback) moveWallClock(-5_000);
    events.reply(authorization);
    assert.deepEqual(await decision, { cancel: true });
    events.response({ ...details, statusCode: 201 });
    assert.deepEqual(sent, []);
  }
});

test('an awaiting passkey request cancels promptly on timeout, retirement, disconnect or browser abort', async t => {
  for (const cause of ['timeout', 'retirement', 'disconnect', 'browser abort']) {
    const { hold, allowPasskey, grant, advance, preview, events, port, sent, cleared } = fixture(t);
    const { details, decision } = await hold();
    allowPasskey(details);
    await preview();
    const authorization = grant(details, 10_000);
    if (cause === 'timeout') advance(3_000);
    if (cause === 'retirement') {
      events.reply({ type: 'retire', requestId: details.requestId });
      assert.deepEqual(sent.shift(), { type: 'retired', requestId: details.requestId, sent: false });
    }
    if (cause === 'disconnect') port.disconnect();
    if (cause === 'browser abort') {
      events.error(details);
      assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId, sent: false });
    }
    assert.deepEqual(await decision, { cancel: true }, cause);
    events.reply(authorization);
    events.response({ ...details, statusCode: 201 });
    assert.deepEqual(sent, [], cause);
    if (cause !== 'browser abort') assert.equal(cleared.length, 1, cause);
  }
});

test('the owned listener passes assembled write fields to one approval and settles the same request', async t => {
  const { request, arm, dispatch, click, preview, advance, events, sent } = fixture(t);
  await arm();
  assert.deepEqual(events.before(request({ requestId: 'background-write' })), { cancel: true });
  assert.deepEqual(sent, []);
  dispatch();
  assert.equal(events.before(request({ tabId: 18 })), undefined);
  assert.deepEqual(events.before(request({ url: 'https://foreign.invalid/write' })), { cancel: true });
  assert.deepEqual(events.before(request({ url: 'http://127.0.0.1:8765/bf2-approval/block' })), { cancel: true });
  assert.deepEqual(events.before(request({ frameId: 3 })), { cancel: true });
  assert.deepEqual(events.before(request({ requestBody: { formData: { item: ['lab'] } } })), { cancel: true });
  const early = request({ requestId: 'before-click' });
  assert.equal(events.before(early), undefined);
  const pending = events.headers(early);
  assert.deepEqual(sent, []);
  const clickedAt = advance();
  advance();
  const details = request();
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  let released = false;
  held.then(() => { released = true; });
  assert.deepEqual(sent, []);
  click(clickedAt + 0.5);
  assert.deepEqual(await pending, { cancel: true });
  assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId, url: details.url, method: 'POST',
    fields: [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']], sourceVisible: true, cropProof });
  events.reply({ type: 'decision', requestId: 'another-request', allow: true });
  await Promise.resolve();
  assert.equal(released, false);
  assert.deepEqual(events.before(request({ requestId: 'another-request' })), { cancel: true });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });
  events.completed({ ...details, statusCode: 200 });
  assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId, sent: true });
});

test('an Allow rechecks the exact held request and cancels a newly known credential', async t => {
  let sensitive = false;
  const { request, arm, dispatch, click, preview, events, sent, screeningMessages, releaseReports, cleared } = fixture(t,
    fields => ({ masks: fields.map(([name]) => [false, sensitive && name === 'item']), sourceVisible: true }));
  await arm();
  dispatch();
  click();
  const details = request();
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.equal((await preview()).fields[0][1], '"lab=book"');
  assert.deepEqual(screeningMessages.map(message => message.phase), ['preview']);
  assert.deepEqual(cleared, []);
  sensitive = true;
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: true });
  const [original, latest] = screeningMessages;
  assert.deepEqual(latest, { ...original, phase: 'release' });
  assert.deepEqual(releaseReports, []);
  assert.equal(cleared.length, 1);
  events.response({ ...details, statusCode: 200 });
  assert.deepEqual(sent, []);
});

test('approval redisplay needs a new proof of the held crop and exact fields', async t => {
  let privateField = false;
  const { request, arm, dispatch, click, preview, events, screeningMessages, sent } = fixture(t,
    fields => ({ masks: fields.map(([name]) => [false, privateField && name === 'item']), sourceVisible: true }));
  await arm();
  dispatch();
  click();
  const details = request();
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.equal((await preview()).cropProof, cropProof);

  events.reply({ type: 'approval-refresh', requestId: 'another-request', check: 1 });
  assert.equal(await preview(), undefined);
  events.reply({ type: 'approval-refresh', requestId: details.requestId, check: 1 });
  assert.deepEqual(await preview(), { type: 'approval-refreshed', requestId: details.requestId, check: 1, cropProof });
  privateField = true;
  events.reply({ type: 'approval-refresh', requestId: details.requestId, check: 1 });
  assert.equal(await preview(), undefined);
  events.reply({ type: 'approval-refresh', requestId: details.requestId, check: 2 });
  assert.deepEqual(await preview(), { type: 'approval-refreshed', requestId: details.requestId, check: 2 });
  assert.deepEqual(screeningMessages.slice(1), Array(2).fill({ ...screeningMessages[0], phase: 'redisplay' }));
  events.reply({ type: 'decision', requestId: details.requestId, allow: false });
  assert.deepEqual(await held, { cancel: true });
  assert.deepEqual(sent, []);
});

test('a newer approval rebuild cannot consume a superseded positive proof', async t => {
  let finishOld;
  const oldProof = new Promise(resolve => { finishOld = resolve; });
  let redisplays = 0;
  const { request, arm, dispatch, click, preview, events, screeningMessages } = fixture(t, (fields, message) => {
    if (message.phase === 'redisplay' && ++redisplays === 1) return oldProof;
    return { masks: fields.map(() => [false, redisplays === 2]), sourceVisible: true };
  });
  await arm();
  events.reply({ type: 'approval-refresh' });
  dispatch();
  click();
  const details = request();
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.equal((await preview()).cropProof, cropProof);
  events.reply({ type: 'approval-refresh', requestId: details.requestId, check: 1 });
  events.reply({ type: 'approval-refresh', requestId: details.requestId, check: 2 });
  assert.deepEqual(await preview(), { type: 'approval-refreshed', requestId: details.requestId, check: 2 });
  finishOld({ masks: screeningMessages[0].fields.map(() => [false, false]), sourceVisible: true });
  assert.equal(await preview(), undefined);
  events.reply({ type: 'decision', requestId: details.requestId, allow: false });
  assert.deepEqual(await held, { cancel: true });
});

test('release source visibility is reported before the same request can receive a delivery receipt', async t => {
  const { request, arm, dispatch, click, preview, events, sent, screeningMessages, releaseReports, cleared } = fixture(t,
    (fields, message) => ({ masks: fields.map(() => [false, false]), sourceVisible: message.phase === 'preview' }));
  const url = 'https://destination.invalid/allow?sort=price';
  await arm('POST', url);
  dispatch();
  click();
  const details = request({ url });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.equal((await preview()).sourceVisible, true);
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });
  const [original, latest] = screeningMessages;
  assert.equal(screeningMessages.length, 2);
  assert.deepEqual(latest, { ...original, phase: 'release' });
  assert.deepEqual(latest.fields[0], ['sort', 'price', 'form']);
  assert.deepEqual(releaseReports, [{ type: 'release-screened', requestId: details.requestId, sourceVisible: false, cropProof }]);
  assert.equal(cleared.length, 1);
  events.response({ ...details, statusCode: 200 });
  assert.deepEqual(sent, [{ type: 'delivered', requestId: details.requestId }]);
});

test('missing, mismatched, expired or canceled release screening cannot send a held request', async t => {
  for (const failure of ['missing', 'wrong-request', 'wrong-phase', 'expired', 'disconnected']) {
    let screenRelease;
    const { request, arm, dispatch, click, preview, events, port, advance, sent, releaseReports } = fixture(t,
      (fields, message) => {
        const clean = { masks: fields.map(() => [false, false]), sourceVisible: true };
        if (message.phase === 'preview') return clean;
        if (failure === 'missing') return undefined;
        if (failure === 'wrong-request') return { ...clean, requestId: 'earlier-request' };
        if (failure === 'wrong-phase') return { ...clean, phase: 'preview' };
        return new Promise(resolve => { screenRelease = () => resolve(clean); });
      });
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.equal((await preview()).type, 'held');
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    if (failure === 'expired') advance(3_001);
    if (failure === 'disconnected') port.disconnect();
    assert.deepEqual(await held, { cancel: true }, failure);
    screenRelease?.();
    await new Promise(resolve => setImmediate(resolve));
    events.response({ ...details, statusCode: 200 });
    assert.deepEqual(releaseReports, [], failure);
    assert.deepEqual(sent, [], failure);
  }
});

test('held previews require a crop proof and release requires the same proof', async t => {
  for (const previewProof of [false, true]) {
    const { request, arm, dispatch, click, preview, events, sent, releaseReports } = fixture(t,
      (fields, message) => ({ masks: fields.map(() => [false, false]), sourceVisible: true,
        cropProof: message.phase === 'preview' ? (previewProof ? cropProof : undefined) : '999-888-777-666' }));
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    if (previewProof) {
      assert.equal((await preview()).cropProof, cropProof);
      events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    }
    assert.deepEqual(await held, { cancel: true });
    assert.deepEqual(sent, []);
    assert.deepEqual(releaseReports, []);
  }
});

test('a write receipt is posted for the actual final status before a delayed or interrupted body', async t => {
  for (const [statusCode, terminal] of [[200, 'completed'], [201, 'error']]) {
    const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.equal((await preview()).type, 'held');
    events.response({ ...details, statusCode });
    assert.deepEqual(sent, []);
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });
    events.response({ ...details, statusCode: 100 });
    events.response({ ...details, statusCode, fromCache: true });
    events.response({ ...details, statusCode, method: 'GET' });
    assert.deepEqual(sent, []);

    events.response({ ...details, statusCode });
    assert.deepEqual(sent.shift(), { type: 'delivered', requestId: details.requestId });
    events.response({ ...details, statusCode });
    assert.deepEqual(sent, []);
    events[terminal]({ ...details, statusCode });
    assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId });
  }
});

test('retirement repeats a queued delivery receipt and denies its held redirect', async t => {
  const { request, arm, dispatch, click, preview, events, sent, port } = fixture(t);
  await arm();
  dispatch();
  click();
  const details = request();
  events.before(details);
  const held = events.headers(details);
  assert.equal((await preview()).requestId, details.requestId);
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });

  const destination = 'http://127.0.0.1:8765/bf2-approval/confirmation';
  events.reply({ type: 'retire', requestId: 'another-request' });
  events.response({ ...details, statusCode: 303 });
  events.redirect({ ...details, statusCode: 303, redirectUrl: destination });
  const followed = request({ url: destination, method: 'GET' });
  const pending = events.before(followed);
  events.reply({ type: 'retire', requestId: details.requestId });
  assert.deepEqual(sent, [
    { type: 'delivered', requestId: details.requestId },
    { type: 'redirect', requestId: details.requestId, hop: 1, from: details.url, url: destination, method: 'GET' },
    { type: 'retired', requestId: details.requestId, sent: true },
  ]);
  events.reply({ type: 'redirect-decision', requestId: details.requestId, hop: 1, allow: true });
  assert.deepEqual(await pending, { cancel: true });
  assert.deepEqual(events.headers(followed), { cancel: true });
  assert.equal(port.disconnects, 0);
});

test('retirement drains only the exact released request until an actual final response', async t => {
  for (const receipt of ['response', 'redirect', 'completed']) {
    const { request, arm, dispatch, click, preview, advance, events, sent, port } = fixture(t);
    await arm();
    dispatch();
    click();
    const details = request();
    events.before(details);
    const held = events.headers(details);
    assert.equal((await preview()).requestId, details.requestId);
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });

    events.reply({ type: 'retire', requestId: details.requestId });
    assert.deepEqual(events.before(request({ requestId: 'new-write' })), { cancel: true });
    assert.deepEqual(events.headers(details), { cancel: true });
    for (const mismatch of [{ requestId: 'another-request' }, { tabId: 18 }, { frameId: 3 },
      { url: `${details.url}?item=other` }, { method: 'GET' }]) {
      events.response({ ...details, statusCode: 200, ...mismatch });
      events.error({ ...details, ...mismatch });
    }
    events.response({ ...details, statusCode: 100 });
    events.response({ ...details, statusCode: 200, fromCache: true });
    assert.deepEqual(sent, [], receipt);
    assert.equal(port.disconnects, 0);

    const redirectUrl = 'http://127.0.0.1:8765/bf2-approval/confirmation';
    events[receipt]({ ...details, statusCode: receipt === 'redirect' ? 303 : 201, redirectUrl });
    assert.deepEqual(sent.shift(), { type: 'retired', requestId: details.requestId, sent: true }, receipt);
    if (receipt !== 'completed') {
      assert.deepEqual(events.before(request({ url: redirectUrl, method: 'GET' })), { cancel: true });
    }
    events.reply({ type: 'retire', requestId: details.requestId });
    events.error(details);
    advance(3_001);
    assert.deepEqual(sent, []);
    assert.equal(port.disconnects, 0);
  }
});

test('retirement immediately denies a write whose release screening is pending', async t => {
  let finishScreen;
  const { request, arm, dispatch, click, preview, events, sent, port, releaseReports } = fixture(t, (fields, message) => {
    const proof = { masks: fields.map(() => [false, false]), sourceVisible: true };
    return message.phase === 'preview' ? proof : new Promise(resolve => { finishScreen = () => resolve(proof); });
  });
  await arm();
  dispatch();
  click();
  const details = request();
  events.before(details);
  const held = events.headers(details);
  assert.equal((await preview()).requestId, details.requestId);
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  events.reply({ type: 'retire', requestId: details.requestId });
  assert.deepEqual(sent.shift(), { type: 'retired', requestId: details.requestId, sent: false });
  assert.deepEqual(await held, { cancel: true });
  finishScreen();
  await new Promise(resolve => setImmediate(resolve));
  events.response({ ...details, statusCode: 201 });
  assert.deepEqual(releaseReports, []);
  assert.deepEqual(sent, []);
  assert.equal(port.disconnects, 0);
});

test('retirement keeps a completed receipt and bounds unconfirmed delivery', async t => {
  for (const result of ['already-completed', 'already-failed', 'error', 'timeout']) {
    const { request, arm, dispatch, click, preview, advance, events, sent, port } = fixture(t);
    await arm();
    dispatch();
    click();
    const details = request();
    events.before(details);
    const held = events.headers(details);
    await preview();
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });
    if (result.startsWith('already-')) {
      const completed = result === 'already-completed';
      if (completed) events.completed({ ...details, statusCode: 201 });
      else events.error(details);
      assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId, sent: completed });
    }
    events.reply({ type: 'retire', requestId: details.requestId });
    if (result === 'error') events.error(details);
    if (result === 'timeout') {
      advance(2_999);
      assert.deepEqual(sent, []);
      advance(1);
    }
    assert.deepEqual(sent.shift(), { type: 'retired', requestId: details.requestId, sent: result === 'already-completed' }, result);
    events.response({ ...details, statusCode: 201 });
    assert.deepEqual(sent, []);
    assert.equal(port.disconnects, 0);
  }
});

test('an approved GET form records final headers before a delayed or interrupted body', async t => {
  for (const [statusCode, terminal] of [[200, 'completed'], [201, 'error']]) {
    const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
    const endpoint = 'http://127.0.0.1:8765/cart/add';
    await arm('GET', endpoint, true);
    dispatch();
    click();
    const details = request({ url: `${endpoint}?item=sample`, method: 'GET', type: 'main_frame' });
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId,
      url: details.url, method: 'GET', fields: [], sourceVisible: true, cropProof });
    events.response({ ...details, statusCode });
    assert.deepEqual(sent, []);
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });
    for (const patch of [{ statusCode: 100 }, { fromCache: true }, { method: 'POST' },
      { requestId: 'ordinary-read' }, { frameId: 3 }, { url: `${endpoint}?item=other` }]) {
      events.response({ ...details, statusCode, ...patch });
      assert.deepEqual(sent, []);
    }
    events.response({ ...details, statusCode });
    assert.deepEqual(sent.shift(), { type: 'delivered', requestId: details.requestId });
    events.response({ ...details, statusCode });
    assert.deepEqual(sent, []);
    events[terminal]({ ...details, statusCode });
    assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId });
  }
});

test('GET form completion requires an actual response and its redirects keep a separate read gate', async t => {
  for (const response of [{}, { statusCode: 200, fromCache: true }, { statusCode: 200 }]) {
    const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
    const endpoint = 'http://127.0.0.1:8765/cart/add';
    await arm('GET', endpoint, true);
    dispatch();
    click();
    const details = request({ url: `${endpoint}?item=sample`, method: 'GET', type: 'main_frame' });
    events.before(details);
    const held = events.headers(details);
    await preview();
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });
    events.completed({ ...details, ...response });
    assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId,
      sent: response.statusCode === 200 && !response.fromCache });
  }
  for (const cached of [true, false]) {
    const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
    const endpoint = 'http://127.0.0.1:8765/cart/add';
    await arm('GET', endpoint, true);
    dispatch();
    click();
    const details = request({ url: `${endpoint}?item=sample`, method: 'GET', type: 'main_frame' });
    events.before(details);
    const held = events.headers(details);
    await preview();
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });
    const destination = 'http://127.0.0.1:8765/cart/confirmation';
    events.redirect({ ...details, statusCode: 302, fromCache: cached, redirectUrl: destination });
    assert.deepEqual(sent.shift(), cached ? undefined : { type: 'delivered', requestId: details.requestId });
    const followed = { ...details, url: destination };
    const decision = events.before(followed);
    if (cached) {
      assert.deepEqual(decision, { cancel: true });
      assert.deepEqual(sent, []);
    } else {
      assert.deepEqual(sent.shift(), { type: 'redirect', requestId: details.requestId, hop: 1,
        from: details.url, url: destination, method: 'GET' });
      events.reply({ type: 'redirect-decision', requestId: details.requestId, hop: 1, allow: false });
      assert.deepEqual(await decision, { cancel: true });
      events.error(followed);
      assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId });
    }
  }
});

test('a JSON string value is distinct from its number in the exact fields', async t => {
  for (const [value, kind] of [['2', 'number'], ['"2"', 'string']]) {
    const { request, arm, dispatch, click, preview, events, port } = fixture(t);
    await arm();
    dispatch();
    click();
    const body = new TextEncoder().encode(`{"quantity":${value},"active":true,"note":null}`).buffer;
    const details = request({ requestBody: { raw: [{ bytes: body }] } });
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.deepEqual((await preview()).fields, [['quantity', value, kind], ['active', 'true', 'boolean'], ['note', 'null', 'null']]);
    port.disconnect();
    assert.deepEqual(await held, { cancel: true });
  }
});

test('the 303 delivers the write before the separately governed confirmation completes', async t => {
  for (const allowRead of [true, false]) {
    const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.equal((await preview()).type, 'held');
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: false });

    const destination = 'http://127.0.0.1:8765/bf2-approval/confirmation';
    events.response({ ...details, statusCode: 303 });
    assert.deepEqual(sent.shift(), { type: 'delivered', requestId: details.requestId });
    events.redirect({ ...details, statusCode: 303, redirectUrl: destination });
    assert.deepEqual(sent, []);
    assert.deepEqual(events.before(request({ url: destination, method: 'POST' })), { cancel: true });
    const followed = request({ url: destination, method: 'GET' });
    const pending = events.before(followed);
    assert.deepEqual(sent.shift(), { type: 'redirect', requestId: details.requestId, hop: 1,
      from: details.url, url: destination, method: 'GET' });
    events.reply({ type: 'redirect-decision', requestId: details.requestId, hop: 1, allow: allowRead });
    assert.deepEqual(await pending, { cancel: !allowRead });
    if (allowRead) {
      assert.equal(events.headers(followed), undefined);
      assert.deepEqual(sent, []);
      // The confirmation response is still open while the tab can bind a new action.
      const priorDisconnect = events.disconnect;
      t.after(priorDisconnect);
      await arm();
      events.completed(followed);
      assert.deepEqual(sent.shift(), { type: 'redirect-settled', requestId: details.requestId, hop: 1, sent: true });
    } else events.error(followed);
    assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId });
  }
});

test('each followed hop posts its own receipt before the next read is gated', async t => {
  const { request, arm, dispatch, click, preview, events, sent } = fixture(t);
  await arm();
  dispatch();
  click();
  let details = request();
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.equal((await preview()).type, 'held');
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });
  for (const [hop, statusCode] of [[1, 303], [2, 302]]) {
    const redirectUrl = `${page}/confirmation-${hop}`;
    events.redirect({ ...details, statusCode, redirectUrl });
    assert.deepEqual(sent.shift(), hop === 1
      ? { type: 'delivered', requestId: details.requestId }
      : { type: 'redirect-settled', requestId: details.requestId, hop: 1, sent: true });
    details = request({ url: redirectUrl, method: 'GET' });
    const pending = events.before(details);
    assert.equal(sent.shift().hop, hop);
    events.reply({ type: 'redirect-decision', requestId: details.requestId, hop, allow: true });
    assert.deepEqual(await pending, { cancel: false });
    assert.equal(events.headers(details), undefined);
  }
  events.error(details);
  assert.deepEqual(sent.shift(), { type: 'redirect-settled', requestId: details.requestId, hop: 2, sent: false });
  assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId });
});

test('a request in the trusted click millisecond needs observable event ordering', async t => {
  const { request, arm, dispatch, click, preview, advance, events, port } = fixture(t);
  await arm();
  dispatch();
  const sameMillisecond = advance();
  const ambiguous = request({ requestId: 'before-signal' });
  assert.equal(events.before(ambiguous), undefined);
  const ambiguousDecision = events.headers(ambiguous);
  click(sameMillisecond + 0.75);
  assert.deepEqual(await ambiguousDecision, { cancel: true });
  const details = request({ requestId: 'after-signal' });
  assert.equal(events.before(details), undefined);
  const decision = events.headers(details);
  assert.equal((await preview()).requestId, details.requestId);
  port.disconnect();
  assert.deepEqual(await decision, { cancel: true });
});

test('close commands and crossing disconnects cancel a held write once', { timeout: 5_000 }, async t => {
  for (const first of ['host', 'block', 'disconnected']) {
    const { request, arm, dispatch, click, preview, events, port, cleared } = fixture(t);
    await arm();
    dispatch();
    click();
    const details = request();
    events.before(details);
    const held = events.headers(details);
    await preview();
    if (first === 'block') events.reply({ type: 'decision', requestId: details.requestId, allow: false });
    if (first === 'disconnected') events.disconnect();
    events.reply({ type: 'close-port' });
    events.reply({ type: 'close-port' });
    events.disconnect();
    assert.deepEqual(await held, { cancel: true });
    assert.equal(cleared.length, 1);
    assert.equal(port.disconnects, first === 'disconnected' ? 0 : 1);
  }
});

test('the original form navigation is denied when the owner blocks or the host disconnects', async t => {
  for (const decision of ['block', 'expire']) {
    const { request, arm, dispatch, click, preview, events, port } = fixture(t);
    const endpoint = 'http://127.0.0.1:8765/bf2-approval/form';
    await arm('GET', endpoint, true);
    dispatch();
    click();
    const details = request({ url: `${endpoint}?query=fiction&sort=price`, method: 'GET', type: 'main_frame' });
    assert.deepEqual(events.before({ ...details, url: page }), { cancel: true });
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    assert.equal((await preview()).url, details.url);
    if (decision === 'block') events.reply({ type: 'decision', requestId: details.requestId, allow: false });
    else port.disconnect();
    assert.deepEqual(await held, { cancel: true });
  }
});

test('multipart uploads and requests canceled between browser callbacks never reach the wire', async t => {
  const { request, arm, dispatch, events, sent, port } = fixture(t);
  await arm();
  dispatch();
  const details = request({ requestHeaders: [{ name: 'Content-Type', value: 'multipart/form-data; boundary=fixture' }] });
  assert.equal(events.before(details), undefined);
  assert.deepEqual(events.headers(details), { cancel: true });
  assert.deepEqual(sent, []);
  port.disconnect();

  await arm();
  dispatch();
  const late = request({ requestId: 'late-request' });
  assert.equal(events.before(late), undefined);
  port.disconnect();
  assert.deepEqual(events.headers(late), { cancel: true });
});

test('browser-serialized forms keep repeated names and complete decoded values', async t => {
  const { request, arm, dispatch, click, preview, events, port } = fixture(t);
  const endpoint = 'http://127.0.0.1:8765/bf2-approval/form';
  await arm('POST', endpoint, true);
  dispatch();
  click();
  const details = request({ url: endpoint, type: 'main_frame',
    requestHeaders: [{ name: 'Content-Type', value: 'application/x-www-form-urlencoded' }],
    requestBody: { formData: { item: ['lab', 'a=b'] } } });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.deepEqual((await preview()).fields, [['item', 'lab', 'form'], ['item', 'a=b', 'form']]);
  port.disconnect();
  assert.deepEqual(await held, { cancel: true });
});

test('known credentials in an assembled body and query are masked and cannot be released', async t => {
  const secret = 'Fixture "secret"';
  const { request, arm, dispatch, click, preview, events } = fixture(t, fields => {
    assert.deepEqual(fields, [['item', secret, 'form'], ['note', JSON.stringify(secret), 'string']]);
    return { masks: [[false, true], [false, true]], sourceVisible: true };
  });
  const endpoint = 'http://127.0.0.1:8765/bf2-approval/allow';
  const url = `${endpoint}?item=${encodeURIComponent(secret)}`;
  await arm('POST', url);
  dispatch();
  click();
  const details = request({ url, requestBody: { raw: [{ bytes: new TextEncoder().encode(JSON.stringify({ note: secret })).buffer }] } });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId, url: endpoint, method: 'POST',
    queryFields: [['item', '••••', 'form', true]], fields: [['note', '••••', 'string', true]], sourceVisible: true, cropProof });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: true });
});

test('the content bridge masks assembled card fields beside numeric metadata and denies release', async t => {
  const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
  const scripts = await Promise.all(['privacy.js', 'bridge.js'].map(file => readFile(new URL(file, root), 'utf8')));
  const document = { readyState: 'loading', documentElement: {}, addEventListener() {},
    lemmaInputBoundary: { captures: () => true } };
  const extension = 'fixture-extension';
  let screenContent;
  // Start at the already verified click so the fixture exercises the actual field screen and hold.
  runInNewContext(scripts.join('\n') + `
    requestHold = { token: ${JSON.stringify(token)}, page: location.href, document, root: document.documentElement,
      target: { name: 'Review fixture', snapshot: 'fixture-map' }, clicked: true, expiresAt: Date.now() + 140000,
      crop: { id: ${JSON.stringify(cropProof)}, verified: true } };
  `, {
    URL, document, location: new URL(page), window: { addEventListener() {} },
    Node: class { get ownerDocument() { return document; } },
    Element: class { get openOrClosedShadowRoot() { return null; } },
    lemmaPageMap: { heldRedactionSecrets: id => id === 'fixture-map' ? [] : null },
    browser: { runtime: {
      id: extension, onMessage: { addListener(receive) { screenContent = receive; } },
      connectNative: () => ({ onMessage: { addListener() {} }, onDisconnect: { addListener() {} }, postMessage() {} }),
    } },
  });
  const { request, arm, dispatch, click, preview, events, releaseReports, sent } = fixture(t,
    (_, message) => screenContent(message, { id: extension }));
  const endpoint = 'http://127.0.0.1:8765/bf2-approval/allow';
  const query = new URLSearchParams({ details: 'Card 4111 1111 1111 1111 2026' });
  const url = `${endpoint}?${query}`;
  const body = { note: 'Card 4111111111111111 2026', inventory: '12345678901234567890 2026' };
  await arm('POST', url);
  dispatch();
  click();
  const details = request({ url, requestBody: { raw: [{ bytes: new TextEncoder().encode(JSON.stringify(body)).buffer }] } });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId, url: endpoint, method: 'POST',
    queryFields: [['details', '••••', 'form', true]], fields: [
      ['note', '••••', 'string', true], ['inventory', JSON.stringify(body.inventory), 'string'],
    ], sourceVisible: true, cropProof });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: true });
  assert.deepEqual(releaseReports, []);
  events.response({ ...details, statusCode: 200 });
  assert.deepEqual(sent, []);
});

test('a private GET parameter name stays out of the native URL and denies release', async t => {
  const name = 'shelf[0000-0000-0000-0000]';
  const { request, arm, dispatch, click, preview, events } = fixture(t, fields => {
    assert.deepEqual(fields, [[name, 'paper', 'form'], ['sort', 'price', 'form']]);
    return { masks: [[true, false], [false, false]], sourceVisible: true };
  });
  const endpoint = 'http://127.0.0.1:8765/bf2-approval/form';
  await arm('GET', endpoint, true);
  dispatch();
  click();
  const details = request({ url: endpoint + '?' + new URLSearchParams([[name, 'paper'], ['sort', 'price']]),
    method: 'GET', type: 'main_frame' });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId, url: endpoint, method: 'GET', fields: [],
    queryFields: [['••••', '••••', 'form', true], ['sort', 'price', 'form']], sourceVisible: true, cropProof });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: true });
});

test('a private source travels with the screened fields of a public destination', async t => {
  const { request, arm, dispatch, click, preview, events, sent } = fixture(t, fields => ({
    masks: fields.map(() => [false, false]), sourceVisible: false,
  }));
  const endpoint = 'http://127.0.0.2:8765/write';
  await arm('POST', endpoint);
  dispatch();
  click();
  const details = request({ url: endpoint });
  assert.equal(events.before(details), undefined);
  const held = events.headers(details);
  assert.deepEqual(await preview(), { type: 'held', requestId: details.requestId, url: endpoint, method: 'POST',
    fields: [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']], sourceVisible: false, cropProof });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });
  events.completed({ ...details, statusCode: 200 });
  assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId, sent: true });
});

test('an incomplete held screening response cancels before the native preview', async t => {
  const masks = [[false, false], [false, false]];
  for (const screening of [undefined, masks, { masks }, { masks, sourceVisible: 'true' }]) {
    const { request, arm, dispatch, click, events, sent } = fixture(t, () => screening);
    await arm();
    dispatch();
    click();
    const details = request();
    assert.equal(events.before(details), undefined);
    assert.deepEqual(await events.headers(details), { cancel: true });
    assert.deepEqual(sent, []);
  }
});

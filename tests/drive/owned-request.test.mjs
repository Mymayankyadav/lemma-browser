// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/owned-request.js', import.meta.url), 'utf8');
const page = 'http://127.0.0.1:8765/bf2-approval.html';
const token = '11111111-1111-4111-8111-111111111111';

function fixture(t, screenFields = fields => ({ masks: fields.map(() => [false, false]), sourceVisible: true })) {
  let now = 10_000;
  const events = {};
  const event = name => ({ addListener(callback) { events[name] = callback; } });
  const sent = [];
  const port = {
    onMessage: event('reply'), onDisconnect: event('disconnect'),
    postMessage(message) { sent.push(message); },
    disconnect() { events.disconnect?.(); },
  };
  const browser = {
    runtime: { onMessage: event('arm'), connectNative: () => port },
    tabs: { sendMessage(tabId, message, options) {
      assert.equal(tabId, 17);
      assert.deepEqual(options, { frameId: 0 });
      assert.equal(message.type, 'lemma-mask-held');
      assert.equal(message.token, token);
      return Promise.resolve(screenFields(message.fields));
    } },
    webRequest: { onBeforeRequest: event('before'), onBeforeSendHeaders: event('headers'), onBeforeRedirect: event('redirect'),
      onHeadersReceived: event('response'), onCompleted: event('completed'), onErrorOccurred: event('error') },
  };
  new Function('browser', 'Date', source)(browser, { now: () => now });
  t.after(() => port.disconnect());
  const request = (overrides = {}) => ({ tabId: 17, frameId: 0, type: 'xmlhttprequest', originUrl: page,
    requestId: 'request-1', method: 'POST', url: 'http://127.0.0.1:8765/bf2-approval/allow', timeStamp: now,
    requestHeaders: [{ name: 'Content-Type', value: 'application/json' }],
    requestBody: { raw: [{ bytes: new TextEncoder().encode('{"item":"lab=book","quantity":2}').buffer }] },
    ...overrides });
  async function arm(method = 'POST', endpoint = 'http://127.0.0.1:8765/bf2-approval/allow', form = false) {
    const active = events.arm({ type: 'lemma-hold-request', page, token }, { url: page, frameId: 0, tab: { id: 17 } });
    assert.deepEqual(sent.shift(), { type: 'bind', token, page, tab: 17 });
    events.reply({ type: 'bound', method, endpoint, form });
    assert.equal(await active, true);
  }
  function dispatch() {
    now += 10;
    events.reply({ type: 'dispatch' });
    assert.deepEqual(sent.shift(), { type: 'dispatch' });
  }
  function click(time = now) {
    events.arm({ type: 'lemma-request-click', page, token, time }, { url: page, frameId: 0, tab: { id: 17 } });
  }
  async function preview() {
    await Promise.resolve();
    return sent.shift();
  }
  return { request, arm, dispatch, click, preview, advance: () => { now += 5; return now; }, events, sent, port };
}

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
    fields: [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']], sourceVisible: true });
  events.reply({ type: 'decision', requestId: 'another-request', allow: true });
  await Promise.resolve();
  assert.equal(released, false);
  assert.deepEqual(events.before(request({ requestId: 'another-request' })), { cancel: true });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: false });
  events.completed({ ...details, statusCode: 200 });
  assert.deepEqual(sent.shift(), { type: 'settled', requestId: details.requestId, sent: true });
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
      url: details.url, method: 'GET', fields: [], sourceVisible: true });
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
    queryFields: [['item', '••••', 'form', true]], fields: [['note', '••••', 'string', true]], sourceVisible: true });
  events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await held, { cancel: true });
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
    queryFields: [['••••', '••••', 'form', true], ['sort', 'price', 'form']], sourceVisible: true });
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
    fields: [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']], sourceVisible: false });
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

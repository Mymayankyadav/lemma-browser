// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { bridge } from '../../testing/guard/test-bridge.mjs';

const pageMapRoot = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const [source, workerSource, ...contentScripts] = await Promise.all(['owned-request.js', 'worker-request-api.js', 'privacy.js', 'bridge.js'].map(file =>
  readFile(new URL(file, pageMapRoot), 'utf8')));
const page = 'http://127.0.0.1:8765/bf2-approval.html';
const token = '11111111-1111-4111-8111-111111111111';
const cropProof = '111-222-333-444';
const workerScript = new URL('/worker.js', page).href;
const bypassServiceWorker = 1 << 25;
const heldTarget = { name: 'Review fixture', snapshot: 'fixture-map', ref: 'fixture-button' };
const extension = 'fixture-extension';

function contentFixture({ controller = null, initiallyBound = true, canBind = true, navigator = {} } = {}) {
  const document = { readyState: 'loading', documentElement: {}, addEventListener() {},
    lemmaInputBoundary: { captures: () => true } };
  let receive;
  const nativeReceivers = new Map();
  let credentials = [];
  const sent = [];
  const replies = [];
  const readController = () => controller;
  const globals = {
    URL, setTimeout: () => null, clearTimeout, document, location: new URL(page), window: { addEventListener() {} },
    navigator, exportFunction() {},
    lemmaNativeWorkerController: initiallyBound ? readController : undefined,
    Node: class { get ownerDocument() { return document; } },
    Element: class { get openOrClosedShadowRoot() { return null; } },
    lemmaPageMap: {
      redactionSecrets: () => credentials,
      heldRedactionSecrets: id => id === heldTarget.snapshot ? credentials : null,
      currentTarget: (ref, snapshot) => ref === heldTarget.ref && snapshot === heldTarget.snapshot ? {} : null,
    },
    browser: { runtime: {
      id: extension, onMessage: { addListener(handler) { receive = handler; } },
      connectNative: name => ({ onMessage: { addListener(handler) { nativeReceivers.set(name, handler); } },
        onDisconnect: { addListener() {} }, postMessage: wire => replies.push(JSON.parse(wire)) }),
      async sendMessage(message) {
        sent.push(JSON.parse(JSON.stringify(message)));
        if (message.type === 'lemma-bind-native-editor' && canBind) globals.lemmaNativeWorkerController = readController;
        return message.type === 'lemma-bind-native-editor' ? canBind : message.type === 'lemma-hold-request';
      },
    } },
  };
  // Seed the verified gesture/crop for screening tests. The arm test calls hold-request itself.
  runInNewContext(contentScripts.join('\n') + `
    requestHold = { token: ${JSON.stringify(token)}, page: location.href, document, root: document.documentElement,
      target: ${JSON.stringify(heldTarget)}, controller: ${JSON.stringify(controller)},
      clicked: true, expiresAt: Date.now() + 140000, crop: { id: ${JSON.stringify(cropProof)}, verified: true } };
  `, globals);
  return {
    screen: message => receive(message, { id: extension }),
    async arm() {
      await nativeReceivers.get('lemma.page_map')({ request: 1, operation: 'hold-request', options: { token, target: heldTarget } });
      assert.equal(replies.find(reply => reply.request === 1)?.data, true);
      return sent;
    },
    setCredentials: values => { credentials = values; },
    setController: script => { controller = script; },
    replaceRoot: () => { document.documentElement = {}; },
  };
}

function geckoWorkerFixture(encoding = 'application/json; charset=UTF-8') {
  const privateContext = { geckoViewSessionContextId: 'drive-context', privateBrowsingId: 1 };
  const principal = { originAttributes: privateContext, equals: other => other === principal };
  const document = { documentURI: { spec: page }, documentPrincipal: principal, documentStoragePrincipal: principal };
  const channel = { type: 'xmlhttprequest', channel: { loadFlags: bypassServiceWorker }, loadInfo: { triggeringPrincipal: principal },
    headers: [{ name: 'Content-Type', value: encoding }], getRequestHeaders() { return this.headers; } };
  const registration = { unregistered: false, principal, activeWorker: { scriptSpec: workerScript } };
  const scope = new URL('/', page).href;
  const remoteTab = {};
  const policy = {};
  const extension = { policy, tabManager: { get(id) {
    assert.equal(id, 17);
    return { browser: { browsingContext: { currentWindowGlobal: document } } };
  } } };
  const background = { frameLoader: { remoteTab }, ownerGlobal: { ChannelWrapper: { getRegisteredChannel(...proof) {
    assert.deepEqual(proof, [42, policy, remoteTab]);
    return channel;
  } } } };
  const globals = {
    ExtensionAPI: class { constructor() { this.extension = extension; } },
    Cc: { '@mozilla.org/serviceworkers/manager;1': { getService: () => ({
      getScopeForUrl: (origin, url) => origin === principal && url === page ? scope : null,
      getRegistrationByPrincipal: (origin, candidate) => origin === principal && candidate === scope ? registration : null,
    }) } },
    Ci: { nsIChannel: { LOAD_BYPASS_SERVICE_WORKER: bypassServiceWorker } },
  };
  runInNewContext(workerSource, globals);
  const { lemmaWorkerRequest } = new globals.lemmaWorkerRequest().getAPI({ xulBrowser: background });
  return { ...lemmaWorkerRequest, channel, document, principal, privateContext, registration };
}

function fixture(t, screenFields = fields => ({ masks: fields.map(() => [false, false]), sourceVisible: true }),
  proveWorker = async () => 'proof-unavailable', hooks = {}) {
  const bindingToken = hooks.bindingToken ?? token;
  let now = 10_000;
  let wallOffset = 0;
  const events = {};
  const event = name => ({ addListener(callback) { events[name] = callback; } });
  const sent = [];
  const screeningMessages = [];
  const releaseReports = [];
  const workerTrace = [];
  const cleared = [];
  const timers = new Set();
  const port = {
    onMessage: event('reply'), onDisconnect: event('disconnect'),
    disconnects: 0,
    postMessage(wire) {
      const message = JSON.parse(wire);
      if (message.type === 'release-screened' || message.type === 'release-final-screened') releaseReports.push(message);
      else if (message.type === 'worker-proof') workerTrace.push(message);
      else sent.push(message);
      hooks.native?.(message, events);
    },
    disconnect() { this.disconnects++; events.disconnect?.(); },
  };
  const browser = {
    runtime: { id: extension, onMessage: event('arm'), connectNative: () => port },
    lemmaWorkerRequest: { prove: proveWorker, contentType: hooks.contentType ?? (async () => 'application/json') },
    tabs: { async sendMessage(tabId, message, options) {
      assert.equal(tabId, 17);
      const isParent = message.type === 'lemma-mask-frame-parent' || message.type === 'lemma-clear-held' && options.frameId === 0;
      const frame = isParent ? undefined : hooks.frame;
      assert.deepEqual(options, { frameId: frame?.id ?? 0 });
      assert.equal(message.token, bindingToken);
      assert.equal(message.page, frame?.page ?? page);
      if (frame) assert.equal(message.documentId, frame.documentId);
      if (message.type === 'lemma-clear-held') {
        cleared.push(message);
        return hooks.screenContent?.(message);
      }
      assert.equal(message.type, isParent ? 'lemma-mask-frame-parent' : 'lemma-mask-held');
      screeningMessages.push(message);
      if (hooks.screenContent) return hooks.screenContent(message);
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
  async function arm(method = 'POST', endpoint = 'http://127.0.0.1:8765/bf2-approval/allow', form = false, options = {},
    controller = options.worker ? workerScript : null) {
    const frame = hooks.frame;
    const active = events.arm({ type: 'lemma-hold-request', page: frame?.page ?? page, token: bindingToken, controller,
      ...(frame ? { hostPage: page, documentId: frame.documentId } : {}) },
    { id: extension, url: frame?.page ?? page, frameId: frame?.id ?? 0, tab: { id: 17 } });
    assert.deepEqual(sent.shift(), { type: 'bind', token: bindingToken, page, tab: 17,
      ...(frame ? { frameId: frame.id, frameOrigin: new URL(frame.page).origin, documentId: frame.documentId } : {}) });
    events.reply({ type: 'bound', method, endpoint, form, ...options });
    assert.equal(await active, true);
  }
  function dispatch() {
    now += 10;
    events.reply({ type: 'dispatch' });
    assert.deepEqual(sent.shift(), { type: 'dispatch' });
  }
  function click(time = now) {
    const frame = hooks.frame;
    events.arm({ type: 'lemma-request-click', page: frame?.page ?? page, token: bindingToken, time,
      ...(frame ? { documentId: frame.documentId } : {}) },
    { id: extension, url: frame?.page ?? page, frameId: frame?.id ?? 0, tab: { id: 17 } });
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
  async function hold(options = {}, overrides = {}) {
    const details = request(overrides);
    await arm(options.captureLiveWrite ? null : details.method, options.captureLiveWrite ? page : details.url, false, options);
    dispatch();
    click();
    details.timeStamp = now;
    const captured = events.before(details);
    if (!options.cooperative) assert.equal(captured, undefined);
    const decision = options.cooperative ? captured : events.headers(details);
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
  return { request, arm, dispatch, click, preview, advance, events, sent, port, screeningMessages, releaseReports, workerTrace, cleared,
    hold, allowPasskey, grant, moveWallClock: milliseconds => { wallOffset += milliseconds; } };
}

for (const outcome of ['approve', 'deny', 'mismatched crop']) test(
  `Part E Done 3: an ordinary child form stays held through both screens and the Owner's decision (${outcome})`, async t => {
    const frame = { id: 7, page: 'http://127.0.0.1:8766/reservations', documentId: '2323a034-1dcd-4f13-8e3e-89aca7377b3f' };
    const endpoint = new URL('/reserve', frame.page).href;
    const client = fixture(t, (fields, message) => ({
      masks: fields.map(() => [false, false]), sourceVisible: true,
      ...(outcome === 'mismatched crop' && message.type === 'lemma-mask-frame-parent' ? { cropProof: '123-456-789' } : {}),
    }), undefined, { frame });
    await client.arm('POST', endpoint, true);
    client.dispatch();
    client.click();
    const details = client.request({ frameId: frame.id, type: 'sub_frame', originUrl: frame.page, url: endpoint,
      requestBody: { formData: { city: ['Pune'] } },
      requestHeaders: [{ name: 'Content-Type', value: 'application/x-www-form-urlencoded' }],
      timeStamp: client.advance() });
    for (const wrong of [{ frameId: 9 }, { type: 'main_frame' }, { originUrl: frame.page + '/replacement' }]) {
      assert.deepEqual(client.events.before({ ...details, ...wrong }), { cancel: true });
    }
    assert.equal(client.events.before(details), undefined);
    const decision = client.events.headers(details);
    let released = false;
    void decision.then(() => { released = true; });
    const preview = await client.preview();
    if (outcome === 'mismatched crop') {
      assert.equal(preview, undefined);
      assert.deepEqual(await decision, { cancel: true });
      return;
    }
    assert.equal(preview.type, 'held');
    assert.deepEqual(preview.fields, [['city', 'Pune', 'form']]);
    assert.equal(released, false);
    assert.deepEqual(client.screeningMessages.map(message => message.type), ['lemma-mask-held', 'lemma-mask-frame-parent']);
    client.events.reply({ type: 'decision', requestId: details.requestId, allow: outcome === 'approve' });
    assert.deepEqual(await decision, { cancel: outcome !== 'approve' });
    if (outcome === 'approve') {
      assert.deepEqual(client.screeningMessages.slice(2).map(message => message.phase), ['release', 'release']);
    }
  },
);

for (const transport of ['fetch', 'beacon', 'worker', 'planned fetch', 'planned GET']) {
  const planned = transport.startsWith('planned ');
  const get = transport === 'planned GET';
  const outcomes = get ? ['allow', 'block'] : planned ? ['allow'] :
    ['allow', 'block', 'audit-denied', 'new-credential', 'replaced-document'];
  if (transport === 'worker') outcomes.push('changed-worker', 'changed-controller', 'credential in plaintext');
  for (const outcome of outcomes) test(`cooperative ${transport} with the real content bridge: ${outcome}`, async t => {
    let heldNetwork;
    let networkDecision;
    let auditReceived = false;
    const content = contentFixture({ controller: transport === 'worker' ? workerScript : null });
    const geckoWorker = transport === 'worker' ? geckoWorkerFixture('text/plain;charset=UTF-8') : null;
    const workerProofs = [];
    const endpoint = new URL(planned ? '/cart/add?variant=planned' : '/cart/add', page).href;
    const method = get ? 'GET' : 'POST';
    const credentialsInBody = outcome === 'credential in plaintext';
    const body = credentialsInBody ? 'OTP: 000001' : 'Synthetic cart update';
    const client = fixture(t, undefined, async (id, ...owner) => {
      workerProofs.push(id);
      return geckoWorker?.prove(id, ...owner) ?? 'proof-unavailable';
    }, {
      screenContent: content.screen,
      contentType: async id => {
        assert.equal(get, false, 'GET has no request body to identify');
        assert.equal(id, '42');
        return geckoWorker?.contentType(id) ?? 'text/plain';
      },
      native(message) {
        if (message.type === 'held') {
          assert.ok(heldNetwork, 'B13 must hold the same live request before Ask');
          assert.equal(heldNetwork.browserRequestId, message.requestId);
          assert.equal(heldNetwork.url, message.url);
          assert.equal(heldNetwork.tab, message.tab);
        }
        if (message.type === 'release-screened') networkDecision({ id: heldNetwork.id, epoch: heldNetwork.epoch, decision: 'allow' });
      },
    });
    const guard = bridge(event => {
      assert.equal(event.type, 'hold-owned');
      assert.equal(event.action, 'form.submit');
      if (planned && (event.url !== endpoint || event.method !== method)) {
        return { id: event.id, epoch: event.epoch, decision: 'blocked' };
      }
      heldNetwork = event;
      return new Promise(resolve => { networkDecision = resolve; });
    }, { audit(message) {
      if (message.allow) {
        assert.equal(message.reason, 'owned-write');
        auditReceived = outcome !== 'audit-denied';
      }
      return { id: message.id, epoch: message.epoch, audited: message.allow ? auditReceived : true };
    } });
    t.after(guard.disconnect);
    const guarded = get ? [{ method, url: new URL('/cart/add', page).href, action: 'form.submit' }] : [];
    await guard.configure('drive', { site: new URL(page).origin, safe: [], guarded, gatewayHosts: [], ownedWrites: true });
    await client.arm(planned ? method : null, planned ? endpoint : page, false,
      { captureLiveWrite: !planned, cooperative: true, worker: transport === 'worker' });
    client.dispatch();
    client.click();
    const details = client.request({ requestId: '42', type: get ? 'main_frame' : transport === 'beacon' ? 'beacon' : 'xmlhttprequest',
      tabId: transport === 'worker' ? -1 : 17, frameId: transport === 'worker' ? -1 : 0,
      url: endpoint, method, timeStamp: client.advance(),
      requestHeaders: get ? [] : [{ name: 'Content-Type', value: 'text/plain;charset=UTF-8' }],
      requestBody: get ? undefined : { raw: [{ bytes: new TextEncoder().encode(body).buffer }] } });
    if (planned) {
      const mismatches = [
        { ...details, requestId: '43', url: new URL('/cart/add?variant=changed', page).href },
        { ...details, requestId: '44', method: 'PUT' },
      ];
      for (const unexpected of mismatches) {
        assert.deepEqual(client.events.before(unexpected), { cancel: true });
        assert.deepEqual(await guard.request(unexpected), { cancel: true });
      }
      assert.deepEqual(client.screeningMessages, [], 'A changed plan cannot reach a preview');
    } else if (outcome === 'allow') {
      assert.deepEqual(await client.events.before({ ...details, requestId: '45', method: 'GET', type: 'main_frame' }),
        { cancel: true }, 'Discovery cannot capture a GET');
    }
    const network = guard.request(details);
    const capture = client.events.before(details);
    assert.equal(typeof capture?.then, 'function', 'The owned listener must hold at onBeforeRequest');
    let released = false;
    void capture.then(() => { released = true; });
    const offer = await client.preview();
    assert.equal(offer.type, 'held');
    assert.equal(offer.worker, transport === 'worker');
    if (get) {
      assert.equal(offer.method, 'GET');
      assert.equal(offer.url, endpoint);
      assert.deepEqual(offer.fields, []);
      assert.deepEqual(client.screeningMessages[0].fields, [['variant', 'planned', 'form']]);
    }
    assert.equal(released, false);
    assert.equal(auditReceived, false);
    if (credentialsInBody) {
      assert.deepEqual(offer.fields, [['Request body', '••••', 'form', true]]);
      client.events.reply({ type: 'decision', requestId: '42', allow: true });
      networkDecision({ id: heldNetwork.id, epoch: heldNetwork.epoch, decision: 'blocked' });
      assert.deepEqual(await network, { cancel: true });
      assert.deepEqual(await capture, { cancel: true });
      assert.deepEqual(client.releaseReports, []);
      return;
    }
    client.events.reply({ type: 'decision', requestId: '42', allow: outcome !== 'block' });
    if (outcome === 'block') networkDecision({ id: heldNetwork.id, epoch: heldNetwork.epoch, decision: 'blocked' });
    assert.deepEqual(await network, { cancel: ['block', 'audit-denied'].includes(outcome) });
    if (outcome !== 'block') {
      assert.equal(released, false, 'B12 must hold until it receives the B13 audit result');
      if (outcome === 'new-credential') content.setCredentials(['Synthetic cart update']);
      if (outcome === 'replaced-document') content.replaceRoot();
      if (outcome === 'changed-worker') geckoWorker.registration.activeWorker.scriptSpec = new URL('/other-worker.js', page).href;
      if (outcome === 'changed-controller') content.setController(new URL('/other-worker.js', page).href);
      client.events.reply({ type: 'network-release', requestId: '42', allow: auditReceived });
    }
    assert.deepEqual(await capture, { cancel: outcome !== 'allow' });
    if (outcome === 'allow') {
      assert.equal(auditReceived, true);
      assert.deepEqual(client.screeningMessages.map(message => message.phase), ['preview', 'release', 'final-release']);
      assert.equal(client.events.headers(details), undefined);
      assert.deepEqual(client.events.headers(details), { cancel: true }, 'Final headers consume the approved channel once');
    }
    if (['new-credential', 'replaced-document', 'changed-worker', 'changed-controller'].includes(outcome)) {
      assert.equal(auditReceived, true);
      assert.equal(client.screeningMessages.at(-1).phase, 'final-release');
      assert.deepEqual(client.events.headers(details), { cancel: true });
    }
    if (outcome === 'changed-worker') assert.deepEqual(workerProofs, ['42', '42', '42']);
  });
}

test('worker request arming binds and reads the owned controller when the isolated navigator has no serviceWorker', async t => {
  for (const controller of [workerScript, null, 'https://another.invalid/worker.js']) {
    const content = contentFixture({ controller, initiallyBound: false, canBind: controller !== null,
      navigator: controller === null ? { serviceWorker: { controller: { scriptURL: workerScript } } } : {} });
    const messages = await content.arm();
    assert.deepEqual(messages, [{ type: 'lemma-bind-native-editor' },
      { type: 'lemma-hold-request', token, page, controller }]);

    const worker = geckoWorkerFixture();
    const client = fixture(t, undefined, worker.prove);
    await client.arm(null, page, false, { captureLiveWrite: true, cooperative: true, worker: true }, messages[1].controller);
    client.dispatch();
    client.click();
    const details = client.request({ tabId: -1, requestId: '42', timeStamp: client.advance() });
    const held = client.events.before(details);
    const preview = await client.preview();
    if (controller === workerScript) {
      assert.equal(preview?.worker, true);
      client.events.reply({ type: 'decision', requestId: details.requestId, allow: false });
    } else {
      assert.equal(preview, undefined);
      assert.deepEqual(client.screeningMessages, []);
    }
    assert.deepEqual(await held, { cancel: true });
  }
});

test('the content bridge consumes one exact cooperative release sequence', async () => {
  const content = contentFixture();
  const base = { type: 'lemma-mask-held', page, token, cooperative: true, requestId: '42',
    url: new URL('/cart/add', page).href, fields: [['Request body', 'Synthetic cart update', 'form']] };
  const screen = (phase, changes) => content.screen({ ...base, phase, ...changes });
  assert.equal(await screen('final-release'), undefined);
  assert.equal((await screen('preview')).phase, 'preview');
  assert.equal(await screen('final-release'), undefined);
  assert.equal(await screen('preview', { requestId: '43' }), undefined);
  assert.equal((await screen('release')).phase, 'release');
  assert.equal(await screen('release'), undefined);
  assert.equal(await screen('redisplay'), undefined);
  assert.equal(await screen('final-release', { requestId: '43' }), undefined);
  assert.equal(await screen('final-release', { url: new URL('/cart/add?changed=1', page).href }), undefined);
  assert.equal(await screen('final-release', { fields: [['Request body', 'Changed contents', 'form']] }), undefined);
  assert.equal(await screen('final-release', { cooperative: false }), undefined);
  assert.equal((await screen('final-release')).phase, 'final-release');
  assert.equal(await screen('final-release'), undefined);
  assert.equal(await screen('preview', { requestId: '43' }), undefined);
  await content.screen({ ...base, type: 'lemma-clear-held' });
  assert.equal(await screen('preview'), undefined);

  const refused = contentFixture();
  assert.equal((await refused.screen({ ...base, phase: 'preview' })).phase, 'preview');
  refused.setCredentials(['Synthetic cart update']);
  assert.equal((await refused.screen({ ...base, phase: 'release' })).masks[0][1], true);
  refused.setCredentials([]);
  assert.equal(await refused.screen({ ...base, phase: 'release' }), undefined);
  assert.equal(await refused.screen({ ...base, phase: 'final-release' }), undefined);
});

test('retiring a dispatched click with no request closes its transport and screening', async t => {
  const client = fixture(t);
  await client.arm();
  client.dispatch();
  client.events.reply({ type: 'close-port' });
  assert.deepEqual(client.cleared, [{ type: 'lemma-clear-held', token, page }]);
  assert.equal(client.port.disconnects, 1);
  assert.deepEqual(client.sent, []);
  client.events.reply({ type: 'close-port' });
  assert.equal(client.cleared.length, 1);
  assert.equal(client.port.disconnects, 1);
});

test('a cooperative request rechecks document and worker proofs after the B13 audit wait', async t => {
  for (const change of ['credentials', 'crop', 'source', 'worker', 'audit-timeout', 'retired']) {
    let changed = false;
    const client = fixture(t, fields => ({
      masks: fields.map(() => [false, changed && change === 'credentials']),
      sourceVisible: !(changed && change === 'source'),
      ...(changed && change === 'crop' && { cropProof: '555-666-777-888' }),
    }), async () => changed && change === 'worker' ? 'proof-controller' : 'proof-proved');
    await client.arm(null, page, false, { captureLiveWrite: true, cooperative: true, worker: true });
    client.dispatch();
    client.click();
    const details = client.request({ requestId: '42', tabId: -1, frameId: -1, timeStamp: client.advance() });
    const held = client.events.before(details);
    assert.equal((await client.preview()).type, 'held');
    client.events.reply({ type: 'decision', requestId: '42', allow: true });
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(client.releaseReports.length, 1);
    let released = false;
    void held.then(() => { released = true; });
    await Promise.resolve();
    assert.equal(released, false, 'Consent alone cannot finish the blocking listener');
    changed = true;
    if (change === 'audit-timeout') client.advance(3_001);
    else if (change === 'retired') client.events.reply({ type: 'close-port' });
    client.events.reply({ type: 'network-release', requestId: '42', allow: true });
    assert.deepEqual(await held, { cancel: true }, change);
  }
});

test('cooperative capture refuses an unknown encoding and checks the final browser headers', async t => {
  for (const encoding of [null, 'application/octet-stream', 'application/json']) {
    const client = fixture(t, undefined, undefined, { contentType: async () => encoding,
      native(message, events) {
        if (message.type === 'release-screened') events.reply({ type: 'network-release', requestId: '42', allow: true });
      } });
    await client.arm(null, page, false, { captureLiveWrite: true, cooperative: true });
    client.dispatch();
    client.click();
    const details = client.request({ requestId: '42', timeStamp: client.advance() });
    const held = client.events.before(details);
    const offer = await client.preview();
    if (encoding !== 'application/json') {
      assert.equal(offer, undefined);
      assert.deepEqual(await held, { cancel: true });
    } else {
      assert.equal(offer.type, 'held');
      client.events.reply({ type: 'decision', requestId: '42', allow: true });
      assert.deepEqual(await held, { cancel: false });
      assert.deepEqual(client.events.headers({ ...details, requestHeaders: [{ name: 'Content-Type', value: 'text/plain' }] }),
        { cancel: true }, 'A changed browser header cannot send the approved bytes under a different interpretation');
    }
  }
});

test('discovered fetch and beacon writes are screened and decided on the captured channel', async t => {
  for (const type of ['xmlhttprequest', 'beacon']) {
    const { request, arm, dispatch, click, preview, advance, events, sent } = fixture(t);
    await arm(null, page, false, { captureLiveWrite: true });
    dispatch();
    const details = request({ type, url: new URL('/cart/add?variant=one', page).href,
      requestHeaders: [{ name: 'Content-Type', value: 'text/plain;charset=UTF-8' }],
      requestBody: { raw: [{ bytes: new TextEncoder().encode('Synthetic cart update').buffer }] } });
    assert.deepEqual(events.before({ ...details, method: 'DELETE', requestId: 'delete' }), { cancel: true });
    assert.deepEqual(events.before({ ...details, url: 'https://other.invalid/cart/add', requestId: 'other-site' }), { cancel: true });
    assert.equal(events.before({ ...details, requestId: 'before-click' }), undefined);
    const early = events.headers({ ...details, requestId: 'before-click' });
    advance();
    click();
    assert.deepEqual(await early, { cancel: true });
    details.timeStamp = advance();
    assert.equal(events.before(details), undefined);
    const held = events.headers(details);
    const offer = await preview();
    assert.deepEqual(offer, { type: 'held', requestId: details.requestId, url: details.url, method: 'POST',
      fields: [['Request body', 'Synthetic cart update', 'form']], sourceVisible: true, cropProof });
    assert.deepEqual(events.before({ ...details, requestId: 'later' }), { cancel: true });
    events.reply({ type: 'decision', requestId: 'later', allow: true });
    assert.deepEqual(sent, []);
    events.reply({ type: 'decision', requestId: details.requestId, allow: type === 'xmlhttprequest' });
    assert.deepEqual(await held, { cancel: type === 'beacon' });
  }
});

test('a no-tab service-worker write needs browser ownership proof before it can be held and released', async t => {
  for (const retire of [false, true]) {
    let proven = true;
    const calls = [];
    const { arm, request, dispatch, click, advance, events, preview } = fixture(t, undefined, async (...proof) => {
      calls.push(proof);
      return proven && proof[0] === 'worker-write' ? 'proof-proved' : 'proof-principal';
    });
    await arm(null, page, false, { captureLiveWrite: true, worker: true });
    dispatch();
    click();
    const details = request({ tabId: -1, frameId: -1, requestId: 'worker-write',
      url: new URL('/cart/worker', page).href, timeStamp: advance() });
    assert.deepEqual(await events.before({ ...details, requestId: 'other-partition' }), { cancel: true });
    assert.equal(await events.before(details), undefined);
    const held = events.headers(details);
    assert.equal((await preview()).requestId, details.requestId);
    assert.deepEqual(calls, [['other-partition', 17, page, workerScript], ['worker-write', 17, page, workerScript]]);
    proven = !retire;
    events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    assert.deepEqual(await held, { cancel: retire });
    assert.deepEqual(calls.at(-1), ['worker-write', 17, page, workerScript]);
    events.response({ ...details, statusCode: 204 });
    assert.deepEqual(await preview(), retire ? undefined : { type: 'delivered', requestId: details.requestId });
  }
});

test('the privileged lookup requires the same Gecko channel principal, private context and active registration', async () => {
  const { prove, contentType, channel, document, principal, privateContext, registration } = geckoWorkerFixture();
  assert.equal(await contentType('42'), 'application/json');
  assert.equal(await contentType('042'), null);
  assert.equal(await contentType('9007199254740993'), null);
  channel.headers = [];
  assert.equal(await contentType('42'), null);
  channel.headers = [{ name: 'content-type', value: 'text/plain' }, { name: 'Content-Type', value: 'application/json' }];
  assert.equal(await contentType('42'), null);
  const check = () => prove('42', 17, page, workerScript);
  assert.equal(await check(), 'proof-proved');
  const unrelatedContext = { ...privateContext, geckoViewSessionContextId: 'different-private-context' };
  channel.loadInfo.triggeringPrincipal = { equals: () => false, originAttributes: unrelatedContext };
  assert.equal(await check(), 'proof-principal');
  channel.loadInfo.triggeringPrincipal = principal;
  channel.browserElement = {};
  assert.equal(await check(), 'proof-channel-context');
  delete channel.browserElement;
  privateContext.geckoViewSessionContextId = '';
  assert.equal(await check(), 'proof-private-partition');
  privateContext.geckoViewSessionContextId = 'drive-context';
  privateContext.privateBrowsingId = 0;
  assert.equal(await check(), 'proof-private-partition');
  privateContext.privateBrowsingId = 1;
  registration.unregistered = true;
  assert.equal(await check(), 'proof-registration');
  registration.unregistered = false;
  registration.activeWorker.scriptSpec = new URL('/unrelated-worker.js', page).href;
  assert.equal(await check(), 'proof-controller');
  registration.activeWorker.scriptSpec = workerScript;
  document.documentURI.spec = new URL('/another-document', page).href;
  assert.equal(await check(), 'proof-document');
});

test('private no-tab fetch cannot borrow the controlling registration without the service-worker channel flag', async t => {
  const worker = geckoWorkerFixture();
  assert.equal(await worker.prove('42', 17, page, workerScript), 'proof-proved');
  worker.channel.channel.loadFlags = 0;
  const client = fixture(t, undefined, worker.prove);
  await client.arm(null, page, false, { captureLiveWrite: true, cooperative: true, worker: true, workerProofTrace: true });
  client.dispatch();
  client.click();
  const details = client.request({ tabId: -1, frameId: 0, requestId: '42', timeStamp: client.advance() });
  assert.deepEqual(await client.events.before(details), { cancel: true });
  assert.equal(await client.preview(), undefined);
  assert.deepEqual(client.screeningMessages, []);
  assert.deepEqual(client.workerTrace, ['click-observed', 'candidate-observed', 'proof-started', 'proof-worker-flag']
    .map(phase => ({ type: 'worker-proof', phase })));
});

test('an attributed worker waits for MIME validation when the verified click arrives during its capture', async t => {
  const worker = geckoWorkerFixture();
  const mime = Promise.withResolvers();
  const readingMime = Promise.withResolvers();
  const client = fixture(t, undefined, worker.prove, { contentType() {
    readingMime.resolve();
    return mime.promise;
  } });
  await client.arm(null, page, false, { captureLiveWrite: true, cooperative: true, worker: true, workerProofTrace: true });
  client.dispatch();
  const clickTime = client.advance();
  const details = client.request({ tabId: -1, frameId: 0, requestId: '42', timeStamp: client.advance() });
  const held = client.events.before(details);
  await readingMime.promise;
  client.click(clickTime);
  assert.equal(await client.preview(), undefined);
  assert.deepEqual(client.screeningMessages, []);
  assert.equal(client.port.disconnects, 0);
  mime.resolve('application/json');
  const preview = await client.preview();
  assert.equal(preview.type, 'held');
  assert.equal(preview.worker, true);
  assert.deepEqual(preview.fields, [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']]);
  client.events.reply({ type: 'decision', requestId: details.requestId, allow: false });
  assert.deepEqual(await held, { cancel: true });
  assert.deepEqual(client.workerTrace, ['candidate-observed', 'proof-started', 'proof-proved', 'click-observed',
    'mime-read', 'preview-started', 'preview-ready'].map(phase => ({ type: 'worker-proof', phase })));
});

test('worker diagnostics separate unavailable body and MIME without returning request data', async t => {
  for (const trace of [true, false]) for (const readableBody of [true, false]) {
    const worker = geckoWorkerFixture();
    const client = fixture(t, undefined, worker.prove, { contentType: async () => null });
    await client.arm(null, page, false,
      { captureLiveWrite: true, cooperative: true, worker: true, workerProofTrace: trace });
    client.dispatch();
    client.click();
    const details = client.request({ tabId: -1, frameId: 0, requestId: '42', timeStamp: client.advance(),
      ...(!readableBody && { requestBody: { error: 'synthetic upload stream failure' } }) });
    assert.deepEqual(await client.events.before(details), { cancel: true });
    assert.deepEqual(client.screeningMessages, []);
    const phases = ['click-observed', 'candidate-observed', 'proof-started', 'proof-proved',
      readableBody ? 'mime-refused' : 'body-refused'];
    assert.deepEqual(client.workerTrace, trace ? phases.map(phase => ({ type: 'worker-proof', phase })) : []);
  }
});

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

  const second = fixture(t, undefined, undefined, { bindingToken: '22222222-2222-4222-8222-222222222222' });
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

for (const [method, form] of [['POST', false], ['POST', true], ['DELETE', false]]) {
  const transport = form ? 'form POST' : `script ${method}`;
  test(`a cooperative ${transport} passkey waits for B13 audit and a final proof`, { timeout: 5_000 }, async t => {
    await checkCooperativePasskey(t, method, form);
  });
}

async function checkCooperativePasskey(t, method, form) {
  const endpoint = new URL(form ? '/mail/send?kind=fixture' : '/settings/account?kind=fixture', page).href;
  const contentType = form ? 'application/x-www-form-urlencoded' : 'application/json';
  const formData = { to: ['reader@fixture.invalid'], subject: ['Fixture message'], body: ['Synthetic note'] };
  const auditStarted = Promise.withResolvers();
  const auditStored = Promise.withResolvers();
  const finalStarted = Promise.withResolvers();
  const finalProof = Promise.withResolvers();
  const content = contentFixture();
  let vote;
  const guard = bridge(event => {
    assert.equal(event.type, 'hold-owned');
    assert.equal(event.browserRequestId, '42');
    assert.equal(event.method, method);
    assert.equal(event.url, endpoint);
    assert.equal(event.tab, 17);
    assert.equal(event.action, 'form.submit');
    return new Promise(resolve => { vote = () => resolve({ id: event.id, epoch: event.epoch, decision: 'allow' }); });
  }, { async audit(message) {
    assert.equal(message.reason, 'owned-write');
    auditStarted.resolve();
    await auditStored.promise;
    return { id: message.id, epoch: message.epoch, audited: true };
  } });
  t.after(guard.disconnect);
  const guarded = form || method === 'DELETE' ? [{ method, url: endpoint, action: 'form.submit' }] : [];
  await guard.configure('drive', { site: new URL(page).origin, safe: [], guarded, gatewayHosts: [], ownedWrites: true });
  const client = fixture(t, undefined, undefined, {
    contentType: async () => contentType,
    async screenContent(message) {
      if (message.phase === 'final-release') {
        finalStarted.resolve();
        await finalProof.promise;
      }
      return content.screen(message);
    },
    native(message) { if (message.type === 'release-screened') vote(); },
  });
  await client.arm(method, endpoint, form, { cooperative: true });
  client.dispatch();
  client.click();
  const { events } = client;
  const details = client.request({ requestId: '42', method, url: endpoint,
    type: form ? 'main_frame' : 'xmlhttprequest', requestHeaders: [{ name: 'Content-Type', value: contentType }],
    ...(form && { requestBody: { formData } }) });
  const network = guard.request(details);
  const decision = events.before(details);
  let released = false;
  void decision.then(() => { released = true; });
  const offer = await client.preview();
  assert.deepEqual(offer, { type: 'held', requestId: details.requestId, url: endpoint, method, tab: 17, worker: false,
    fields: form ? [['to', 'reader@fixture.invalid', 'form'], ['subject', 'Fixture message', 'form'],
      ['body', 'Synthetic note', 'form']] : [['item', '"lab=book"', 'string'], ['quantity', '2', 'number']],
    sourceVisible: true, cropProof });
  client.allowPasskey(details);
  await auditStarted.promise;
  const premature = client.grant(details);
  events.reply(premature);
  events.reply({ type: 'network-release', requestId: '43', allow: true });
  await client.preview();
  assert.equal(released, false);
  assert.deepEqual(client.screeningMessages.map(message => message.phase), ['preview', 'release']);
  assert.deepEqual(guard.audits(), []);

  auditStored.resolve();
  assert.deepEqual(await network, { cancel: false });
  assert.equal(guard.audits().length, 1);
  events.reply({ type: 'network-release', requestId: details.requestId, allow: true });
  await finalStarted.promise;
  events.reply(premature);
  await client.preview();
  assert.equal(released, false);
  assert.deepEqual(client.releaseReports.map(message => message.type), ['release-screened']);

  finalProof.resolve();
  await client.preview();
  assert.deepEqual(client.releaseReports, [
    { type: 'release-screened', requestId: details.requestId, sourceVisible: true, cropProof },
    { type: 'release-final-screened', requestId: details.requestId, sourceVisible: true, cropProof },
  ]);
  const authorization = client.grant(details);
  events.reply({ ...authorization, requestId: '43' });
  events.reply({ ...authorization, token: '22222222-2222-4222-8222-222222222222' });
  await Promise.resolve();
  assert.equal(released, false);
  client.advance(999);
  events.reply(authorization);
  assert.deepEqual(await decision, { cancel: false });
  assert.equal(events.headers(details), undefined);
  events.reply(authorization);
  assert.deepEqual(events.headers(details), { cancel: true });
  events.response({ ...details, statusCode: 201 });
  events.response({ ...details, statusCode: 201 });
  assert.deepEqual(client.sent, [{ type: 'delivered', requestId: details.requestId }]);
}

test('cooperative native POST and DELETE refuse plaintext and unsigned decisions', { timeout: 5_000 }, async t => {
  for (const [method, form] of [['POST', true], ['DELETE', false]]) {
    const content = contentFixture();
    const encoding = form ? 'application/x-www-form-urlencoded' : 'application/json';
    const client = fixture(t, undefined, undefined, { contentType: async () => encoding, screenContent: content.screen });
    const details = client.request({ method, type: form ? 'main_frame' : 'xmlhttprequest',
      ...(form && { requestBody: { formData: { message: ['synthetic'] } } }) });
    await client.arm(method, details.url, form, { cooperative: true });
    client.dispatch();
    client.click();
    details.timeStamp = client.advance();
    const text = { ...details, requestId: '43', requestBody: {
      raw: [{ bytes: new TextEncoder().encode('Synthetic opaque body').buffer }],
    } };
    assert.deepEqual(client.events.before(text), { cancel: true }, method);
    assert.deepEqual(client.screeningMessages, [], method);
    const capture = client.events.before(details);
    assert.equal((await client.preview()).type, 'held', method);
    client.events.reply({ type: 'decision', requestId: details.requestId, allow: true });
    client.events.reply({ type: 'network-release', requestId: details.requestId, allow: true });
    assert.deepEqual(await capture, { cancel: true }, method);
    assert.deepEqual(client.releaseReports, [], method);
    assert.deepEqual(client.events.headers(details), { cancel: true }, method);
  }
});

test('a cooperative write cannot use an approval that expires during B13 audit', async t => {
  const client = fixture(t);
  const { details, decision } = await client.hold({ cooperative: true });
  const expired = client.grant(details);
  client.allowPasskey(details);
  await client.preview();
  assert.deepEqual(client.releaseReports.map(message => message.type), ['release-screened']);
  client.advance(1_000);
  client.events.reply({ type: 'network-release', requestId: details.requestId, allow: true });
  await client.preview();
  assert.deepEqual(client.releaseReports.map(message => message.type), ['release-screened', 'release-final-screened']);
  client.events.reply(expired);
  assert.deepEqual(await decision, { cancel: true });
  assert.deepEqual(client.events.headers(details), { cancel: true });
  client.events.response({ ...details, statusCode: 201 });
  assert.deepEqual(client.sent, []);
});

test('a cooperative passkey never requests a grant if the final source, controller or worker proof changes', async t => {
  for (const change of ['source', 'controller', 'registration']) {
    const content = contentFixture({ controller: workerScript });
    const worker = geckoWorkerFixture();
    let sourceWithheld = false;
    const client = fixture(t, undefined, worker.prove, { contentType: worker.contentType, async screenContent(message) {
      const proof = await content.screen(message);
      return sourceWithheld && proof ? { ...proof, sourceVisible: false } : proof;
    } });
    const { details, decision } = await client.hold({ cooperative: true, captureLiveWrite: true, worker: true },
      { requestId: '42', tabId: -1, frameId: -1 });
    client.allowPasskey(details);
    await client.preview();
    if (change === 'source') sourceWithheld = true;
    if (change === 'controller') content.setController(new URL('/next-worker.js', page).href);
    if (change === 'registration') worker.registration.activeWorker.scriptSpec = new URL('/next-worker.js', page).href;
    client.events.reply({ type: 'network-release', requestId: details.requestId, allow: true });
    assert.deepEqual(await decision, { cancel: true }, change);
    assert.deepEqual(client.screeningMessages.map(message => message.phase), ['preview', 'release', 'final-release']);
    assert.deepEqual(client.releaseReports.map(message => message.type), ['release-screened']);
    client.events.reply(client.grant(details));
    assert.deepEqual(client.events.headers(details), { cancel: true });
  }
});

test('only the exact request can pass cooperative headers and only within both passkey deadlines', async t => {
  for (const wallRollback of [false, true]) {
    const client = fixture(t);
    const { details, decision } = await client.hold({ cooperative: true });
    client.allowPasskey(details);
    await client.preview();
    client.events.reply({ type: 'network-release', requestId: details.requestId, allow: true });
    await client.preview();
    assert.equal(client.releaseReports.at(-1).type, 'release-final-screened');
    client.events.reply(client.grant(details));
    assert.deepEqual(await decision, { cancel: false });
    assert.deepEqual(client.events.headers({ ...details, url: new URL('/different-write', page).href }), { cancel: true });
    client.advance(1_000);
    if (wallRollback) client.moveWallClock(-5_000);
    assert.deepEqual(client.events.headers(details), { cancel: true });
    client.events.response({ ...details, statusCode: 201 });
    assert.deepEqual(client.sent, []);
  }
});

test('an exact planned GET needs a visible source through release screening', async t => {
  const client = fixture(t, (fields, message) => ({ masks: fields.map(() => [false, false]),
    sourceVisible: message.phase === 'preview' }));
  const { details, decision } = await client.hold({ cooperative: true }, { method: 'GET', type: 'main_frame', requestBody: undefined });
  client.events.reply({ type: 'decision', requestId: details.requestId, allow: true });
  assert.deepEqual(await decision, { cancel: true });
  assert.deepEqual(client.releaseReports, []);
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
  const content = contentFixture();
  const { request, arm, dispatch, click, preview, events, releaseReports, sent } = fixture(t,
    undefined, undefined, { screenContent: content.screen });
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

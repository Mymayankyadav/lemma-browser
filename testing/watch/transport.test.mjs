// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const viewRoot = new URL('../../guard-extension/view/lemma-view/', import.meta.url);
const [manifest, fixtureManifest, view, schema] = await Promise.all([
  readFile(new URL('manifest.json', viewRoot), 'utf8').then(JSON.parse),
  readFile(new URL('fixture-extension/manifest.json', import.meta.url), 'utf8').then(JSON.parse),
  readFile(new URL('view.js', viewRoot), 'utf8'),
  readFile(new URL('../../agent/watch/watch-command.schema.json', import.meta.url), 'utf8').then(JSON.parse),
]);

const availableGuard = async () => ({ active: true, finish: async () => true });
const update = () => new Promise(resolve => setImmediate(resolve));

test('the installed Watch extension excludes private tabs and upgrades the saved-filter-only version', () => {
  for (const extension of [manifest, fixtureManifest]) {
    assert.equal(extension.incognito, 'not_allowed');
    assert.equal(extension.version, '1.4');
  }
});

test('the supplemental frame input observer sends only a trusted-input signal', async () => {
  for (const extension of [manifest, fixtureManifest]) {
    const input = extension.content_scripts.find(script => script.js.includes('owner-input.js'));
    assert.ok(input);
    assert.equal(input.all_frames, true);
    assert.equal(input.match_about_blank, true);
    assert.equal(input.match_origin_as_fallback, true);
    assert.equal(input.run_at, 'document_start');
    assert.deepEqual(input.matches, ['http://*/*', 'https://*/*']);
    assert.equal(extension.content_scripts.find(script => script.js.includes('view.js')).all_frames, false);
  }
  const handlers = new Map();
  const sent = [];
  const source = await readFile(new URL('owner-input.js', viewRoot), 'utf8');
  runInNewContext(source, {
    document: { addEventListener(type, handler, capture) { assert.equal(capture, true); handlers.set(type, handler); } },
    browser: { runtime: { sendNativeMessage(channel, payload) {
      sent.push([channel, JSON.parse(JSON.stringify(payload))]);
      return Promise.resolve();
    } } },
  });
  for (const handler of handlers.values()) handler({ isTrusted: false, target: 'private fixture' });
  assert.deepEqual(sent, []);
  handlers.get('pointerdown')({ isTrusted: true, target: 'private iframe fixture' });
  handlers.get('keydown')({ isTrusted: true, key: 'private key' });
  assert.deepEqual(sent, [
    ['lemma.watch_input', { type: 'owner-input' }], ['lemma.watch_input', { type: 'owner-input' }],
  ]);
});

test('Watch schema and content adapter expose the same closed view vocabulary', () => {
  assert.equal(schema.additionalProperties, false);
  assert.deepEqual(schema.required, ['op', 'snapshot', 'items']);
  assert.deepEqual(schema.properties.op.enum, ['hide', 'dim', 'highlight', 'reorder']);
  assert.equal(schema.properties.items.uniqueItems, true);
  assert.deepEqual(manifest.background, { page: 'background.html', persistent: true });
  assert.deepEqual(manifest.permissions, ['geckoViewAddons', 'nativeMessaging', 'nativeMessagingFromContent',
    'webRequest', 'webRequestBlocking', '<all_urls>']);
  const { validCommand } = runInNewContext(view + '\nlemmaWatchView');
  const positive = { op: 'reorder', snapshot: '123-456-789:2', items: ['e2', 'e1'] };
  const probe = [positive,
    { ...positive, op: 'click' }, { ...positive, op: 'type' }, { ...positive, text: 'extra' },
    { ...positive, snapshot: 'stale' }, { ...positive, items: ['e1', 'e1'] }, { ...positive, items: ['#css'] },
    { ...positive, items: [] }, { ...positive, items: [1] }, { ...positive, items: Array.from({ length: 101 }, (_, n) => 'e' + (n + 1)) }];
  assert.deepEqual(probe.map(command => Boolean(validCommand(command))), [true, ...Array(probe.length - 1).fill(false)]);
});

test('Watch port serializes mixed fields and clears the chat view before peer close', async () => {
  function element() {
    const attrs = new Map();
    return {
      getAttribute: name => attrs.get(name) ?? null,
      hasAttribute: name => attrs.has(name),
      setAttribute: (name, value) => attrs.set(name, value),
      removeAttribute: name => attrs.delete(name),
    };
  }
  const heading = element();
  const link = element();
  const cards = { e1: heading, e2: link };
  const { start } = runInNewContext(view + '\nlemmaWatchView', {
    document: { documentElement: element(), hidden: false, querySelectorAll: () => [heading, link], addEventListener() {} },
    window: { addEventListener() {} },
    setTimeout: () => 1, clearTimeout() {},
    MutationObserver: class { observe() {} takeRecords() { return []; } },
    lemmaPageMap: {
      read: ({ scope }) => ({ id: scope === 'viewport' ? '123-456-789:1' : '123-456-789:2', elements: [
        { ref: 'e1', role: 'heading', name: 'Fixture heading' },
        { ref: 'e2', role: 'link', name: 'Fixture link', href: 'https://fixture.invalid/item' },
      ] }),
      currentTarget: ref => ({ node: { closest: () => cards[ref] } }),
    },
  });
  let receive, disconnected = false;
  const messages = [];
  start(() => new URL('https://www.amazon.in/s'), () => ({
    onMessage: { addListener: listener => { receive = listener; } },
    onDisconnect: { addListener() {} },
    postMessage: message => { messages.push(message); },
    disconnect: () => { disconnected = true; },
  }), async () => [], availableGuard);
  await receive({ type: 'start' });
  await receive({ type: 'read', request: 1 });
  assert.equal(typeof messages[0], 'string');
  assert.deepEqual(JSON.parse(messages[0]), { request: 1, data: {
    snapshot: '123-456-789:2', untrusted: true, items: [
      { ref: 'e1', name: 'Fixture heading', href: null },
      { ref: 'e2', name: 'Fixture link', href: 'https://fixture.invalid/item' },
    ],
  } });

  const prepare = { type: 'prepare-view', request: 2, command: { op: 'dim', snapshot: '123-456-789:2', items: ['e1'] } };
  await receive(prepare);
  assert.deepEqual(JSON.parse(messages[1]), { request: 2, type: 'guard-armed' });
  assert.equal(heading.getAttribute('data-lemma-watch-effect'), null);
  await receive({ type: 'dispatch-view', request: 2 });
  assert.deepEqual(JSON.parse(messages[2]), { request: 2, type: 'guard-settled', data: true });
  assert.equal(heading.getAttribute('data-lemma-watch-effect'), 'dim');
  await receive({ type: 'close-port' });
  assert.equal(disconnected, true);
  assert.equal(heading.getAttribute('data-lemma-watch-effect'), null);
  await receive(prepare);
  assert.equal(messages.length, 3);
});

function mutationFixture(filters = [], withChip = false, options = {}) {
  const rootAttrs = new Map();
  function makeCard(name) {
    const attrs = new Map();
    const link = { getAttribute: name => name === 'href' ? card.titleHref : null };
    const heading = { get textContent() { return card.name; },
      querySelector: () => card.titleHref && !card.titleOutside ? link : null,
      closest: () => card.titleHref && card.titleOutside ? link : null,
    };
    const card = {
    name, source: null, kind: null, titleHref: null, titleOutside: false, adAncestor: false,
    getAttribute: name => attrs.get(name) ?? null,
    setAttribute: (name, value) => attrs.set(name, value),
    removeAttribute: name => attrs.delete(name),
    querySelector: selector => selector === 'a[href^="/shorts/"]' ? (card.kind === 'short' ? {} : null) :
      selector === 'a[href^="/watch"]' ? (card.kind === 'video' ? {} : null) :
      selector.startsWith('.puis-sponsored-label-text') ? (card.kind === 'sponsored' ? {} : null) :
      selector === 'h2' || selector.includes('h3') ? heading :
      card.source === null ? null : { textContent: card.source },
    matches: () => false,
    closest: selector => selector.includes('AdHolder')
      ? (card.adAncestor || attrs.get('class') === 'AdHolder' ? card : null) : card,
    contains: node => node === card,
  };
    return card;
  }
  const card = makeCard('First rendered result');
  const cards = options.twoCards ? [card, makeCard('Second rendered result')] : [card];
  let observer, receive;
  let chip;
  const records = [];
  const messages = new Map();
  let sequence = 0;
  let connections = 0;
  const timers = new Map();
  let timerSequence = 0;
  const { start } = runInNewContext(view + '\nlemmaWatchView', {
    URL,
    document: { documentElement: {
      hasAttribute: name => rootAttrs.has(name), setAttribute: (name, value) => rootAttrs.set(name, value),
      removeAttribute: name => rootAttrs.delete(name),
    }, hidden: false, querySelectorAll: () => cards, addEventListener() {},
    body: withChip ? { append: node => { node.isConnected = true; } } : undefined,
    createElement: name => {
      const styles = new Map();
      const node = { style: { setProperty: (name, value, priority) => styles.set(name, [value, priority]) }, styles,
        remove() { this.isConnected = false; }, setAttribute() {}, addEventListener() {},
        attachShadow: () => ({
          set adoptedStyleSheets(value) { throw new Error('Not allowed to define cross-origin object as property on XrayWrapper'); },
          append: child => { chip = child; },
        }),
      };
      return node;
    } },
    window: { addEventListener() {} },
    setTimeout: callback => { const id = ++timerSequence; timers.set(id, callback); return id; },
    clearTimeout: id => timers.delete(id),
    CSSStyleSheet: class { replaceSync() {} },
    MutationObserver: class {
      constructor(callback) { observer = callback; }
      observe() {}
      takeRecords() { return records.splice(0); }
    },
    lemmaPageMap: {
      read: () => ({ id: '123-456-789:' + (++sequence), elements: cards.map((item, index) =>
        ({ ref: 'e' + (index + 1), role: 'heading', name: item.name })) }),
      currentTarget: ref => ({ node: cards[Number(ref.slice(1)) - 1] }),
    },
  });
  let url = new URL(options.site === 'youtube' ? 'https://www.youtube.com/results' : 'https://www.amazon.in/s');
  start(() => url, () => {
    connections++;
    return {
    onMessage: { addListener: callback => { receive = callback; } }, onDisconnect: { addListener() {} },
    postMessage: wire => { const message = JSON.parse(wire); messages.set(message.request, message); },
    disconnect() {},
  }; }, async () => filters, options.acquireGuard ?? availableGuard);
  return { card, cards, records, async mutate(target = card) {
    observer([{ target }]);
    await update();
  }, connections: () => connections,
    navigate(next) { url = new URL(next, url); },
    runNextTimer: () => { const [id, callback] = timers.entries().next().value; timers.delete(id); callback(); },
    paintReady: () => rootAttrs.has('data-lemma-watch-ready'), chip: () => chip,
    async send(message) {
      messages.delete(message.request);
      if (message.type === 'apply') {
        await receive({ ...message, type: 'prepare-view' });
        const type = messages.get(message.request)?.type;
        if (type === 'guard-refused') return false;
        if (type !== 'guard-armed') return undefined;
        await receive({ type: 'dispatch-view', request: message.request });
      } else await receive(message);
      return messages.get(message.request)?.data;
    } };
}

test('plain and formatted titles match plain and spaced saved filters', async () => {
  for (const contains of ['First rendered result', '  FIRST   rendered  result ']) {
    const fixture = mutationFixture([{ site: 'amazon', field: 'title', contains, effect: 'hide' }], true, { twoCards: true });
    fixture.cards[1].name = 'First\n    rendered\tresult';
    await fixture.send({ type: 'start' });
    await fixture.send({ type: 'read', request: 1 });
    assert.deepEqual(fixture.cards.map(card => card.getAttribute('data-lemma-watch-effect')), ['hide', 'hide']);
    assert.equal(fixture.chip().textContent, '2 hidden · Show');
  }
});

test('a refused or late lease cannot start a view action', async () => {
  let resolveArm;
  let arm = () => null;
  const fixture = mutationFixture([], false, { acquireGuard: async () => arm() });
  await fixture.send({ type: 'start' });
  const snapshot = await fixture.send({ type: 'read', request: 1 });
  const command = { op: 'dim', snapshot: snapshot.snapshot, items: ['e1'] };
  assert.equal(await fixture.send({ type: 'apply', request: 2, command }), false);
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);

  arm = () => new Promise(resolve => { resolveArm = resolve; });
  const pending = fixture.send({ type: 'apply', request: 3, command });
  await update();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
  await fixture.send({ type: 'pause' });
  const canceled = [];
  resolveArm({ active: true, async finish(used) { canceled.push(used); return true; } });
  assert.equal(await pending, undefined);
  assert.deepEqual(canceled, [false]);
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
});

test('pause, peer close and a changed history URL wait for a restoration lease', async () => {
  for (const reason of ['pause', 'close-port', 'new-url']) {
    let resolveRestore;
    const fixture = mutationFixture([], false, { acquireGuard: async restoring => restoring
      ? new Promise(resolve => { resolveRestore = resolve; }) : availableGuard() });
    await fixture.send({ type: 'start' });
    const snapshot = await fixture.send({ type: 'read', request: 1 });
    const command = { op: 'dim', snapshot: snapshot.snapshot, items: ['e1'] };
    assert.equal(await fixture.send({ type: 'apply', request: 2, command }), true);
    let cleanup;
    if (reason === 'new-url') {
      fixture.navigate('?k=next');
      fixture.runNextTimer();
    } else cleanup = fixture.send({ type: reason });
    await update();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'dim');
    const covered = [];
    resolveRestore({ active: true, async finish(used) { covered.push(used); return true; } });
    await cleanup;
    await update();
    assert.deepEqual(covered, [true]);
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
  }
});

test('a pending hydration field stays hidden until the saved filter can decide', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'source', contains: 'seller', effect: 'hide' }]);
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
  fixture.card.source = 'Fixture seller';
  await fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide');
  fixture.card.source = 'Different source';
  await fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
});

test('a recycled card drops its old effects and refuses the old snapshot synchronously', async () => {
  const fixture = mutationFixture();
  await fixture.send({ type: 'start' });
  const first = await fixture.send({ type: 'read', request: 1 });
  const command = { op: 'dim', snapshot: first.snapshot, items: ['e1'] };
  assert.equal(await fixture.send({ type: 'apply', request: 2, command }), true);
  fixture.card.name = 'Second rendered result';
  fixture.records.push({ target: fixture.card });
  assert.equal(await fixture.send({ type: 'apply', request: 3, command }), false);
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
  const second = await fixture.send({ type: 'read', request: 4 });
  assert.equal(second.items[0].name, 'Second rendered result');
  assert.equal(await fixture.send({ type: 'apply', request: 5, command: { ...command, snapshot: second.snapshot } }), true);
});

test('the hidden-items chip works when Gecko refuses adoptedStyleSheets through an Xray wrapper', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'title', contains: 'rendered', effect: 'hide' }], true);
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide');
  assert.equal(fixture.paintReady(), true);
  assert.equal(fixture.chip().textContent, '1 hidden · Show');
  assert.deepEqual(fixture.chip().styles.get('min-height'), ['36px', 'important']);
});

test('unknown Shorts metadata stays hidden until the generic lockup identifies its video kind', async () => {
  const fixture = mutationFixture([{ site: 'youtube', field: 'kind', contains: 'short', effect: 'hide' }], true, { site: 'youtube' });
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
  assert.equal(fixture.chip().textContent, '1 hidden · Show');
  fixture.card.kind = 'short';
  await fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide');
  fixture.card.kind = 'video';
  await fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
});

test('an Amazon card stays pending until its sponsored-kind label hydrates', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }], true);
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
  assert.equal(fixture.chip().textContent, '1 hidden · Show');
  fixture.card.kind = 'sponsored';
  await fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide');
});

test('Amazon Sponsored filters keep complete organic cards visible beside an ambiguous card', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }], true,
    { twoCards: true });
  fixture.card.setAttribute('data-asin', 'B0FAKE0001');
  fixture.card.titleHref = '/Fixture-product/dp/B0FAKE0001/ref=sr_1_1';
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
  assert.equal(fixture.cards[1].getAttribute('data-lemma-watch-effect'), 'pending');
  assert.equal(fixture.chip().textContent, '1 hidden · Show');
  fixture.cards[1].kind = 'sponsored';
  await fixture.mutate(fixture.cards[1]);
  assert.equal(fixture.cards[1].getAttribute('data-lemma-watch-effect'), 'hide');
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
});

test('Amazon ad markers take precedence over complete product metadata before a label hydrates', async () => {
  for (const marker of ['card', 'ancestor', 'click', 'path-ref', 'query-ref', 'query-ref-underscore']) {
    const fixture = mutationFixture([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }], true);
    fixture.card.setAttribute('data-asin', 'B0FAKE0001');
    fixture.card.titleHref = '/Fixture-product/dp/B0FAKE0001/ref=sr_1_1';
    if (marker === 'card') fixture.card.setAttribute('class', 'AdHolder');
    if (marker === 'ancestor') fixture.card.adAncestor = true;
    if (marker === 'click') fixture.card.titleHref = '/sspa/click?url=%2Fdp%2FB0FAKE0001';
    if (marker === 'path-ref') fixture.card.titleHref = '/dp/B0FAKE0001/ref=sspa_dk_1';
    if (marker === 'query-ref') fixture.card.titleHref += '?ref=sspa_dk_1';
    if (marker === 'query-ref-underscore') fixture.card.titleHref += '?ref_=sspa_dk_1&ref=sr_1_1';
    await fixture.send({ type: 'start' });
    await fixture.send({ type: 'read', request: 1 });
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide', marker);
  }
});

test('Amazon organic kind waits for matching ASIN and same-store title metadata', async () => {
  for (const titleOutside of [false, true]) {
    const fixture = mutationFixture([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }]);
    fixture.card.titleOutside = titleOutside;
    fixture.card.titleHref = '/Fixture-product/dp/B0FAKE0001/ref=sr_1_1';
    await fixture.send({ type: 'start' });
    await fixture.send({ type: 'read', request: 1 });
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
    fixture.card.setAttribute('data-asin', 'B0FAKE0001');
    await fixture.mutate();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
    fixture.card.setAttribute('aria-busy', 'true');
    await fixture.mutate();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
    fixture.card.setAttribute('aria-busy', 'false');
    await fixture.mutate();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
    fixture.card.titleHref = 'https://unrelated.invalid/dp/B0FAKE0001/ref=sr_1_1';
    await fixture.mutate();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
    fixture.card.titleHref = '/Fixture-product/dp/B0FAKE0002/ref=sr_1_1';
    await fixture.mutate();
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
  }
});

test('an ordinary direct Amazon product link does not need a tracking rank to remain visible', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'kind', contains: 'sponsored', effect: 'hide' }]);
  fixture.card.setAttribute('data-asin', 'B0FAKE0001');
  fixture.card.titleHref = '/dp/B0FAKE0001';
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), null);
});

test('a Watch DIM command takes effect over a saved highlight and pause restores the saved view', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'title', contains: 'first rendered', effect: 'highlight' }]);
  await fixture.send({ type: 'start' });
  const snapshot = await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'highlight');
  assert.equal(await fixture.send({ type: 'apply', request: 2,
    command: { op: 'dim', snapshot: snapshot.snapshot, items: ['e1'] } }), true);
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'dim');
  await fixture.send({ type: 'pause' });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'highlight');
});

test('a missing field for dim or highlight does not make a result invisible', async () => {
  for (const effect of ['dim', 'highlight']) {
    const fixture = mutationFixture([{ site: 'amazon', field: 'source', contains: 'seller', effect }], true);
    await fixture.send({ type: 'start' });
    await fixture.send({ type: 'read', request: 1 });
    assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), effect);
    assert.equal(fixture.chip(), undefined);
  }
});

test('effects on other cards remain bound after the snapshot was already invalidated', async () => {
  const fixture = mutationFixture([], false, { twoCards: true });
  await fixture.send({ type: 'start' });
  const snapshot = await fixture.send({ type: 'read', request: 1 });
  assert.equal(await fixture.send({ type: 'apply', request: 2,
    command: { op: 'dim', snapshot: snapshot.snapshot, items: ['e2'] } }), true);
  fixture.card.name = 'Changed first result';
  await fixture.mutate();
  assert.equal(fixture.cards[1].getAttribute('data-lemma-watch-effect'), 'dim');
  fixture.cards[1].name = 'Replacement second result';
  await fixture.mutate(fixture.cards[1]);
  assert.equal(fixture.cards[1].getAttribute('data-lemma-watch-effect'), null);
});

test('Watch can reconnect and start a fresh owner session on the same document', async () => {
  const fixture = mutationFixture();
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  await fixture.send({ type: 'close-port' });
  assert.equal(fixture.connections(), 1);
  fixture.runNextTimer();
  assert.equal(fixture.connections(), 2);
  assert.equal(fixture.paintReady(), true);
  await fixture.send({ type: 'start' });
  assert.equal((await fixture.send({ type: 'read', request: 2 })).items[0].name, 'First rendered result');
});

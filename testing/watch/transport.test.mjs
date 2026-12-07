// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const viewRoot = new URL('../../guard-extension/view/lemma-view/', import.meta.url);
const [manifest, view, schema] = await Promise.all([
  readFile(new URL('manifest.json', viewRoot), 'utf8').then(JSON.parse),
  readFile(new URL('view.js', viewRoot), 'utf8'),
  readFile(new URL('../../agent/watch/watch-command.schema.json', import.meta.url), 'utf8').then(JSON.parse),
]);

test('Watch schema and content adapter expose the same closed view vocabulary', () => {
  assert.equal(schema.additionalProperties, false);
  assert.deepEqual(schema.required, ['op', 'snapshot', 'items']);
  assert.deepEqual(schema.properties.op.enum, ['hide', 'dim', 'highlight', 'reorder']);
  assert.equal(schema.properties.items.uniqueItems, true);
  assert.deepEqual(manifest.background.scripts, ['settings.js']);
  assert.deepEqual(manifest.permissions, ['geckoViewAddons', 'nativeMessaging', 'nativeMessagingFromContent']);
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
  }), async () => []);
  await receive({ type: 'start' });
  await receive({ type: 'read', request: 1 });
  assert.equal(typeof messages[0], 'string');
  assert.deepEqual(JSON.parse(messages[0]), { request: 1, data: {
    snapshot: '123-456-789:2', untrusted: true, items: [
      { ref: 'e1', name: 'Fixture heading', href: null },
      { ref: 'e2', name: 'Fixture link', href: 'https://fixture.invalid/item' },
    ],
  } });

  const apply = { type: 'apply', request: 2, command: { op: 'dim', snapshot: '123-456-789:2', items: ['e1'] } };
  await receive(apply);
  assert.deepEqual(JSON.parse(messages[1]), { request: 2, data: true });
  assert.equal(heading.getAttribute('data-lemma-watch-effect'), 'dim');
  await receive({ type: 'close-port' });
  assert.equal(disconnected, true);
  assert.equal(heading.getAttribute('data-lemma-watch-effect'), null);
  await receive(apply);
  assert.equal(messages.length, 2);
});

function mutationFixture(filters = [], withChip = false) {
  const attrs = new Map();
  const rootAttrs = new Map();
  const card = {
    name: 'First rendered result', source: null,
    getAttribute: name => attrs.get(name) ?? null,
    setAttribute: (name, value) => attrs.set(name, value),
    removeAttribute: name => attrs.delete(name),
    querySelector: selector => selector === 'h2' ? { textContent: card.name } :
      card.source === null ? null : { textContent: card.source },
    closest: () => card,
    contains: node => node === card,
  };
  let observer, receive;
  let chip;
  const records = [];
  const messages = new Map();
  let sequence = 0;
  const { start } = runInNewContext(view + '\nlemmaWatchView', {
    document: { documentElement: {
      hasAttribute: name => rootAttrs.has(name), setAttribute: (name, value) => rootAttrs.set(name, value),
      removeAttribute: name => rootAttrs.delete(name),
    }, hidden: false, querySelectorAll: () => [card], addEventListener() {},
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
    CSSStyleSheet: class { replaceSync() {} },
    MutationObserver: class {
      constructor(callback) { observer = callback; }
      observe() {}
      takeRecords() { return records.splice(0); }
    },
    lemmaPageMap: {
      read: () => ({ id: '123-456-789:' + (++sequence), elements: [{ ref: 'e1', role: 'heading', name: card.name }] }),
      currentTarget: () => ({ node: card }),
    },
  });
  start(() => new URL('https://www.amazon.in/s'), () => ({
    onMessage: { addListener: callback => { receive = callback; } }, onDisconnect: { addListener() {} },
    postMessage: wire => { const message = JSON.parse(wire); messages.set(message.request, message.data); },
  }), async () => filters);
  return { card, records, mutate: () => observer([{ target: card }]),
    paintReady: () => rootAttrs.has('data-lemma-watch-ready'), chip: () => chip,
    async send(message) { await receive(message); return messages.get(message.request); } };
}

test('a pending hydration field stays hidden until the saved filter can decide', async () => {
  const fixture = mutationFixture([{ site: 'amazon', field: 'source', contains: 'seller', effect: 'hide' }]);
  await fixture.send({ type: 'start' });
  await fixture.send({ type: 'read', request: 1 });
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'pending');
  fixture.card.source = 'Fixture seller';
  fixture.mutate();
  assert.equal(fixture.card.getAttribute('data-lemma-watch-effect'), 'hide');
  fixture.card.source = 'Different source';
  fixture.mutate();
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

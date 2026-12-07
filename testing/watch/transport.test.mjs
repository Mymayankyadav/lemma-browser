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
    MutationObserver: class { observe() {} },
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

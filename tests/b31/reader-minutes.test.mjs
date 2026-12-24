// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const filename = 'browser-shell/pagetools/reader/reader.js';
const source = readFileSync(filename, 'utf8');

async function start(count, line, before) {
  const window = new EventTarget();
  const root = { dataset: {}, scrollTop: 0, scrollHeight: 1000, clientHeight: 200 };
  const nodes = {
    article: { before(node) { nodes[node.id] = node; } },
    title: {},
  };
  const port = {
    onMessage: { addListener(fn) { port.receive = fn; } },
    disconnect() {},
    postMessage(data) { assert.equal(data.type, 'article'); },
  };
  const runtime = { connectNative: () => port, sendMessage: async () => '<p>Article</p>' };
  vm.runInNewContext(source, {
    window, browser: {runtime}, URL, URLSearchParams,
    location: { search: '?id=read&url=https%3A%2F%2Fbook.example%2Fread' },
    document: {
      documentElement: root,
      getElementById: id => nodes[id],
      createElement: () => ({dataset: {}}),
    },
    JSDOMParser: class { parse() { return { getElementsByTagName: () => [] }; } },
    Readability: class {
      parse() { return {title: 'A walk', content: {nodeType: 3, textContent: 'l’école '.repeat(count)}}; }
    },
  }, {filename});
  const style = {type: 'style', line, left: '%1$d min left'};
  if (before) port.receive(style);
  await new Promise(resolve => setImmediate(resolve));
  if (!before) port.receive(style);
  return {
    caption: () => nodes['reader-site']?.textContent,
    scroll: n => { root.scrollTop = n; window.dispatchEvent(new Event('scroll')); },
    close: () => port.receive({action: 'close-port'}),
  };
}

test('The host line follows the furthest part read, whichever arrived first', async () => {
  for (const before of [true,false]) {
    const reader = await start(1000, true, before);
    assert.equal(reader.caption(), 'book.example · 4 min left');
    reader.scroll(400);
    assert.equal(reader.caption(), 'book.example · 2 min left');
    reader.scroll(0);
    assert.equal(reader.caption(), 'book.example · 2 min left');
    reader.scroll(700);
    assert.equal(reader.caption(), 'book.example');
  }
});

test('Short and old-look articles omit minutes and closed readers stop observing', async () => {
  assert.equal((await start(149, true)).caption(), 'book.example');
  assert.equal((await start(1000, false)).caption(), undefined);
  const reader = await start(1000, true);
  reader.close();
  reader.scroll(600);
  assert.equal(reader.caption(), 'book.example · 4 min left');
});

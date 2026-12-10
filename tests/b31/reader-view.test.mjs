// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import vm from 'node:vm';
import test from 'node:test';

const assets = process.env.B31_READER_COMPONENT_ASSETS ??
  'browser-shell/build/generated/assets/prepareReaderAssets/extensions/lemma-reader';

test('the isolated reader renders and highlights the pinned component’s cleaned article', async () => {
  const fixture = readFileSync('testing/fixtures/b31-reader.html', 'utf8')
    .replace('<!DOCTYPE html>', '')
    .replace(/<(meta|input)([^>]+)>/g, '<$1$2 />');
  const makeNode = () => ({
    textContent: '',
    children: [],
    getBoundingClientRect() { return { top: 0, bottom: 10 }; },
    replaceChildren(...children) { this.children = children; },
  });
  const nodes = { title: makeNode(), article: makeNode() };
  const root = { dataset: {} };
  const document = {
    documentElement: root,
    getElementById: id => nodes[id],
    createElement: makeNode,
  };
  let receive;
  let finish;
  const response = new Promise(resolve => { finish = resolve; });
  const runtime = {
    connectNative(name) {
      assert.equal(name, 'lemmaReaderView');
      return { postMessage: finish, onMessage: { addListener(listener) { receive = listener; } } };
    },
    sendMessage(message) {
      assert.equal(message.action, 'getSerializedDoc');
      assert.equal(message.id, 'fixture-cache-id');
      return fixture;
    },
  };
  const environment = vm.createContext({
    URL, URLSearchParams, setTimeout, document, browser: { runtime }, innerHeight: 900,
    location: { search: '?url=https%3A%2F%2Fbook.example%2Fread&id=fixture-cache-id' },
  });
  const files = [
    join(assets, 'readability/JSDOMParser-0.4.2.js'),
    join(assets, 'readability/readability-0.4.2.js'),
    'browser-shell/pagetools/reader/reader.js',
  ];
  for (const filename of files) {
    vm.runInContext(readFileSync(filename, 'utf8'), environment, { filename });
  }

  const article = await response;
  assert.equal(article.type, 'article');
  assert.equal(article.title, 'The library on the hill');
  assert.equal(article.language, 'en');
  assert.ok(article.text.includes('The hill library welcomes readers'));
  assert.ok(article.text.includes('\n\nInside,'));
  assert.doesNotMatch(article.text, /B31_DO_NOT_READ/);
  assert.equal(nodes.article.textContent, article.text);

  receive({ type: 'style', theme: 'sepia', size: 'largest', spacing: 'wide' });
  assert.deepEqual(root.dataset, { theme: 'sepia', size: 'largest', spacing: 'wide' });
  const endOfSentence = article.text.indexOf('.') + 1;
  receive({ type: 'highlight', start: 0, end: endOfSentence });
  assert.equal(nodes.article.children[1].textContent, article.text.slice(0, endOfSentence));
});

test('an early cache miss cannot delete a source document that has just arrived', async () => {
  const id = '6160d2cb-6939-4d50-8cfe-127f9f041a84';
  const entries = new Map();
  let handle;
  let resumeFirstRead;
  let delay = true;
  const environment = vm.createContext({
    browser: {
      runtime: { onMessage: { addListener(listener) { handle = listener; } } },
      storage: {
        session: {
          async get(key) {
            const snapshot = entries.has(key) ? { [key]: entries.get(key) } : {};
            if (delay) await new Promise(resolve => { resumeFirstRead = resolve; });
            return snapshot;
          },
          async set(values) { for (const [key, value] of Object.entries(values)) entries.set(key, value); },
          async remove(key) { entries.delete(key); },
        },
      },
    },
  });
  const source = 'browser-shell/pagetools/reader/reader-cache.js';
  vm.runInContext(readFileSync(source, 'utf8'), environment, { filename: source });

  const miss = handle({ action: 'getSerializedDoc', id });
  await handle({ action: 'addSerializedDoc', id, doc: 'current page' });
  delay = false;
  resumeFirstRead();
  assert.equal(await miss, undefined);
  assert.equal(await handle({ action: 'getSerializedDoc', id }), 'current page');
  assert.equal(await handle({ action: 'getSerializedDoc', id }), undefined);
});

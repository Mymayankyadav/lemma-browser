// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import vm from 'node:vm';
import test from 'node:test';

const assets = process.env.B31_READER_COMPONENT_ASSETS ??
  'browser-shell/build/generated/readerAssets/extensions/lemma-reader';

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

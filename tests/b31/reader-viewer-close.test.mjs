// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const filename = 'browser-shell/pagetools/reader/reader.js';
const source = readFileSync(filename, 'utf8');
const close = { action: 'close-port' };
const style = { type: 'style', theme: 'sepia', size: 'large', spacing: 'wide' };
const flush = () => new Promise(resolve => setImmediate(resolve));

// Drive the viewer's own listeners and render continuation. The host controls when cache reads settle.
function viewer() {
  const requests = [];
  const replies = [];
  const retries = [];
  const window = new EventTarget();
  const root = { dataset: {} };
  const title = { textContent: '' };
  const article = {
    textContent: '', marks: [],
    replaceChildren(before, mark, after) { this.marks.push([before, mark.textContent, after]); },
  };
  const port = {
    closes: 0,
    disconnect() { this.closes++; },
    postMessage(message) { replies.push(message); },
    onMessage: { addListener(fn) { port.receive = fn; } },
    onDisconnect: { addListener(fn) { port.peerClosed = fn; } },
  };
  const runtime = {
    connectNative(name) {
      assert.equal(name, 'lemmaReaderView');
      return port;
    },
    sendMessage(message) {
      assert.equal(message.action, 'getSerializedDoc');
      assert.equal(message.id, 'queued');
      return new Promise((resolve, reject) => requests.push({ resolve, reject }));
    },
  };
  vm.runInNewContext(source, {
    window, browser: { runtime }, URL, URLSearchParams, innerHeight: 100,
    location: { search: '?id=queued&url=https%3A%2F%2Fbook.example%2Fread' },
    setTimeout(callback) { retries.push(callback); },
    document: {
      documentElement: root,
      getElementById: id => ({ title, article })[id],
      createElement: () => ({ getBoundingClientRect: () => ({ top: 0, bottom: 10 }) }),
    },
    JSDOMParser: class {
      parse() { return { getElementsByTagName: () => [] }; }
    },
    Readability: class {
      parse() { return { title: 'Chapter', content: { nodeType: 3, textContent: 'Library' } }; }
    },
  }, { filename });
  assert.equal(requests.length, 1);
  const hide = () => window.dispatchEvent(new Event('pagehide'));
  return { port, hide, requests, replies, retries, root, title, article };
}

for (const first of ['close-port', 'pagehide', 'peer disconnect']) {
  test(`Reader viewer retires once on ${first} and ignores queued commands`, async () => {
    const { port, hide, requests, replies, root, article } = viewer();
    const receive = port.receive;
    requests[0].resolve('<p>Library</p>');
    await flush();
    assert.equal(replies[0].type, 'article');
    assert.equal(article.textContent, 'Library');
    receive(style);
    receive({ type: 'highlight', start: 0, end: 3 });
    assert.equal(root.dataset.theme, 'sepia');
    assert.deepEqual(article.marks, [['', 'Lib', 'rary']]);

    if (first === 'close-port') receive(close);
    if (first === 'pagehide') hide();
    if (first === 'peer disconnect') port.peerClosed();
    const expected = first === 'peer disconnect' ? 0 : 1;
    assert.equal(port.closes, expected);
    receive(close);
    hide();
    receive({ ...style, theme: 'stale' });
    receive({ type: 'highlight', start: 3, end: 7 });
    assert.equal(port.closes, expected);
    assert.equal(root.dataset.theme, 'sepia');
    assert.deepEqual(article.marks, [['', 'Lib', 'rary']]);
    assert.equal(replies.length, 1);
  });
}

for (const outcome of ['success', 'rejection', 'queued retry']) {
  test(`Reader viewer ignores cache ${outcome} after close-port`, async () => {
    const { port, requests, replies, retries, article, title } = viewer();
    if (outcome === 'queued retry') {
      requests[0].resolve(null);
      await flush();
      assert.equal(retries.length, 1);
    }
    port.receive(close);
    if (outcome === 'success') requests[0].resolve('<p>Library</p>');
    if (outcome === 'rejection') requests[0].reject(new Error('cache read failed'));
    if (outcome === 'queued retry') retries[0]();
    await flush();
    assert.deepEqual(replies, []);
    assert.equal(article.textContent, '');
    assert.equal(title.textContent, '');
    assert.equal(requests.length, 1);
    assert.equal(port.closes, 1);
  });
}

test('Reader viewer still reports an unavailable cache while live', async () => {
  const { requests, replies, port } = viewer();
  requests[0].reject(new Error('cache read failed'));
  await flush();
  assert.deepEqual(replies.map(message => message.type), ['unavailable']);
  assert.equal(port.closes, 0);
});

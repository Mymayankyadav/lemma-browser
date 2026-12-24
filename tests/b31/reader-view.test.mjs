// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import vm from 'node:vm';
import test from 'node:test';

const assets = process.env.B31_READER_COMPONENT_ASSETS ??
  'browser-shell/build/generated/assets/prepareReaderAssets/extensions/lemma-reader';

test('the packaged Reader closes once on retirement or pagehide and ignores retired commands', () => {
  const source = readFileSync(join(assets, 'readerview-content.js'), 'utf8');
  for (const hideFirst of [false, true]) {
    const listeners = {};
    const ports = [];
    const replies = [];
    const runtime = {
      connectNative(name) {
        assert.equal(name, 'mozacReaderview');
        const port = {
          closes: 0,
          disconnect() { this.closes++; },
          onMessage: { addListener(handler) { port.receive = handler; } },
          postMessage(message) { replies.push(message); },
        };
        ports.push(port);
        return port;
      },
      getURL: () => 'moz-extension://reader/',
      sendMessage() { assert.fail('a retired reader cached a page'); },
    };
    vm.runInNewContext(source, {
      browser: { runtime }, window: { addEventListener(type, handler) { listeners[type] = handler; } },
      location: new URL('https://fixture.test/'), console,
    });
    const old = ports[0];
    const check = { action: 'checkReaderState' };
    const close = { action: 'close-port' };
    old.receive(check);
    assert.equal(replies.length, 1);
    if (hideFirst) listeners.pagehide();
    old.receive(close);
    // A cancelled navigation may never generate pagehide.
    assert.equal(old.closes, 1);
    old.receive(close);
    if (!hideFirst) listeners.pagehide();
    listeners.pageshow();
    assert.equal(ports.length, 2);
    old.receive(check);
    old.receive({ action: 'cachePage', id: 'stale' });
    assert.equal(replies.length, 1);
    ports[1].receive(check);
    assert.equal(replies.length, 2);
    listeners.pagehide();
    assert.deepEqual(ports.map(port => port.closes), [1, 1]);
  }
});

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

test('reading observations are requested for one visible document and retire with its port', () => {
  const source = readFileSync(join(assets, 'readerview-content.js'), 'utf8');
  const sent = [];
  const watched = new Map();
  const window = {
    addEventListener(key, fn) { watched.set(key, fn); },
    removeEventListener(key, fn) { if (watched.get(key) === fn) watched.delete(key); },
  };
  window.top = window;
  const location = new URL('https://reading.example/article');
  const document = {
    hidden: false, scrollingElement: { scrollTop: 0, clientHeight: 50, scrollHeight: 200 },
    cloneNode() {
      const clone = {
        form: true,
        querySelectorAll(selector) {
          for (const field of ['form', 'input', 'textarea', '[contenteditable]']) assert.ok(selector.includes(field));
          return [{ remove() { clone.form = false; } }];
        },
      };
      return clone;
    },
  };
  class Readability {
    constructor(clone) { this.document = clone; }
    parse() { return { textContent: this.document.form ? 'private field' : 'A simple article' }; }
  }
  let receive;
  const runtime = {
    connectNative() {
      return { postMessage(message) { sent.push(message); }, disconnect() {},
        onMessage: { addListener(callback) { receive = callback; } } };
    },
    getURL: () => 'moz-extension://reader/',
  };
  vm.runInNewContext(source, { browser: { runtime }, window, document, Readability, location, console });
  const observe = { action: 'readPosition', id: 'doc', url: location.href, limit: 100 };
  assert.equal(sent.length, 0);
  receive({ ...observe, url: 'https://reading.example/elsewhere' });
  document.hidden = true;
  receive(observe);
  assert.equal(sent.length, 0);
  document.hidden = false;
  receive(observe);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].text, 'A simple article');
  assert.equal(sent[0].percent, 25);
  assert.equal(sent[0].scrolled, false);
  document.scrollingElement.scrollTop = 100;
  watched.get('scroll')();
  assert.equal(sent[1].percent, 75);
  assert.equal(sent[1].scrolled, true);
  assert.equal('text' in sent[1], false);
  document.scrollingElement.scrollTop = 10;
  watched.get('scroll')();
  document.scrollingElement.scrollTop = 150;
  document.hidden = true;
  watched.get('scroll')();
  assert.equal(sent.length, 2);
  receive({ action: 'forgetReading' });
  assert.equal(watched.has('scroll'), false);
  document.hidden = false;
  receive(observe);
  assert.equal(sent.at(-1).percent, 100);
  assert.equal(sent.at(-1).scrolled, true);
  receive({ action: 'forgetReading' });
  document.scrollingElement.scrollTop = 0;
  document.scrollingElement.scrollHeight = 48;
  receive(observe);
  assert.equal(sent.at(-1).percent, 100);
  assert.equal(sent.at(-1).scrolled, false);
  receive({ action: 'forgetReading' });
  document.scrollingElement.scrollTop = 0;
  document.scrollingElement.scrollHeight = 1000;
  receive(observe);
  const before = sent.length;
  assert.equal(sent.at(-1).percent, 5);
  assert.equal(sent.at(-1).scrolled, false);
  document.scrollingElement.scrollTop = 1;
  watched.get('scroll')();
  assert.equal(sent.length, before + 1);
  assert.equal(sent.at(-1).percent, 5);
  assert.equal(sent.at(-1).scrolled, true);
  assert.equal('text' in sent.at(-1), false);
  watched.get('pagehide')();
  assert.equal(watched.has('scroll'), false);
});

test('only the live top-level response can report a 404, with no document text or address in its answer', () => {
  const sent = [];
  const location = new URL('https://fixture.invalid/article#heading');
  const navigation = {name: 'https://fixture.invalid/article', responseStatus: 404};
  const document = {body: {innerText: 'word '.repeat(19)}};
  const window = {performance: {getEntriesByType(kind) { assert.equal(kind, 'navigation'); return [navigation]; }}};
  window.top = window;
  const source = readFileSync('browser-shell/pagetools/reader/source-port.js', 'utf8');
  const context = vm.createContext({window, location, document});
  vm.runInContext(source, context);
  let receive;
  const port = context.readerSourcePort({
    onMessage: {addListener(callback) { receive = callback; }},
    postMessage(message) { sent.push({...message}); }, disconnect() {},
  });
  port.onMessage.addListener(() => assert.fail('Do not forward a status probe'));
  const request = {action: 'documentStatus', url: location.href, id: 'request'};
  receive(request);
  document.body.innerText += 'last';
  receive(request);
  assert.deepEqual(sent, [
    {type: 'missingPage', id: 'request', short: true},
    {type: 'missingPage', id: 'request', short: false},
  ]);
  for (const status of [undefined, 0, 200, 403, 410, 500]) {
    navigation.responseStatus = status;
    receive(request);
  }
  navigation.responseStatus = 404;
  receive({...request, url: 'https://fixture.invalid/another'});
  document.hidden = true;
  receive(request);
  document.hidden = false;
  window.top = {};
  receive(request);
  window.top = window;
  navigation.name = 'https://fixture.invalid/previous';
  receive(request);
  navigation.name = location.href;
  port.disconnect();
  receive(request);
  assert.equal(sent.length, 2);
});

test('touch classification never exports text and leaves imagery, maps, controls and nested scrolling to Gecko', () => {
  const sent = [];
  const location = new URL('https://fixture.invalid/document');
  const root = {scrollTop: 0};
  const window = {innerWidth: 360, innerHeight: 720, scrollY: 0};
  window.top = window;
  const target = {
    parentElement: root, className: '', childNodes: [{nodeType: 3, nodeValue: 'Article words'}],
    tag: 'p', scrollTop: 0,
    closest(selector) { return selector.split(',').includes(this.tag) ? this : null; },
  };
  const document = {scrollingElement: root, elementFromPoint() { return target; }};
  const source = readFileSync('browser-shell/pagetools/reader/source-port.js', 'utf8');
  const context = vm.createContext({window, location, document});
  vm.runInContext(source, context);
  let receive;
  context.readerSourcePort({
    onMessage: {addListener(callback) { receive = callback; }},
    postMessage(message) { sent.push({...message}); },
  }).onMessage.addListener(() => assert.fail('Unexpected reader command'));
  const request = {action: 'documentPart', id: 'part', points: [.3, .5, .7, .5], url: location.href};
  const check = (allowed, detail = request) => {
    receive(detail);
    assert.deepEqual(sent.pop(), {type: 'documentPart', id: 'part', allowed});
  };
  check(true);
  for (const tag of ['img', 'video', 'map', 'canvas', 'iframe', 'input', 'textarea']) {
    target.tag = tag;
    check(false);
  }
  target.tag = 'p';
  target.className = 'street-map';
  check(false);
  target.className = '';
  const pull = {...request, points: [.4, .4]};
  check(true, pull);
  root.scrollTop = 30;
  check(false, pull);
  root.scrollTop = 0;
  target.scrollTop = 14;
  check(false, pull);
  receive({...request, points: [-.1, 0]});
  receive({...request, url: 'https://wrong.invalid/'});
  assert.equal(sent.length, 0);
});

function printPort(empty = false) {
  const file = 'browser-shell/pagetools/reader/source-port.js';
  const location = new URL('https://river.example/birds');
  const window = {};
  window.top = window;
  let request;
  let removed = false;
  const replies = [];
  const pictures = [];
  const native = {
    onMessage: {addListener(handler) { request = handler; }},
    postMessage(message) { replies.push(JSON.parse(JSON.stringify(message))); },
    disconnect() {},
  };
  const copy = {
    querySelectorAll(selector) {
      for (const tag of ['form', 'textarea', 'input', 'button', 'iframe', '[contenteditable]', '[role~="textbox"]']) {
        assert.ok(selector.split(',').includes(tag));
      }
      return [{remove() { removed = true; }}];
    },
  };
  const loaded = {src: 'https://river.example/map', complete: true, naturalWidth: 1920, naturalHeight: 960, closest() { return null; }};
  const document = {
    cloneNode(deep) { assert.equal(deep, true); return copy; },
    images: [loaded, {...loaded, src: 'https://river.example/question', closest() { return {}; }}],
    createElement(tag) {
      assert.equal(tag, 'canvas');
      return {
        getContext() { return {fillRect() {}, drawImage(...args) { pictures.push(args); }}; },
        toDataURL() { return 'data:image/jpeg;base64,YWJj'; },
      };
    },
  };
  const words = textContent => ({nodeType: 3, textContent});
  const link = (textContent, href) => ({
    localName: 'a', textContent, getAttribute() { return href; }, childNodes: [words(textContent)],
  });
  const article = {localName: 'article', childNodes: [
    words('Three   birds. '), link('Spring', '/count'),
    {localName: 'img', src: loaded.src}, {localName: 'img', src: 'https://river.example/unloaded'},
    {localName: 'img', src: 'https://river.example/question'},
    link('Details ', 'javascript:void(0)'), link('Survey', 'https://name:secret@river.example/'),
  ]};
  class Readability {
    constructor(source, options) {
      assert.equal(source, copy);
      assert.ok(removed);
      this.serializer = options.serializer;
    }
    parse() {
      return empty ? null : {title: 'River', textContent: 'Three birds.', content: this.serializer(article)};
    }
  }
  const api = vm.runInNewContext(readFileSync(file, 'utf8') + '\nreaderSourcePort(native)',
    {document, window, native, Readability, location, URL}, {filename: file});
  api.onMessage.addListener(() => assert.fail('a print request must not become a navigation'));
  const send = () => request({action: 'printArticle', id: 'page1', url: 'https://river.example/birds'});
  return {send, window, location, document, api, replies, pictures, loaded};
}

test('print article keeps readable words, safe end links and only already-loaded pictures', () => {
  const page = printPort();
  assert.deepEqual(page.replies, []);
  page.send();
  assert.deepEqual(page.replies, [{
    type: 'printArticle', id: 'page1', url: page.location.href,
    reading: {
      title: 'River',
      items: [{words: 'Three birds. Spring'}, {jpeg: 'YWJj'}, {words: 'Details Survey'}],
      links: [{words: 'Spring', address: 'https://river.example/count'}],
    },
  }]);
  assert.deepEqual(page.pictures, [[page.loaded, 0, 0, 960, 480]]);
});

test('print article returns no main text for an ordinary page and refuses stale or hidden documents', () => {
  const page = printPort(true);
  page.document.hidden = true;
  page.send();
  page.document.hidden = false;
  page.window.top = {};
  page.send();
  page.window.top = page.window;
  page.location.pathname = '/another';
  page.send();
  assert.deepEqual(page.replies, []);
  page.location.pathname = '/birds';
  page.send();
  page.api.disconnect();
  page.send();
  assert.deepEqual(page.replies, [{type: 'printArticle', id: 'page1', url: page.location.href, reading: null}]);
});

test('the visible file field supplies a single numeric limit, never user input or text', () => {
  const path = 'browser-shell/pagetools/reader/source-port.js';
  const url = 'https://river.example/documents';
  let receive, count = 1, answer;
  const native = {
    onMessage: {addListener(listener) { receive = listener; }},
    postMessage(message) { answer = JSON.parse(JSON.stringify(message)); },
  };
  const text = {nodeType: 3, nodeValue: 'PDF up to 5 MB'};
  const input = {
    nodeType: 1, localName: 'input', type: 'file', isConnected: true,
    matches() { return true; }, get value() { assert.fail('value'); }, get files() { assert.fail('files'); },
  };
  const form = input.form = {
    matches() { return false; }, closest() { return form; }, contains(node) { return node === input; },
    querySelectorAll() { return new Array(count); },
    childNodes: [input, text, {nodeType: 1, matches() { return true; }, get childNodes() { assert.fail('field text'); }}],
  };
  const document = {activeElement: input};
  const window = {getComputedStyle() { return {display: 'block', visibility: 'visible'}; }};
  window.top = window;
  const port = vm.runInNewContext(readFileSync(path, 'utf8') + '\nreaderSourcePort(native)',
    {document, window, native, location: {href: url}}, {filename: path});
  port.onMessage.addListener(() => assert.fail('unexpected fallback'));
  function ask() {
    answer = undefined;
    receive({action: 'fileLimit', id: 'size', url});
    return answer;
  }
  assert.deepEqual(ask(), {type: 'fileLimit', id: 'size', url, bytes: 5000000});
  text.nodeValue = 'At most 512 KB';
  assert.equal(ask().bytes, 512000);
  text.nodeValue = 'PDF 1.5MB';
  assert.equal(ask().bytes, 1500000);
  for (const words of ['PDF', '2 GB', '2 MB, 3 MB', '0 MB', '-3 MB', '5,000 MB', '3 MBps']) {
    text.nodeValue = words;
    assert.equal(ask().bytes, null);
  }
  text.nodeValue = '5 MB';
  count = 2;
  assert.equal(ask().bytes, null);
  input.form = null;
  assert.equal(ask().bytes, null);
  window.top = {};
  assert.equal(ask(), undefined);
  window.top = window;
  document.hidden = true;
  assert.equal(ask(), undefined);
});

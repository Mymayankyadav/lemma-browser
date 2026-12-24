// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {join} from 'node:path';
import vm from 'node:vm';
import test from 'node:test';

const assets = process.env.B31_READER_COMPONENT_ASSETS ??
  'browser-shell/build/generated/assets/prepareReaderAssets/extensions/lemma-reader';

function fixture(depth = 0) {
  const source = readFileSync(join(assets, 'readerview-content.js'), 'utf8');
  const listeners = {};
  const replies = [];
  const port = {
    disconnect() {},
    onMessage: {addListener(handler) { port.receive = handler; }},
    postMessage(reply) { replies.push(reply); },
  };
  const runtime = {
    connectNative(name) { assert.equal(name, 'mozacReaderview'); return port; },
    getURL: () => 'moz-extension://reader/',
    sendMessage() { assert.fail('No reader cache for a hidden box'); },
  };
  const location = new URL('https://recipes.invalid/soups/dal?portion=3');
  const window = {addEventListener(type, handler) { listeners[type] = handler; },
    innerWidth: 400, innerHeight: 800};
  window.top = window;
  function element(tagName, parentElement, width) {
    const styles = new Map();
    const self = {
      tagName, parentElement, children: [],
      getBoundingClientRect() { return {left: 0, right: width, top: 20, bottom: 60, width, height: 40}; },
      getElementsByTagName() { return this.children.flatMap(n => [n, ...n.getElementsByTagName('*')]); },
      contains(other) { return this === other || this.children.some(child => child.contains(other)); },
      style: {
        getPropertyValue(key) { return styles.get(key)?.value ?? ''; },
        getPropertyPriority(key) { return styles.get(key)?.priority ?? ''; },
        setProperty(key, value, priority) { styles.set(key, {value, priority}); },
        removeProperty(key) { styles.delete(key); },
      },
      get textContent() { assert.fail('Do not read or save page words'); },
      get value() { assert.fail('Do not read form values'); },
    };
    parentElement?.children.push(self);
    return self;
  }
  const body = element('BODY', null, 400);
  let main = element('MAIN', body, 350);
  for (let i = 0; i < depth; i++) main = element('DIV', main, 300);
  const form = element('FORM', main, 250);
  const input = element('INPUT', form, 80);
  const sibling = element('P', main, 150);
  const document = {body, hidden: false, elementFromPoint(x, y) {
    assert.equal(x, 20); assert.equal(y, 40); return input;
  }};
  vm.runInNewContext(source, {browser: {runtime}, window, document, location, console});
  const send = (part, extra = {}) => port.receive({
    action: 'hidePart', id: 'request', url: location.href, part, ...extra,
  });
  const choose = () => {
    send('choose', {x: .05, y: .05});
    return replies.at(-1);
  };
  const display = node => node.style.getPropertyValue('display');
  return {port, listeners, replies, document, window, location, body, main, form, input, sibling, choose, send, display};
}

test('a tap and both size buttons only mark boxes, never operate the site', () => {
  const f = fixture();
  const first = f.choose();
  assert.equal(first.path, 'MAIN:0:1/FORM:0:2/INPUT:0:1');
  assert.equal(first.more, true);
  assert.equal(first.less, false);
  assert.deepEqual([...first.box], [0, .025, .2, .075]);
  f.send('more');
  assert.equal(f.replies.at(-1).path, 'MAIN:0:1/FORM:0:2');
  assert.equal(f.replies.at(-1).less, true);
  f.send('less');
  assert.equal(f.replies.at(-1).path, first.path);
  assert.equal(f.display(f.input), '');
  f.send('cancel');
  f.send('hide', {path: first.path});
  assert.equal(f.replies.at(-1).ok, false);
  assert.equal(f.display(f.input), '');
});

test('hide, replay on reload, undo just one, then bring every part of this site back', () => {
  const f = fixture();
  const {path} = f.choose();
  f.send('hide', {path});
  assert.equal(f.replies.at(-1).ok, true);
  assert.equal(f.display(f.input), 'none');
  const next = fixture();
  const other = 'MAIN:0:1/P:1:2';
  next.sibling.style.setProperty('display', 'grid', 'important');
  next.send('apply', {paths: [path, other]});
  assert.equal(next.display(next.input), 'none');
  assert.equal(next.display(next.sibling), 'none');
  next.send('reveal', {path});
  assert.equal(next.display(next.input), '');
  assert.equal(next.display(next.sibling), 'none');
  next.send('all');
  assert.equal(next.display(next.sibling), 'grid');
  assert.equal(next.sibling.style.getPropertyPriority('display'), 'important');
});

test('a deep page uses at most five structural steps, never a selector or words', () => {
  const f = fixture(16);
  const {path} = f.choose();
  assert.equal(path.split('/').length, 5);
  assert.match(path, /^@DIV:/);
  f.send('hide', {path});
  assert.equal(f.display(f.input), 'none');
  f.listeners.pagehide();
  assert.equal(f.display(f.input), '');
});

test('wrong document, hidden page, subframe and stale selection make no change', () => {
  const f = fixture();
  const {path} = f.choose();
  f.send('hide', {path, url: 'https://other.invalid/soups/dal'});
  f.document.hidden = true;
  f.send('hide', {path});
  f.document.hidden = false;
  f.window.top = {};
  f.send('hide', {path});
  f.window.top = f.window;
  assert.equal(f.replies.length, 1);
  f.main.children.reverse();
  f.send('hide', {path});
  assert.equal(f.replies.at(-1).ok, false);
  assert.equal(f.display(f.input), '');
  assert.equal(f.display(f.sibling), '');
});

test('missing, malformed and overlong paths leave the entire page alone', () => {
  const f = fixture();
  f.send('apply', {paths: ['div:not(:empty)', '__proto__', 'BODY:0:1', 'MAIN:0:1/FORM:1:2',
    'MAIN:0:1/P:1:9', 'MAIN:0:1/FORM:0:2/INPUT:0:1/DIV:1:2/P:0:1/SPAN:0:1']});
  for (const node of f.body.getElementsByTagName('*')) assert.equal(f.display(node), '');
});

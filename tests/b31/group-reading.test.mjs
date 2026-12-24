// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../../browser-shell/pagetools/reader/source-port.js', import.meta.url), 'utf8');
const url = 'https://admissions.invalid/notice';
const read = {action: 'readGroup', url, id: 'one'};

function port({password = false, changed = false} = {}) {
  let listener, clones = 0, parsed = 0, removed = false;
  const replies = [];
  const window = {innerWidth: 400, innerHeight: 800};
  window.top = window;
  const location = {href: url};
  const document = {hidden: false,
    querySelector() { return {}; },
    createTreeWalker() {
      const nodes = [{data: '5 May', parentElement: {closest() { return true; }}},
        {data: 'Closing date 5 May', parentElement: {closest() { return false; }}}];
      return {nextNode() { return nodes.shift(); }};
    },
    createRange() {
      return {
        setStart(node, index) { assert.equal(index, 13); },
        setEnd(node, index) { assert.equal(index, 18); },
        getBoundingClientRect() { return {left: 100, right: 200, top: 220, bottom: 240, width: 100, height: 20}; },
      };
    },
    cloneNode() {
      clones++;
      return {
        querySelector(selector) {
          if (selector.includes('password')) return password ? {} : null;
          return {textContent: removed ? 'Closing date 5 May' : 'a private answer'};
        },
        querySelectorAll(selector) {
          assert.match(selector, /form,input,textarea,select,button/);
          assert.match(selector, /\[contenteditable\]/);
          return [{remove() { removed = true; }}];
        },
      };
    },
  };
  class Readability {
    parse() {
      parsed++;
      if (changed) location.href = url + '/new';
      return {textContent: removed ? 'Closing date 5 May' : 'a private answer'};
    }
  }
  const connect = vm.runInNewContext(source + '\nreaderSourcePort',
    {window, location, document, Readability, NodeFilter: {SHOW_TEXT: 4}});
  const native = {onMessage: {addListener(callback) { listener = callback; }},
    postMessage(message) { replies.push(message); }, disconnect() {}};
  const reader = connect(native);
  reader.onMessage.addListener(() => {});
  return {window, document, replies, send: listener, counts() { return [clones, parsed]; }};
}

test('no read on connect, obscured, subframe, wrong page or after Stop', () => {
  const p = port();
  assert.deepEqual(p.counts(), [0, 0]);
  p.send({...read, url: url + '/other'});
  p.send({...read, id: null});
  p.document.hidden = true;
  p.send(read);
  p.document.hidden = false;
  p.window.top = {};
  p.send(read);
  p.window.top = p.window;
  p.send({action: 'close-port'});
  p.send(read);
  assert.deepEqual(p.counts(), [0, 0]);
  assert.deepEqual(p.replies, []);
});

test('read only cleaned main text and discard a navigation during extraction', () => {
  const p = port();
  p.send(read);
  assert.deepEqual(p.counts(), [1, 1]);
  assert.deepEqual({...p.replies[0]}, {type: 'groupText', url, id: 'one', text: 'Closing date 5 May', signIn: false});
  const left = port({changed: true});
  left.send(read);
  assert.deepEqual(left.replies, []);
});

test('a sign-in page yields no text and is never parsed', () => {
  const p = port({password: true});
  p.send(read);
  assert.deepEqual(p.counts(), [1, 0]);
  assert.deepEqual({...p.replies[0]}, {type: 'groupText', url, id: 'one', text: null, signIn: true});
});

test('one visible range can be measured only on the exact preceding read', () => {
  const p = port();
  const line = {...read, action: 'groupLine', words: '5 May'};
  p.send(line);
  p.send(read);
  p.send({...line, id: 'stale'});
  p.send(line);
  p.send(line);
  assert.equal(p.replies.length, 2);
  assert.equal(p.replies[1].type, 'groupLine');
  assert.deepEqual(Array.from(p.replies[1].line), [0.25, 0.5, 0.3]);
});

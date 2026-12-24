// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../../guard-extension/view/phone-fields.js', import.meta.url), 'utf8');

// Synthetic engine peer: Gecko dispatches a trusted input, then marks the
// matching element autofilled. The device test uses a real Gecko session.
function fixture() {
  const listeners = new Map(), pending = new Map(), replies = [], nodes = [];
  let frame = 0;
  const form = {};
  const location = new URL('https://form.invalid/example');
  const window = {
    addEventListener(name, event) { listeners.set(name, event); },
    removeEventListener(name) { listeners.delete(name); },
  };
  window.top = window;
  const document = {...window, hidden: false, querySelectorAll(name) {
    assert.equal(name, 'input');
    return nodes;
  }};
  class Input {
    constructor(name, purpose, type = 'text', group = form) {
      this.name = name;
      this.form = group;
      this.type = type;
      this.purpose = purpose;
      this.value = '';
      this.ownerDocument = document;
      this.isConnected = true;
      const properties = new Map();
      this.style = {
        getPropertyValue: name => properties.get(name) ?? '',
        getPropertyPriority: () => '',
        setProperty: (name, value) => properties.set(name, value),
        removeProperty: name => properties.delete(name),
      };
      nodes.push(this);
    }
    getAttribute(name) { return name === 'autocomplete' ? this.purpose : ''; }
    getClientRects() { return [{}]; }
    get marked() { return this.style.getPropertyValue('outline') === '3px solid #ffb21a'; }
    matches(query) { assert.equal(query, ':autofill'); return this.autofill; }
    focus() { document.activeElement = this; }
    dispatchEvent(event) { listeners.get(event.type)?.({target:this, isTrusted:false}); }
    fill(text, trusted = true, autofill = true) {
      this.value = text;
      listeners.get('input')?.({target:this, isTrusted:trusted});
      this.autofill = autofill;
    }
  }
  const port = vm.runInNewContext(source + '\nlinePhoneFields(native)', {
    native:{postMessage(message) { replies.push({...message}); }},
    window, document, location, HTMLInputElement:Input, Event,
    requestAnimationFrame(callback) { pending.set(++frame, callback); return frame; },
    cancelAnimationFrame(id) { pending.delete(id); },
    getComputedStyle: () => ({visibility:'visible'}),
  });
  const id = 'fixture', url = location.href;
  const send = (command, revision = replies.at(-1)?.revision, extra = {}) =>
    port.receive({command, id, url, revision, colour:'#ffb21a', ...extra});
  send('observe');
  return {Input, form, location, document, listeners, replies, send, port,
    flush() { for (const [id, callback] of pending) { pending.delete(id); callback(); } }};
}

test('only confirmed ordinary fields receive a border, with no data in the report', () => {
  const {Input, flush, send, replies} = fixture();
  const a = new Input('local name', 'given-name'), b = new Input('room', '');
  const missing = new Input('department', ''), synthetic = new Input('company', 'organization');
  const skip = [
    new Input('card', 'cc-number'), new Input('cc-csc', 'cc-csc'), new Input('pin', 'one-time-code'),
    new Input('verification', 'email'), new Input('email', 'email', 'password'), new Input('owner', 'username'),
  ];
  a.style.setProperty('outline', '1px dotted');
  a.fill('A'); b.fill('B'); missing.fill('manual', true, false); synthetic.fill('fake', false);
  for (const input of skip) input.fill('untouched');
  flush();
  assert.deepEqual(replies, [{type:'phoneBoxes', id:'fixture', revision:1, count:2, state:'filled'}]);
  assert.equal(a.marked && b.marked, true);
  assert.ok([missing, synthetic, ...skip].every(node => !node.marked));
  send('clear');
  assert.equal(a.value + b.value, '');
  assert.equal(a.style.getPropertyValue('outline'), '1px dotted');
  assert.equal(missing.value, 'manual');
  assert.equal(synthetic.value, 'fake');
  assert.ok(skip.every(node => node.value === 'untouched'));
  assert.equal(replies.at(-1).count, 0);
});

test('edited, replaced and repurposed boxes cannot be cleared by an earlier sheet', () => {
  const {Input, flush, send, replies} = fixture();
  const a = new Input('room', ''), b = new Input('department', '');
  a.fill('first'); b.fill('second'); flush();
  a.fill('owner edit', true, false); flush();
  assert.equal(a.marked, false);
  send('clear', 1);
  assert.equal(b.value, 'second');
  send('clear', 2, {id:'other-page'});
  assert.equal(b.marked, true);
  b.purpose = 'cc-number';
  send('clear');
  assert.equal(a.value, 'owner edit');
  assert.equal(b.value, 'second');
  assert.equal(replies.at(-1).count, 0);
  b.purpose = '';
  b.fill('new'); flush(); b.isConnected = false;
  const replacement = new Input('department', ''); replacement.value = 'replacement';
  send('clear');
  assert.equal(b.value, 'new');
  assert.equal(replacement.value, 'replacement');
});

test('another refocuses one marked field, next stays in this form and skips secrets', () => {
  const {Input, document, flush, send, replies} = fixture();
  const a = new Input('room', '');
  new Input('card', 'cc-number');
  new Input('email', 'email', 'text', {});
  const answer = new Input('department', '');
  a.fill('two'); flush();
  send('another');
  assert.equal(document.activeElement, a);
  assert.equal(replies.at(-1).state, 'request');
  send('next');
  assert.equal(document.activeElement, answer);
  assert.equal(a.value, 'two');
});

test('a submit, navigation or retirement drops pending and marked fields', () => {
  const {Input, form, location, listeners, port, replies, flush, send} = fixture();
  const a = new Input('room', ''), b = new Input('department', '');
  a.fill('one'); flush(); b.fill('two');
  listeners.get('submit')({target:form}); flush();
  assert.equal(replies.at(-1).count, 0);
  assert.ok(!a.marked && !b.marked);
  a.fill('again'); flush();
  location.hash = 'different';
  send('clear'); assert.equal(a.value, 'again');
  port.close();
  assert.equal(a.marked, false);
  assert.equal(listeners.size, 0);
});

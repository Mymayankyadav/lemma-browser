// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const source = await readFile(new URL('../../guard-extension/pagemap/lemma-page-map/native-editor-child.sys.mjs', import.meta.url), 'utf8');

function editorFixture({ kind = 'input', nonCancelable, throwAfterEdit = false, refuse = false } = {}) {
  const listeners = new Map();
  const root = {
    addEventListener(type, fn) {
      const handlers = listeners.get(type) ?? new Set();
      handlers.add(fn);
      listeners.set(type, handlers);
    },
    removeEventListener(type, fn) { listeners.get(type)?.delete(fn); },
    dispatch(event) { for (const fn of listeners.get(event.type) ?? []) fn(event); },
  };
  class Event {
    constructor(type, values = {}) { this.type = type; Object.assign(this, values); }
    preventDefault() { if (this.cancelable) this.defaultPrevented = true; }
  }
  const locks = [];
  class Editor {
    constructor() {
      this.storedValue = 'Original';
      this.storedReadOnly = false;
      this.selectionStart = 1;
      this.selectionEnd = 3;
      this.selectionDirection = 'backward';
      this.localName = kind;
    }
    get value() { return this.storedValue; }
    set value(text) { this.storedValue = text; }
    get readOnly() { return this.storedReadOnly; }
    set readOnly(value) { locks.push(value); this.storedReadOnly = value; }
    setSelectionRange(start, end, direction) {
      this.selectionStart = start; this.selectionEnd = end; this.selectionDirection = direction;
    }
    getRootNode() { return this.ownerDocument; }
    dispatchEvent(event) { event.originalTarget = this; root.dispatch(event); }
  }
  const node = new Editor();
  const events = [];
  class Document {
    execCommand(command, showUi, text) {
      assert.equal(command, 'insertText');
      assert.equal(showUi, false);
      for (const type of ['beforeinput', 'textInput']) {
        const event = new Event(type, { originalTarget: node, isTrusted: true, data: text,
          cancelable: type !== nonCancelable });
        root.dispatch(event);
        events.push(event);
        if (event.defaultPrevented) return false;
      }
      // Model a platform transaction that still commits after an uncancelable
      // event. The shipped actor must restore it, not trust preventDefault.
      node.value = 'O' + text + 'ginal';
      node.setSelectionRange(1 + text.length, 1 + text.length, 'none');
      if (throwAfterEdit) throw new Error('Native transaction failed after mutation');
      return true;
    }
  }
  const document = new Document();
  const window = { document, windowRoot: root, Event, Document,
    HTMLInputElement: Editor, HTMLTextAreaElement: Editor };
  window.top = window;
  document.defaultView = window;
  node.ownerDocument = document;
  const sandbox = { lemmaAttestInputCapture: (_node, nonce) => nonce };
  const Actor = runInNewContext(source.replace('export class ', 'class ') + '\nLemmaNativeEditorChild', {
    JSWindowActorChild: class {},
    ChromeUtils: { importESModule: () => ({ ExtensionProcessScript: {
      getExtensionChild: () => ({ getContext: () => ({ sandbox }) }),
    } }) },
    Cu: { waiveXrays: value => value, unwaiveXrays: value => value,
      exportFunction(fn, target, { defineAs } = {}) { if (defineAs) target[defineAs] = fn; return fn; } },
  });
  const actor = new Actor();
  actor.contentWindow = window;
  assert.equal(actor.receiveMessage({ name: 'Bind', data: 'page-map@lemma.invalid' }), true);
  let checks = 0;
  const commit = () => sandbox.lemmaNativeEditor([node], [document], 'fixture', 'Synthetic',
    () => ++checks === 1 || !refuse);
  const state = () => [node.value, node.selectionStart, node.selectionEnd, node.selectionDirection, node.readOnly];
  return { commit, state, locks, events, listeners };
}

for (const kind of ['input', 'textarea']) {
  for (const nonCancelable of ['beforeinput', 'textInput']) {
    test(`${kind} restores value and backward selection after non-cancelable ${nonCancelable}`, () => {
      const fixture = editorFixture({ kind, nonCancelable });
      assert.equal(fixture.commit(), 'sensitive');
      assert.deepEqual(fixture.state(), ['Original', 1, 3, 'backward', false]);
      assert.deepEqual(fixture.locks, [true, false]);
      assert.equal(fixture.events.find(event => event.type === nonCancelable).defaultPrevented, undefined);
      assert.ok([...fixture.listeners.values()].every(handlers => handlers.size === 0));
    });
  }
}

test('a non-cancelable transaction that throws still restores the original editor', () => {
  const fixture = editorFixture({ nonCancelable: 'textInput', throwAfterEdit: true });
  assert.equal(fixture.commit(), 'sensitive');
  assert.deepEqual(fixture.state(), ['Original', 1, 3, 'backward', false]);
  assert.ok([...fixture.listeners.values()].every(handlers => handlers.size === 0));
});

test('ordinary cancelable typing keeps its native edit and a cancelable refusal does not mutate', () => {
  const allowed = editorFixture();
  assert.equal(allowed.commit(), true);
  assert.deepEqual(allowed.state(), ['OSyntheticginal', 10, 10, 'none', false]);
  assert.deepEqual(allowed.locks, []);
  const refused = editorFixture({ refuse: true });
  assert.equal(refused.commit(), false);
  assert.deepEqual(refused.state(), ['Original', 1, 3, 'backward', false]);
  assert.deepEqual(refused.locks, []);
});

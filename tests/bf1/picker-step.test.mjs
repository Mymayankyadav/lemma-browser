// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const directory = new URL('../../browser-shell/siteinfo/src/main/assets/lemma-site-data/', import.meta.url);
const source = readFileSync(new URL('picker-child.sys.mjs', directory), 'utf8')
  .replace('export class LemmaPickerStepChild', 'this.LemmaPickerStepChild = class');

function picker(type = 'time') {
  const context = vm.createContext({ JSWindowActorChild: class {} });
  vm.runInContext(source, context);
  const actor = new context.LemmaPickerStepChild();
  class HTMLInputElement {}
  const document = { hasFocus: () => false }; // showPicker may be called from a different focused frame.
  const input = Object.assign(new HTMLInputElement(), {
    type, value: '09:18', min: '', max: '', step: '900', isConnected: true,
    ownerDocument: document, getStepBase: () => 33_420_000, // original value="09:17", not the live value.
  });
  actor.contentWindow = { HTMLInputElement };
  actor.document = document;
  actor.manager = { isCurrentGlobal: true };
  actor.browsingContext = { top: { currentWindowContext: { innerWindowId: 17 } } };
  const open = (overrides = {}) => actor.handleEvent({ type: 'MozOpenDateTimePicker', isTrusted: true,
    composedTarget: input, ...overrides });
  const read = (overrides = {}) => actor.receiveMessage({ name: 'PickerStepBase', data: {
    expectedTopId: '17', type, value: input.value, min: '', max: '', step: '900', ...overrides,
  } });
  return { actor, input, open, read };
}

test('the engine step base survives a script-edited live value and a same-origin frame gesture', () => {
  const { open, read } = picker();
  open();
  assert.equal(read(), 33_420_000);
  assert.equal(read(), null, 'each engine opening is consumed once');
});

test('page events, different prompts, detached inputs and stale documents provide no base', () => {
  for (const change of [
    p => p.open({ isTrusted: false }),
    p => { p.open(); p.input.isConnected = false; },
    p => { p.open(); p.actor.manager.isCurrentGlobal = false; },
    p => { p.open(); p.input.getStepBase = () => 0; },
    p => { p.open(); p.input.ownerDocument = {}; },
  ]) {
    const p = picker(); change(p); assert.equal(p.read(), null);
  }
  for (const mismatch of [{ expectedTopId: '18' }, { value: '09:17' }, { step: '60' }, { min: '09:00' }]) {
    const p = picker(); p.open(); assert.equal(p.read(mismatch), null);
  }
});

test('month and week use Gecko direct-click prompts only when no shadow picker exists', () => {
  for (const type of ['month', 'week']) {
    const p = picker(type); p.open({ type: 'click' }); assert.equal(p.read(), 33_420_000);
    p.input.openOrClosedShadowRoot = {}; p.open({ type: 'click' }); assert.equal(p.read(), null);
  }
  const p = picker(); p.open({ type: 'click' }); assert.equal(p.read(), null);
});

test('the parent targets the owned current tab, rejects ambiguous frames and rechecks after awaiting', async () => {
  let base = 33_420_000, replace = false;
  const top = { children: [] };
  const global = { isCurrentGlobal: true, isActiveInTab: true, innerWindowId: 17,
    getActor(name) { assert.equal(name, 'LemmaPickerStep'); return { sendQuery: async (operation, data) => {
      assert.equal(operation, 'PickerStepBase'); assert.equal(data.expectedTopId, '17');
      if (replace) top.currentWindowGlobal = {};
      return base;
    } }; },
  };
  top.currentWindowGlobal = global;
  const actors = [];
  const context = vm.createContext({ ExtensionAPI: class {},
    ExtensionCommon: { EventManager: class { api() { return {}; } } },
    ChromeUtils: { registerWindowActor(name, options) { actors.push([name, options]); } },
    Services: { ww: { getWindowByName: id => id === 'owned' ? { browser: { browsingContext: top } } : null } },
  });
  vm.runInContext(readFileSync(new URL('site-data-api.js', directory), 'utf8'), context);
  const api = new context.lemmaSiteData().getAPI().lemmaSiteData;
  const registration = actors.find(([name]) => name === 'LemmaPickerStep')[1];
  assert.equal(registration.allFrames, true);
  assert.equal(registration.child.events.MozOpenDateTimePicker.mozSystemGroup, true);
  const read = (id = 'owned') => api.pickerStepBase(id, 'time', '09:18', '', '', '900');
  assert.equal(await read('other'), null);
  assert.equal(await read(), base);
  top.children.push({ currentWindowGlobal: global, children: [] });
  assert.equal(await read(), null, 'two matching inputs are ambiguous');
  top.children.length = 0;
  base = Infinity; assert.equal(await read(), null);
  base = 33_420_000; replace = true; assert.equal(await read(), null);
});

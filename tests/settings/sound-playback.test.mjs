// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const directory = new URL('../../browser-shell/siteinfo/src/main/assets/lemma-site-data/', import.meta.url);
const childSource = readFileSync(new URL('capture-child.sys.mjs', directory), 'utf8')
  .replace('export class LemmaSiteCaptureChild', 'this.LemmaSiteCaptureChild = class');
const parentSource = readFileSync(new URL('site-data-api.js', directory), 'utf8');

test('a trusted ordinary audio play is reported even when tab-muted and shorter than the media-control threshold', () => {
  class HTMLMediaElement {}
  const context = vm.createContext({ JSWindowActorChild: class {} });
  vm.runInContext(childSource, context);
  const actor = new context.LemmaSiteCaptureChild();
  actor.manager = { isCurrentGlobal: true };
  actor.contentWindow = { HTMLMediaElement };
  const messages = [];
  actor.sendAsyncMessage = (...args) => messages.push(args);
  const audio = Object.assign(new HTMLMediaElement(), { paused: false, muted: false, volume: 1, duration: 0.2 });
  actor.handleEvent({ type: 'play', isTrusted: true, originalTarget: audio, target: {} });
  assert.deepEqual(messages, [['MediaStarted']]);
  actor.handleEvent({ type: 'play', isTrusted: false, originalTarget: audio });
  actor.handleEvent({ type: 'play', isTrusted: true, originalTarget: {} });
  audio.muted = true;
  actor.handleEvent({ type: 'play', isTrusted: true, originalTarget: audio });
  audio.muted = false;
  actor.manager.isCurrentGlobal = false;
  actor.handleEvent({ type: 'play', isTrusted: true, originalTarget: audio });
  assert.equal(messages.length, 1);
  actor.manager.isCurrentGlobal = true;
  audio.paused = true;
  actor.handleEvent({ type: 'volumechange', isTrusted: true, originalTarget: audio });
  assert.equal(messages.length, 1);
  // A short clip can finish between Gecko scheduling and dispatching the trusted play event.
  actor.handleEvent({ type: 'play', isTrusted: true, originalTarget: audio });
  assert.equal(messages.length, 2);
  audio.paused = false;
  actor.handleEvent({ type: 'volumechange', isTrusted: true, originalTarget: audio });
  assert.equal(messages.length, 3);
});

test('playback crosses only a subscribed exact session and must still match its document, origin and private/container state', async () => {
  const listeners = new Set();
  const top = {};
  const global = { isCurrentGlobal: true, isActiveInTab: true, innerWindowId: 17, documentPrincipal: {
    isContentPrincipal: true, originNoSuffix: 'https://fixture.test', URI: { schemeIs: scheme => scheme === 'https' },
    originAttributes: { privateBrowsingId: 0, geckoViewSessionContextId: 'gvctx706572736f6e616c' },
  } };
  top.currentWindowGlobal = global;
  const window = { browser: { browsingContext: top } };
  const context = vm.createContext({ ExtensionAPI: class {},
    ExtensionCommon: { EventManager: class { constructor(options) { this.options = options; }
      api() { return { addListener: callback => this.options.register({ async: callback }) }; } } },
    ChromeUtils: { registerWindowActor(name, { child }) {
      assert.equal(child.events[name === 'LemmaSiteCapture' ? 'play' : 'MozOpenDateTimePicker'].mozSystemGroup, true);
    }, importESModule: uri => {
      assert.equal(uri, 'resource://android/assets/lemma-site-data/capture-parent.sys.mjs');
      return { playbackListeners: listeners };
    } },
    Services: { ww: { getWindowByName: id => id === 'owned-session' ? window : null } },
  });
  vm.runInContext(parentSource, context);
  const extension = new context.lemmaSiteData();
  extension.extension = { rootURI: { resolve: file => `jar:file:///fixture.apk!/assets/lemma-site-data/${file}` } };
  const api = extension.getAPI().lemmaSiteData;
  const events = [];
  const unsubscribe = api.onMediaStarted.addListener(event => events.push(event));
  await api.watchMedia('owned-session', true);
  const report = frame => { for (const listener of listeners) listener(frame); };
  report({ isCurrentGlobal: true, browsingContext: { top } });
  assert.equal(events.length, 1);
  assert.equal(events[0].sessionId, 'owned-session');
  const fields = ['owned-session', 'https://fixture.test', 'gvctx706572736f6e616c', false, '17'];
  assert.equal(await api.validateMedia(...fields), true);
  for (const [index, value] of [[0, 'other-session'], [1, 'https://other.test'], [2, 'other'], [3, true], [4, '18']]) {
    const invalid = fields.slice(); invalid[index] = value;
    assert.equal(await api.validateMedia(...invalid), false);
  }
  global.isActiveInTab = false;
  report({ isCurrentGlobal: true, browsingContext: { top } });
  assert.equal(events.length, 1);
  assert.equal(await api.validateMedia(...fields), false);
  global.isActiveInTab = true;
  await api.watchMedia('owned-session', false);
  report({ isCurrentGlobal: true, browsingContext: { top } });
  assert.equal(events.length, 1);
  assert.equal(await api.validateMedia(...fields), false);
  unsubscribe();
  assert.equal(listeners.size, 0);
});

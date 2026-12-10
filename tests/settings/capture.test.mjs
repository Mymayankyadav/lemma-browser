// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import test from 'node:test';

const directory = new URL('../../browser-shell/siteinfo/src/main/assets/lemma-site-data/', import.meta.url);
const childSource = readFileSync(new URL('capture-child.sys.mjs', directory), 'utf8')
  .replace('export class LemmaSiteCaptureChild', 'this.LemmaSiteCaptureChild = class');
const parentSource = readFileSync(new URL('site-data-api.js', directory), 'utf8');

function child(camera = 1, microphone = 0) {
  const revocations = [];
  const service = { STATE_NOCAPTURE: 0,
    mediaCaptureWindowState(_window, video, audio) { video.value = camera; audio.value = microphone; },
  };
  const context = vm.createContext({ JSWindowActorChild: class {}, Cc: {
    '@mozilla.org/mediaManagerService;1': { getService: () => service },
  }, Ci: { nsIMediaManagerService: {} }, Services: { obs: {
    notifyObservers(subject, topic, id) { assert.equal(subject, null); assert.equal(topic, 'getUserMedia:revoke'); revocations.push(id); },
  } } });
  vm.runInContext(childSource, context);
  const actor = new context.LemmaSiteCaptureChild();
  actor.manager = { isCurrentGlobal: true, innerWindowId: 31 };
  actor.browsingContext = { top: { currentWindowContext: { innerWindowId: 17 } } };
  actor.contentWindow = { ownerFormValue: 'unsaved fixture note' };
  return { actor, revocations };
}

test('Off stops a live capture with the engine-provided document ID and preserves the document', () => {
  const { actor, revocations } = child(1, 1);
  assert.equal(actor.receiveMessage({ name: 'StopCapture', data: { expectedTopId: '17', cameraOff: true, innerWindowId: '999' } }), true);
  assert.deepEqual(revocations, ['31']);
  assert.equal(actor.contentWindow.ownerFormValue, 'unsaved fixture note');
});

test('disabled-but-existing microphone tracks are stopped; an unrelated device alone is retained', () => {
  const microphone = child(0, 2);
  microphone.actor.receiveMessage({ name: 'StopCapture', data: { expectedTopId: '17', microphoneOff: true } });
  assert.deepEqual(microphone.revocations, ['31']);
  const other = child(0, 1);
  other.actor.receiveMessage({ name: 'StopCapture', data: { expectedTopId: '17', cameraOff: true } });
  assert.deepEqual(other.revocations, []);
});

test('a stale or different tab document cannot be revoked', () => {
  const { actor, revocations } = child();
  assert.equal(actor.receiveMessage({ name: 'StopCapture', data: { expectedTopId: '18', cameraOff: true } }), false);
  actor.manager.isCurrentGlobal = false;
  assert.equal(actor.receiveMessage({ name: 'StopCapture', data: { expectedTopId: '17', cameraOff: true } }), false);
  assert.deepEqual(revocations, []);
});

test('the parent checks the exact session origin, container and Private state before targeting its frames', async () => {
  const commands = [];
  const frame = { isCurrentGlobal: true, innerWindowId: 17, documentPrincipal: { isContentPrincipal: true, originNoSuffix: 'https://fixture.example',
    originAttributes: { privateBrowsingId: 0, geckoViewSessionContextId: 'gvctx706572736f6e616c' } },
    getActor(name) { assert.equal(name, 'LemmaSiteCapture'); return { sendQuery: async (operation, data) => { commands.push([operation, data.expectedTopId]); return true; } }; },
  };
  const detached = { isCurrentGlobal: true, getActor() { this.isCurrentGlobal = false; throw new Error('Frame closed'); } };
  const childFrame = { isCurrentGlobal: true, getActor() { return { sendQuery: async (operation, data) => {
    commands.push(['embedded', operation, data.expectedTopId]);
    return true;
  } }; } };
  const window = { browser: { browsingContext: { currentWindowGlobal: frame, children: [
    { currentWindowGlobal: detached, children: [] }, { currentWindowGlobal: childFrame, children: [] },
  ] } } };
  const context = vm.createContext({ ExtensionAPI: class {}, ExtensionCommon: { EventManager: class { api() { return {}; } } },
    ChromeUtils: { registerWindowActor(name, { parent, child }) {
      const module = { LemmaSiteCapture: 'capture', LemmaPickerStep: 'picker' }[name];
      assert.ok(module);
      assert.equal(parent.esModuleURI, `resource://android/assets/lemma-site-data/${module}-parent.sys.mjs`);
      assert.equal(child.esModuleURI, `resource://android/assets/lemma-site-data/${module}-child.sys.mjs`);
    } },
    Services: { ww: { getWindowByName: id => id === 'owned-session' ? window : null } } });
  vm.runInContext(parentSource, context);
  const extension = new context.lemmaSiteData();
  extension.extension = { rootURI: { resolve: file => `jar:file:///fixture.apk!/assets/lemma-site-data/${file}` } };
  const api = extension.getAPI().lemmaSiteData;
  for (const [id, origin, container, privateMode] of [
    ['other', 'https://fixture.example', 'gvctx706572736f6e616c', false],
    ['owned-session', 'https://other.example', 'gvctx706572736f6e616c', false],
    ['owned-session', 'https://fixture.example', 'other', false],
    ['owned-session', 'https://fixture.example', 'gvctx706572736f6e616c', true],
  ]) assert.equal(await api.revokeCapture(id, origin, container, privateMode, true, false), false);
  frame.isCurrentGlobal = false;
  assert.equal(await api.revokeCapture('owned-session', 'https://fixture.example', 'gvctx706572736f6e616c', false, true, false), false);
  assert.deepEqual(commands, []);
  frame.isCurrentGlobal = true;
  assert.equal(await api.revokeCapture('owned-session', 'https://fixture.example', 'gvctx706572736f6e616c', false, true, false), true);
  assert.deepEqual(commands, [['StopCapture', '17'], ['embedded', 'StopCapture', '17']]);
});

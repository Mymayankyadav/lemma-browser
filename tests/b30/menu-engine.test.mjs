// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../../browser-shell/src/main/res/raw/menu_child.mjs', import.meta.url), 'utf8');

function engine(type = 'video', fields = {}) {
  const notifications = [];
  const calls = [];
  const sandbox = { lemmaOwnerMenuPost: value => notifications.push(JSON.parse(value)) };
  const document = { nodePrincipal: { originAttributes: { privateBrowsingId: 0, geckoViewSessionContextId: 'personal' } } };
  const listeners = new Map();
  const node = {
    localName: type, ownerDocument: document, isConnected: true,
    currentSrc: type === 'a' ? '' : 'https://fixture.invalid/clear.mp4', src: '',
    href: type === 'a' ? 'https://fixture.invalid/file.txt' : '',
    srcObject: null, isEncrypted: false, readyState: 2, duration: 60, currentTime: 12, textContent: 'Complete link text',
    paused: true, ended: false, seekable: { length: 1 },
    mozRequestDebugInfo: async () => ({ decoder: { containerType: type === 'audio' ? 'audio/wave' : 'video/mp4' } }),
    closest: () => type === 'a' ? node : null,
    addEventListener: (name, listener) => listeners.set(name, listener),
    removeEventListener: (name, listener) => { if (listeners.get(name) === listener) listeners.delete(name); },
    play: async () => { calls.push('play'); node.paused = false; },
    pause: () => { calls.push('pause'); node.paused = true; },
    requestFullscreen: async () => { calls.push('fullscreen'); document.fullscreenElement = node; },
    ...fields,
  };
  const channels = [];
  let serial = 0;
  const imports = {
    ExtensionProcessScript: { getExtensionChild: () => ({ getContext: () => ({ sandbox }) }) },
    NetUtil: {
      newChannel: options => {
        const channel = { options, suspends: 0, resumes: 0, contentType: 'text/plain', contentLength: 7,
          URI: { spec: options.uri, scheme: new URL(options.uri).protocol.slice(0, -1) }, requestSucceeded: true,
          QueryInterface() { return this; }, getResponseHeader: () => '',
          asyncOpen(listener) { this.listener = listener; },
          suspend() { this.suspends++; }, resume() { this.resumes++; }, cancel(status) { this.cancelled = status; },
        };
        channels.push(channel);
        return channel;
      },
      readInputStreamToString: input => input,
    },
    setTimeout: (fn, delay) => delay === 900 ? setTimeout(fn, 0) : 1,
    clearTimeout: timer => { if (typeof timer === 'object') clearTimeout(timer); },
  };
  const context = {
    JSWindowActorChild: class {},
    ChromeUtils: { importESModule: () => imports, generateQI: () => function () { return this; } },
    Services: { uuid: { generateUUID: () => `fixture-target-${++serial}` }, io: { newURI: value => {
      const url = new URL(value);
      return { scheme: url.protocol.slice(0, -1), userPass: url.username || url.password };
    } } },
    Cu: { waiveXrays: value => value, exportFunction: (fn, global, { defineAs }) => { global[defineAs] = fn; } },
    Ci: { nsILoadInfo: { SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL: 1, SEC_COOKIES_INCLUDE: 2 },
      nsIContentPolicy: { TYPE_SAVEAS_DOWNLOAD: 99 }, nsIHttpChannel: {} },
    Cr: { NS_OK: 0, NS_ERROR_ABORT: -1 }, Components: { isSuccessCode: status => status === 0 }, btoa,
  };
  vm.runInNewContext(source.replace('export class LemmaOwnerMenuChild', 'globalThis.Actor = class LemmaOwnerMenuChild'), context);
  const actor = new context.Actor();
  actor.contentWindow = { document };
  const press = (isTrusted = true) => actor.handleEvent({ type: 'contextmenu', isTrusted, composedTarget: node, screenX: 70, screenY: 32 });
  const command = async (operation, extra = {}) => {
    const replies = [];
    await actor.command({ operation, request: 1, token: actor.target?.token, ...extra }, reply => replies.push(reply));
    return replies;
  };
  return { actor, node, document, notifications, calls, listeners, channels, press, command };
}

test('the shipped actor uses native decoder evidence for direct, encrypted and streaming targets', async () => {
  for (const [fields, expected] of [
    [{ currentSrc: 'https://fixture.invalid/tone.wav' }, 'DIRECT_FILE'],
    [{ isEncrypted: true }, 'PROTECTED'],
    [{ isEncrypted: undefined }, 'UNKNOWN'],
    [{ readyState: 0 }, 'UNKNOWN'],
    [{ currentSrc: 'blob:fixture' }, 'STREAM'],
    [{ currentSrc: '', srcObject: {} }, 'STREAM'],
    [{ currentSrc: 'https://fixture.invalid/playlist.m3u8' }, 'STREAM'],
    [{ currentSrc: 'https://fixture.invalid/media', mozRequestDebugInfo: async () => ({ decoder: { containerType: 'application/vnd.apple.mpegurl' } }) }, 'STREAM'],
    [{ currentSrc: 'https://fixture.invalid/false.mp4', mozRequestDebugInfo: async () => ({ decoder: { containerType: 'application/x-mpegurl' } }) }, 'STREAM'],
    [{ mozRequestDebugInfo: async () => ({ decoder: {} }) }, 'UNKNOWN'],
    [{ mozRequestDebugInfo: async () => { throw new Error('Unavailable'); } }, 'UNKNOWN'],
    [{ mozRequestDebugInfo: () => new Promise(() => {}) }, 'UNKNOWN'],
    [{ duration: Infinity }, 'UNKNOWN'],
  ]) {
    const e = engine('video', fields);
    await e.press();
    assert.equal(e.notifications[0].kind, expected);
    assert.equal(e.notifications[0].type, 'context');
    assert.equal(e.notifications[0].targetType, 'video');
    assert.equal(e.notifications[0].position, 12);
  }
});

test('untrusted page events cannot establish an owner target or native commands', async () => {
  const e = engine();
  await e.press(false);
  assert.equal(e.actor.target, undefined);
  assert.deepEqual(e.notifications, []);
});

test('inspect observes current encryption and position and rejects a changed or detached source', async () => {
  const e = engine();
  await e.press();
  e.node.currentTime = 35;
  e.node.isEncrypted = true;
  let response = (await e.command('inspect'))[0];
  assert.equal(response.state.position, 35);
  assert.equal(response.state.kind, 'PROTECTED');
  e.node.currentSrc = 'https://fixture.invalid/replaced.mp4';
  assert.equal((await e.command('inspect'))[0].ok, false);
  await e.press();
  e.node.isConnected = false;
  assert.equal((await e.command('fullscreen'))[0].ok, false);
  assert.deepEqual(e.calls, []);
});

test('inline media controls act on the retained element and looping changes no DOM attributes', async () => {
  const e = engine('audio');
  await e.press();
  await e.command('play');
  assert.equal(e.node.paused, false);
  await e.command('play');
  assert.equal(e.node.paused, true);
  await e.command('seek', { delta: 10 });
  assert.equal(e.node.currentTime, 22);
  assert.equal((await e.command('seek', { delta: 999 }))[0].ok, false);
  await e.command('loop');
  e.node.currentTime = 60;
  await e.listeners.get('ended')();
  assert.equal(e.node.currentTime, 0);
  assert.equal((await e.command('inspect'))[0].state.loop, true);
  await e.command('loop');
  assert.equal(e.listeners.has('ended'), false);
  assert.equal(Object.hasOwn(e.node, 'loop'), false);
});

test('PiP fullscreen acknowledges the exact retained video or audio after Gecko fullscreen succeeds', async () => {
  const e = engine();
  await e.press();
  assert.equal((await e.command('fullscreen', { token: 'wrong-target' }))[0].ok, false);
  assert.deepEqual(e.calls, []);
  const response = (await e.command('fullscreen'))[0];
  assert.equal(response.ok, true);
  assert.equal(response.fullscreen, true);
  assert.equal(e.document.fullscreenElement, e.node);
  const audio = engine('audio');
  await audio.press();
  assert.equal((await audio.command('fullscreen'))[0].fullscreen, true);
  assert.equal(audio.document.fullscreenElement, audio.node);
});

test('a new long press keeps element identity and complete ancestor link text', async () => {
  const e = engine('a');
  await e.press();
  const first = e.notifications[0];
  assert.equal(first.linkText, 'Complete link text');
  await e.press();
  const next = e.notifications[1];
  assert.notEqual(first.token, next.token);
  assert.equal(first.elementId, next.elementId);
});

test('a reload of the same media URL invalidates the retained claim during decoder inspection', async () => {
  const e = engine();
  await e.press();
  e.listeners.get('loadstart')({ type: 'loadstart', isTrusted: true });
  assert.equal((await e.command('inspect'))[0].ok, false);
  assert.equal((await e.command('fullscreen'))[0].ok, false);
});

test('copy uses the selected decoded SVG or AVIF pixels without another resource request', async () => {
  for (const format of ['svg', 'avif']) {
    const e = engine('img', { currentSrc: `https://fixture.invalid/picture.${format}`,
      complete: true, naturalWidth: 4000, naturalHeight: 2000 });
    const drawings = [];
    e.document.createElement = name => {
      assert.equal(name, 'canvas');
      return { getContext: () => ({ drawImage: (...args) => drawings.push(args) }),
        toDataURL: mime => { assert.equal(mime, 'image/jpeg'); return 'data:image/jpeg;base64,' + btoa('\xff\xd8\xfffixture'); } };
    };
    await e.press();
    const results = await e.command('raster');
    assert.equal(drawings[0][0], e.node);
    assert.equal(drawings[0][3], 2048);
    assert.equal(drawings[0][4], 1024);
    assert.equal(results[0].mime, 'image/jpeg');
    assert.equal(results[1].phase, 'chunk');
    assert.equal(e.channels.length, 0);
  }
});

test('resource channel is bound to the originating document and cookie policy, uses bounded backpressure', async () => {
  const e = engine('a');
  await e.press();
  const results = [];
  await e.actor.command({ operation: 'resource', image: false, token: e.actor.target.token, request: 15 }, value => results.push(value));
  const channel = e.channels[0];
  assert.equal(channel.options.loadingNode, e.document);
  assert.equal(channel.options.securityFlags, 3);
  assert.equal(channel.options.uri, e.node.href);
  assert.equal(Object.hasOwn(channel.options, 'triggeringPrincipal'), false);
  channel.listener.onStartRequest(channel);
  channel.listener.onDataAvailable(channel, 'fixture', 0, 7);
  assert.equal(channel.suspends, 1);
  assert.equal(results[1].data, btoa('fixture'));
  await e.command('resource-ack', { request: 14 });
  assert.equal(channel.resumes, 0);
  await e.command('resource-ack', { request: 15 });
  assert.equal(channel.resumes, 1);
  channel.listener.onStopRequest(channel, 0);
  assert.equal(results[2].ok, true);
  assert.equal(e.actor.resource, null);
});

test('resource fetch refuses forged URL, changed target, private HTTP and unsupported schemes', async () => {
  const e = engine('a');
  await e.press();
  await e.command('resource', { image: false, url: 'https://attacker.invalid/steal' });
  assert.equal(e.channels[0].options.uri, e.node.href);
  e.actor.release();
  e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
  e.node.href = 'http://fixture.invalid/file';
  await e.press();
  assert.equal((await e.command('resource', { image: false }))[0].ok, false);
  e.node.href = 'file:///private/data';
  await e.press();
  assert.equal((await e.command('resource', { image: false }))[0].ok, false);
  assert.equal(e.channels.length, 1);
});

test('navigation cancels resource streams and removes media listeners and loops', async () => {
  const media = engine();
  await media.press();
  await media.command('loop');
  media.actor.handleEvent({ type: 'pagehide' });
  assert.equal(media.listeners.size, 0);
  assert.equal((await media.command('fullscreen'))[0].ok, false);
  const download = engine('a');
  await download.press();
  await download.command('resource', { image: false });
  const channel = download.channels[0];
  channel.listener.onStartRequest(channel);
  channel.listener.onDataAvailable(channel, 'fixture', 0, 7);
  download.actor.didDestroy();
  assert.equal(channel.resumes, 1);
  assert.equal(channel.cancelled, -1);
});

test('oversized responses and private redirect downgrades are cancelled before transfer', async () => {
  const e = engine('a');
  e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
  await e.press();
  await e.command('resource', { image: false });
  const channel = e.channels[0];
  let decision;
  channel.notificationCallbacks.asyncOnChannelRedirect(channel,
    { URI: { spec: 'http://fixture.invalid/file', scheme: 'http' } }, 0, { onRedirectVerifyCallback: value => { decision = value; } });
  assert.equal(decision, -1);
  channel.contentLength = 33 * 1024 * 1024;
  channel.listener.onStartRequest(channel);
  assert.equal(channel.cancelled, -1);
});

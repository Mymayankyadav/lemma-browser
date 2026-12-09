// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const menuAssets = new URL('../../browser-shell/menu/src/main/assets/lemma-owner-menu/', import.meta.url);
const source = readFileSync(new URL('menu_child.mjs', menuAssets), 'utf8');
const bridge = readFileSync(new URL('menu_bridge.js', menuAssets), 'utf8');

function startBridge() {
  const events = new Map();
  const ports = [];
  const commands = [];
  function connectNative() {
    const port = {
      messages: [], disconnects: 0,
      onMessage: { addListener(handler) { port.receive = handler; } },
      onDisconnect: { addListener(handler) { port.closed = handler; } },
      postMessage(value) { this.messages.push(value); },
      disconnect() { this.disconnects++; },
    };
    ports.push(port);
    return port;
  }
  const sandbox = {
    browser: { runtime: { connectNative } },
    addEventListener: (name, handler) => events.set(name, handler),
    lemmaOwnerMenuCommand: value => commands.push(JSON.parse(value).operation),
  };
  vm.runInNewContext(bridge, sandbox);
  return { ports, commands, fire: name => events.get(name)(), post: value => sandbox.lemmaOwnerMenuPost(value) };
}

test('ordinary documents and their frames need no native menu connection', () => {
  const doc = startBridge();
  doc.fire('pageshow');
  doc.fire('pagehide');
  doc.post('late context');
  doc.fire('pageshow');
  assert.equal(doc.ports.length, 0);
  doc.post('first trusted context');
  doc.post('target update');
  assert.equal(doc.ports.length, 1);
  assert.deepEqual(doc.ports[0].messages, ['first trusted context', 'target update']);
});

for (const first of ['pagehide', 'close-port']) {
  test(`a queued disconnect and ${first} retire just the originating menu port`, () => {
    const doc = startBridge();
    doc.post('first context');
    const [old] = doc.ports;
    if (first === 'pagehide') doc.fire('pagehide');
    old.receive({ operation: 'close-port' });
    doc.fire('pagehide');
    doc.post('late context');
    assert.equal(old.disconnects, 1);
    assert.equal(doc.ports.length, 1);
    assert.deepEqual(doc.commands, ['release']);
    doc.fire('pageshow');
    doc.post('restored context');
    old.closed();
    old.receive({ operation: 'close-port' });
    doc.ports[1].receive({ operation: 'inspect' });
    assert.deepEqual(doc.ports[1].messages, ['restored context']);
    assert.deepEqual(doc.commands, ['release', 'inspect']);
    assert.equal(doc.ports[1].disconnects, 0);
  });
}

test('the menu and the Personal download observer have separate extension identities and permissions', () => {
  const menu = JSON.parse(readFileSync(new URL('manifest.json', menuAssets), 'utf8'));
  const observer = JSON.parse(readFileSync(new URL('../../browser-shell/src/main/res/raw/manifest.json', import.meta.url), 'utf8'));
  assert.equal(menu.browser_specific_settings.gecko.id, 'owner-menu@lemma.invalid');
  assert.equal(observer.browser_specific_settings.gecko.id, 'download-requests@lemma.invalid');
  assert.equal(observer.incognito, 'not_allowed');
  assert.ok(!menu.permissions.includes('webRequestBlocking'));
  assert.ok(!observer.permissions.includes('nativeMessagingFromContent'));
  for (const script of [...menu.background.scripts, ...menu.content_scripts[0].js,
    menu.experiment_apis.lemmaOwnerMenu.parent.script, menu.experiment_apis.lemmaOwnerMenu.schema]) {
    assert.ok(readFileSync(new URL(script, menuAssets)).length > 0);
  }
});

function engine(type = 'video', fields = {}, hasContext = true) {
  const notifications = [];
  const calls = [];
  const sandbox = { lemmaOwnerMenuPost: value => notifications.push(JSON.parse(value)) };
  const document = { nodePrincipal: { originAttributes: { privateBrowsingId: 0, geckoViewSessionContextId: 'personal' } } };
  const listeners = new Map();
  const touchListeners = new Map();
  const synthesized = [];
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
  const dnsQueries = [];
  const dnsState = { addresses: ['8.8.8.8'], status: 0 };
  const loadContext = { useTrackingProtection: true };
  let serial = 0;
  const imports = {
    ExtensionProcessScript: { getExtensionChild: () => ({ getContext: () => hasContext ? { sandbox } : null }) },
    NetUtil: {
      newChannel: options => {
        const channel = { options, suspends: 0, resumes: 0, contentType: 'text/plain', contentLength: 7,
          loadFlags: 0, remoteAddress: '8.8.8.8', remotePort: 443,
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
      return { scheme: url.protocol.slice(0, -1), userPass: url.username || url.password,
        asciiHost: url.hostname, query: url.search.slice(1), ref: url.hash.slice(1), port: url.port ? Number(url.port) : -1 };
    } }, prefs: { getIntPref: (_pref, fallback) => fallback }, tm: { mainThread: {} }, dns: { asyncResolve(...args) {
      dnsQueries.push(args);
      const addresses = [...dnsState.addresses];
      args[4].onLookupComplete({}, { QueryInterface() { return this; }, hasMore: () => addresses.length > 0,
        getNextAddrAsString: () => addresses.shift() }, dnsState.status);
      return { cancel() {} };
    } } },
    Cu: { waiveXrays: value => value, exportFunction: (fn, global, { defineAs }) => { global[defineAs] = fn; } },
    Ci: { nsILoadInfo: { SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL: 1, SEC_COOKIES_INCLUDE: 2, SEC_COOKIES_OMIT: 4 },
      nsIContentPolicy: { TYPE_SAVEAS_DOWNLOAD: 99, TYPE_IMAGE: 3 }, nsIHttpChannel: {}, nsIHttpChannelInternal: {},
      nsIDNSService: { RESOLVE_TYPE_DEFAULT: 0, RESOLVE_DEFAULT_FLAGS: 0 }, nsIDNSAddrRecord: {},
      nsIRequest: { LOAD_ANONYMOUS: 8, LOAD_BYPASS_CACHE: 16, INHIBIT_CACHING: 32 },
      nsIChannel: { LOAD_BYPASS_SERVICE_WORKER: 64 }, nsILoadContext: { equals(other) { return other === this; } } },
    Cr: { NS_OK: 0, NS_ERROR_ABORT: -1 }, Components: { isSuccessCode: status => status === 0 }, btoa,
  };
  vm.runInNewContext(source.replace('export class LemmaOwnerMenuChild', 'globalThis.Actor = class LemmaOwnerMenuChild'), context);
  const actor = new context.Actor();
  document.hasFocus = () => true;
  document.elementFromPoint = () => node;
  actor.contentWindow = { document, windowUtils: { setHandlingUserInput: () => ({ destruct() {} }) },
    MouseEvent: { MOZ_SOURCE_TOUCH: 5 },
    addEventListener: (name, listener) => touchListeners.set(name, listener),
    removeEventListener: (name, listener) => { if (touchListeners.get(name) === listener) touchListeners.delete(name); },
    synthesizeMouseEvent: (...args) => synthesized.push(args),
  };
  actor.docShell = { QueryInterface: () => loadContext };
  const press = (isTrusted = true) => actor.handleEvent({ type: 'contextmenu', isTrusted, composedTarget: node, screenX: 70, screenY: 32 });
  const touch = (type, timeStamp, fields = {}, override = {}) => {
    const point = { target: node, identifier: 1, clientX: 44, clientY: 20, ...fields };
    touchListeners.get(type)?.handleEvent({ type, timeStamp, isTrusted: true, changedTouches: [point],
      touches: type === 'touchend' ? [] : [point], ...override });
  };
  const command = async (operation, extra = {}) => {
    const replies = [];
    await actor.command({ operation, request: 1, token: actor.target?.token, ...extra }, reply => replies.push(reply));
    return replies;
  };
  return { actor, node, document, notifications, calls, listeners, channels, press, command, touch, synthesized,
    dnsQueries, dnsState, loadContext, interfaces: context.Ci };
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

test('a context gesture before the content script has a sandbox leaves the target unclaimed', async () => {
  const e = engine('img', {}, false);
  await e.press();
  assert.equal(e.actor.target, undefined);
  assert.deepEqual(e.notifications, []);
});

test('a repeated image hold missing its Gecko context event requests only a fresh context hit test', async () => {
  const e = engine('img');
  e.touch('touchstart', 10);
  e.touch('touchend', 900);
  assert.equal(e.synthesized.length, 0);

  await e.press();
  const first = e.notifications.at(-1);
  e.touch('touchstart', 1_100);
  e.touch('touchend', 1_900);
  e.touch('touchend', 2_000);
  assert.equal(e.synthesized.length, 1);
  const [type, x, y, data, options] = e.synthesized[0];
  assert.deepEqual([type, x, y, data.identifier, data.inputSource, data.button, data.buttons, options.toWindow],
    ['contextmenu', 44, 20, 1, 5, 0, 1, true]);

  // Gecko dispatches the context event to the native delegate and the same actor as usual.
  await e.press();
  const next = e.notifications.at(-1);
  assert.equal(next.elementId, first.elementId);
  assert.notEqual(next.token, first.token);
});

test('repeat recovery yields to normal Gecko events and requires a completed owner hold on the same image', async () => {
  for (const [name, during, endTime] of [
    ['native context', async e => e.press()],
    ['short tap', () => {}, 1_100],
    ['touch cancelled', e => e.touch('touchcancel', 1_400)],
    ['moved then returned', e => e.touch('touchmove', 1_400, { clientX: 62 })],
    ['second finger', e => e.touch('touchstart', 1_400, {}, { touches: [{}, {}] })],
    ['page prevented gesture', e => e.touch('touchmove', 1_400, {}, { defaultPrevented: true })],
    ['another image is now under the point', e => { e.document.elementFromPoint = () => ({}); }],
    ['image source replaced', e => { e.node.currentSrc = 'https://fixture.invalid/new.png'; }],
    ['native window lost focus', e => { e.document.hasFocus = () => false; }],
    ['page left', e => e.actor.handleEvent({ type: 'pagehide', isTrusted: true })],
  ]) {
    const e = engine('img');
    await e.press();
    e.touch('touchstart', 1_000);
    await during(e);
    e.touch('touchend', endTime ?? 1_800);
    assert.equal(e.synthesized.length, 0, name);
  }
  const e = engine('img');
  await e.press();
  e.touch('touchstart', 1_000, {}, { isTrusted: false });
  e.touch('touchend', 1_800);
  assert.equal(e.synthesized.length, 0, 'a page-generated touch cannot start an owner hold');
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

test('only starting playback enters the Gecko user-input scope', async () => {
  const e = engine('audio');
  const activation = [];
  e.actor.contentWindow.windowUtils.setHandlingUserInput = handling => {
    assert.equal(handling, true);
    activation.push('begin');
    return { destruct: () => activation.push('end') };
  };
  let finishPlayback;
  e.node.play = () => {
    activation.push('play');
    return new Promise(resolve => {
      finishPlayback = () => { e.node.paused = false; resolve(); };
    });
  };

  await e.press();
  await e.command('inspect');
  assert.equal((await e.command('play', { token: 'stale-token' }))[0].ok, false);
  assert.deepEqual(activation, []);

  const pending = e.command('play');
  assert.deepEqual(activation, ['begin', 'play', 'end']);
  finishPlayback();
  assert.equal((await pending)[0].state.playing, true);
  assert.equal((await e.command('play'))[0].state.playing, false);
  assert.deepEqual(e.calls, ['pause']);
  assert.deepEqual(activation, ['begin', 'play', 'end']);

  e.node.play = () => { throw new Error('Playback failed'); };
  await assert.rejects(e.command('play'), /Playback failed/);
  assert.deepEqual(activation, ['begin', 'play', 'end', 'begin', 'end']);
});

test('reopening an audio menu renews the target claim and preserves the element loop', async () => {
  const e = engine('audio', { currentSrc: 'https://fixture.invalid/tone.wav' });
  await e.press();
  const first = e.notifications.at(-1);
  await e.press();
  const second = e.notifications.at(-1);
  assert.notEqual(second.token, first.token);
  assert.equal(second.elementId, first.elementId);

  assert.equal((await e.command('inspect', { token: first.token }))[0].ok, false);
  assert.equal((await e.command('loop', { token: first.token }))[0].ok, false);
  assert.equal(e.listeners.has('ended'), false);

  const toggled = (await e.command('loop', { token: second.token }))[0];
  assert.equal(toggled.ok, true);
  assert.equal(toggled.state.loop, true);
  const repeat = e.listeners.get('ended');

  await e.press();
  const third = e.notifications.at(-1);
  assert.notEqual(third.token, second.token);
  assert.equal(third.elementId, second.elementId);
  assert.equal(third.loop, true);
  assert.equal(e.listeners.get('ended'), repeat);
});

test('an earlier decoder result cannot overwrite a newer context claim', async () => {
  let resolveEarlier;
  const earlierDecoder = new Promise(resolve => { resolveEarlier = resolve; });
  const wave = { decoder: { containerType: 'audio/wave' } };
  let decoderRequests = 0;
  const e = engine('audio', {
    currentSrc: 'https://fixture.invalid/tone.wav',
    mozRequestDebugInfo: () => ++decoderRequests === 1 ? earlierDecoder : Promise.resolve(wave),
  });

  const earlierPress = e.press();
  const earlierToken = e.actor.target.token;
  await e.press();
  const newer = e.notifications.at(-1);
  assert.notEqual(newer.token, earlierToken);
  assert.equal(newer.live, true);
  assert.equal(newer.kind, 'DIRECT_FILE');

  resolveEarlier(wave);
  await earlierPress;
  assert.deepEqual(e.notifications, [newer]);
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

test('replacing a transfer settles it and its old timeout cannot cancel the newer request', async () => {
  const e = engine('a');
  await e.press();
  const first = [];
  await e.actor.command({ operation: 'resource', image: false, token: e.actor.target.token, request: 71 }, value => first.push(value));
  const old = e.channels[0];
  old.listener.onStartRequest(old);
  await e.press();
  assert.equal(old.cancelled, -1);
  assert.equal(first.at(-1).phase, 'end');
  assert.equal(first.at(-1).ok, false);
  await e.command('resource', { image: false, request: 72 });
  const current = e.channels[1];
  await e.command('resource-cancel', { request: 71 });
  assert.equal(current.cancelled, undefined);
  assert.equal(e.actor.resource.request, 72);
  await e.command('resource-cancel');
  assert.equal(current.cancelled, undefined);
  await e.command('resource-cancel', { request: 72 });
  assert.equal(current.cancelled, -1);
});

test('the provenance menu returns local context without opening a Personal image channel', async () => {
  const address = 'https://images.example.com/swatch.png';
  const e = engine('img', { currentSrc: address });
  Object.assign(e.document, { documentURI: 'https://publisher.example.com/article', title: 'Swatch', querySelector: () => null });
  await e.press();
  const [selection] = await e.command('provenance-context');
  assert.equal(selection.image, address);
  assert.equal(selection.map.title, 'Swatch');
  const [proof] = await e.command('provenance-image-proof');
  assert.equal(proof?.ok, false);
  assert.equal(e.dnsQueries.length, 0);
  assert.equal(e.channels.length, 0);
});

test('reverse search keeps profile protection, omits credentials and proves the public DNS and connection peer', async () => {
  const e = engine('img', { currentSrc: 'https://images.fixture.test/swatch.png' });
  e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
  await e.press();
  const replies = await e.command('public-image');
  assert.equal(e.dnsQueries[0][6], e.document.nodePrincipal.originAttributes);
  const channel = e.channels[0];
  assert.equal(channel.options.loadingNode, e.document);
  assert.equal(channel.options.securityFlags, 5);
  assert.equal(channel.options.contentPolicyType, e.interfaces.nsIContentPolicy.TYPE_IMAGE);
  assert.equal(channel.notificationCallbacks.getInterface(e.interfaces.nsILoadContext), e.loadContext);
  assert.equal(channel.loadFlags, 8 | 16 | 32 | 64);
  assert.equal(channel.blockAuthPrompt, true);
  assert.equal(channel.redirectionLimit, 0);
  channel.contentType = 'image/png';
  channel.listener.onStartRequest(channel);
  assert.equal(replies[0].publicImage, true);
  assert.equal(channel.cancelled, -1); // Cancel at headers; no resource or credentials leave Gecko.
});

test('reverse search never approves split-DNS private hosts, different proxy peers or blocked private channels', async () => {
  for (const address of ['127.0.0.1', '10.0.0.9', '172.16.0.1', '192.168.0.3', '100.64.0.1',
    '169.254.2.1', '192.0.2.1', '198.51.100.1', '203.0.113.4', '::1', 'fd00::1', 'fe80::1', '2001:db8::1']) {
    const e = engine('img', { currentSrc: 'https://images.fixture.test/swatch.png' });
    e.dnsState.addresses = [address];
    await e.press();
    assert.equal((await e.command('public-image'))[0].publicImage, false);
    assert.equal(e.channels.length, 0, `private endpoint ${address} must not be probed or sent to a provider`);
  }
  for (const blocked of [false, true]) {
    const e = engine('img', { currentSrc: 'https://images.fixture.test/swatch.png' });
    e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
    await e.press();
    const replies = await e.command('public-image');
    const channel = e.channels[0];
    channel.contentType = 'image/png';
    channel.remoteAddress = '8.8.4.4'; // A public proxy is still not proof that this host is public.
    if (blocked) channel.listener.onStopRequest(channel, -1); // Gecko tracking protection owns this decision.
    else channel.listener.onStartRequest(channel);
    assert.equal(replies[0].publicImage, false);
  }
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

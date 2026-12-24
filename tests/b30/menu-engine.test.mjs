// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import test from 'node:test';
import vm from 'node:vm';

const menuAssets = new URL('../../browser-shell/menu/src/main/assets/lemma-owner-menu/', import.meta.url);
const source = readFileSync(new URL('menu_child.mjs', menuAssets), 'utf8');
const bridge = readFileSync(new URL('menu_bridge.js', menuAssets), 'utf8');

const mediaBridge = readFileSync(new URL('media_bridge.js', menuAssets), 'utf8');
const manifest = JSON.parse(readFileSync(new URL('manifest.json', menuAssets), 'utf8'));

function startBridge(script = bridge, { media = false, frame = false, privateMode = false } = {}) {
  const events = new Map();
  const ports = [];
  const commands = [];
  const bindings = [];
  let notifyMutation;
  function listen(name, handler) {
    if (!events.has(name)) events.set(name, new Set());
    events.get(name).add(handler);
  }
  function connectNative(name) {
    const port = {
      name, messages: [], disconnects: 0,
      onMessage: { addListener(handler) { port.receive = handler; } },
      onDisconnect: { addListener(handler) { port.closed = handler; } },
      postMessage(value) { this.messages.push(value); },
      disconnect() { this.disconnects++; },
    };
    ports.push(port);
    return port;
  }
  const sandbox = {
    browser: { extension: { inIncognitoContext: privateMode }, runtime: { connectNative,
      sendMessage: async message => { bindings.push(message.type); return false; } } },
    document: { querySelector: () => media ? {} : null, querySelectorAll: () => [] },
    window: { addEventListener: listen, removeEventListener: (name, handler) => events.get(name)?.delete(handler) },
    location: { href: 'https://fixture.invalid/media' },
    MutationObserver: class {
      constructor(handler) { this.handler = handler; }
      observe() { notifyMutation = this.handler; }
      disconnect() { notifyMutation = undefined; }
    }, setTimeout, clearTimeout,
    addEventListener: listen,
    lemmaOwnerMenuCommand: value => commands.push(JSON.parse(value).operation),
    lemmaOwnerMediaCommand: value => commands.push(JSON.parse(value).operation),
  };
  sandbox.window.top = frame ? {} : sandbox.window;
  vm.createContext(sandbox);
  const run = source => vm.runInContext(source, sandbox);
  run(script);
  return { ports, commands, bindings, sandbox, run, mutate: () => notifyMutation?.(), setMedia: present => { media = present; },
    fire: (name, event) => events.get(name)?.forEach(handler => handler(event)), post: value => sandbox.lemmaOwnerMenuPost(value) };
}

async function runPhase(doc, phase, read = name => readFileSync(new URL(name, menuAssets), 'utf8')) {
  for (const item of manifest.content_scripts.filter(item => item.run_at === phase)) {
    for (const name of item.js) doc.run(await read(name));
  }
}

test('Gecko can finish the document_start scripts while the media script is still unavailable', async () => {
  const doc = startBridge('');
  let finishMedia;
  const unavailable = new Promise(resolve => { finishMedia = resolve; });
  const phase = runPhase(doc, 'document_start',
    name => name === 'media_bridge.js' ? unavailable : readFileSync(new URL(name, menuAssets), 'utf8'));
  try {
    assert.equal(await Promise.race([phase.then(() => 'parsed'), new Promise(resolve =>
      setImmediate(() => resolve('waiting for media')))]), 'parsed');
    assert.equal(doc.ports.length, 0);
  } finally {
    finishMedia(mediaBridge);
    await phase;
  }
});

test('ordinary documents, frames and Private players never queue an unowned native connection', async () => {
  for (const state of [{}, { frame: true }, { media: true, privateMode: true }]) {
    const doc = startBridge('', state);
    for (const phase of ['document_start', 'document_end', 'document_idle']) await runPhase(doc, phase);
    for (const event of ['pageshow', 'pagehide', 'pageshow']) doc.fire(event);
    assert.equal(doc.ports.length, 0);
    assert.deepEqual(doc.bindings, []);
  }
});

test('a paused player reports its address immediately and a late metadata event discovers new media', () => {
  for (const initiallyPresent of [true, false]) {
    const doc = startBridge(mediaBridge, { media: initiallyPresent });
    if (!initiallyPresent) {
      assert.equal(doc.ports.length, 0);
      doc.setMedia(true);
      doc.fire('loadedmetadata');
    }
    assert.equal(doc.ports.length, 1);
    assert.equal(doc.ports[0].name, 'lemma.media_save');
    assert.deepEqual(JSON.parse(doc.ports[0].messages[0]), {
      type: 'b36-media-present', present: true, address: 'https://fixture.invalid/media',
    });
    assert.deepEqual(doc.bindings, []);
  }
});

test('a dynamically inserted paused player can advertise presence without a metadata event', async () => {
  const doc = startBridge(mediaBridge);
  doc.setMedia(true);
  doc.mutate();
  await new Promise(resolve => setTimeout(resolve, 100));
  assert.equal(doc.ports.length, 1);
  assert.equal(JSON.parse(doc.ports[0].messages[0]).present, true);
});

test('a trusted form edit sends only the dirty signal to the active profile', () => {
  for (const privateMode of [false, true]) {
    const doc = startBridge(bridge, { privateMode });
    class Input {}
    Object.assign(doc.sandbox, {
      HTMLInputElement: Input, HTMLTextAreaElement: class {}, HTMLSelectElement: class {},
    });
    const target = Object.assign(new Input(), { name: 'draft', value: 'Keep this draft' });
    doc.fire('input', { target, isTrusted: false });
    doc.fire('input', { target: {}, isTrusted: true });
    assert.equal(doc.ports.length, 0);
    doc.fire('input', { target, isTrusted: true });
    assert.equal(doc.ports.length, 1);
    assert.equal(doc.ports[0].name, 'lemma.owner_menu');
    assert.deepEqual(doc.ports[0].messages.map(value => JSON.parse(value)), [{ type: 'dirty' }]);
    doc.fire('pagehide');
    doc.fire('input', { target, isTrusted: true });
    assert.equal(doc.ports.length, 1);
    assert.equal(doc.ports[0].messages.length, 1);
  }
});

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

for (const first of ['pagehide', 'b36-close-port']) {
  test(`B36 retires only the original media port across ${first} and a queued disconnect`, () => {
    const doc = startBridge(mediaBridge, { media: true });
    const [old] = doc.ports;
    if (first === 'pagehide') doc.fire('pagehide');
    old.receive({ operation: 'b36-close-port' });
    doc.fire('pagehide');
    assert.equal(old.disconnects, 1);
    assert.deepEqual(doc.commands, ['b36-release']);

    doc.fire('pageshow');
    const restored = doc.ports[1];
    old.closed();
    old.receive({ operation: 'b36-close-port' });
    restored.receive({ operation: 'b36-presence' });
    assert.deepEqual(doc.commands, ['b36-release']);
    assert.equal(restored.disconnects, 0);
    assert.equal(restored.messages.length, 2);
    assert.equal(JSON.parse(restored.messages[1]).type, 'b36-media-present');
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
  for (const script of [...menu.background.scripts, ...menu.content_scripts.flatMap(item => item.js),
    menu.experiment_apis.lemmaOwnerMenu.parent.script, menu.experiment_apis.lemmaOwnerMenu.schema]) {
    assert.ok(readFileSync(new URL(script, menuAssets)).length > 0);
  }
});

function engine(type = 'video', fields = {}, hasContext = true, contentSandbox) {
  const notifications = [];
  const calls = [];
  const sandbox = contentSandbox ?? { lemmaOwnerMenuPost: value => notifications.push(JSON.parse(value)) };
  const document = { URL: 'https://fixture.invalid/lesson',
    nodePrincipal: { originAttributes: { privateBrowsingId: 0, geckoViewSessionContextId: 'personal' } } };
  const listeners = new Map();
  const touchListeners = new Map();
  const synthesized = [];
  const node = {
    localName: type, ownerDocument: document, isConnected: true,
    currentSrc: type === 'a' ? '' : 'https://fixture.invalid/clear.mp4', src: '',
    href: type === 'a' ? 'https://fixture.invalid/file.txt' : '',
    srcObject: null, isEncrypted: false, readyState: 2, duration: 60, currentTime: 12, textContent: 'Complete link text',
    paused: true, ended: false, seekable: { length: 1, start: () => 0, end: () => 60 },
    id: 'fixture-media',
    getAttribute: name => name === 'src' ? node.src || null : null,
    querySelectorAll: () => [],
    mozRequestDebugInfo: async () => ({ decoder: { containerType: type === 'audio' ? 'audio/wave' : 'video/mp4' } }),
    closest: () => type === 'a' ? node : null,
    addEventListener: (name, listener) => listeners.set(name, listener),
    removeEventListener: (name, listener) => { if (listeners.get(name) === listener) listeners.delete(name); },
    play: async () => { calls.push('play'); node.paused = false; },
    pause: () => { calls.push('pause'); node.paused = true; },
    requestFullscreen: async () => { calls.push('fullscreen'); document.fullscreenElement = node; },
    ...fields,
  };
  document.querySelectorAll = selector => selector === '*' ? [node] : [];
  const channels = [];
  const deadlines = [];
  let bodyReadCount = 0;
  const dnsQueries = [];
  const dnsState = { addresses: ['8.8.8.8'], status: 0 };
  const safeBrowsing = { checked: [], status: 0 };
  const loadContext = { useTrackingProtection: true };
  let serial = 0;
  const imports = {
    ExtensionProcessScript: { getExtensionChild: () => ({ getContext: () => hasContext ? { sandbox } : null }) },
    NetUtil: {
      newChannel: options => {
        const channel = { options, suspends: 0, resumes: 0, contentType: 'text/plain', contentLength: 7,
          loadFlags: 0, remoteAddress: '8.8.8.8', remotePort: 443,
          URI: { spec: options.uri, scheme: new URL(options.uri).protocol.slice(0, -1) }, requestSucceeded: true,
          responseStatus: 200,
          QueryInterface() { return this; }, getResponseHeader: () => '',
          asyncOpen(listener) { this.listener = listener; },
          suspend() { this.suspends++; }, resume() { this.resumes++; }, cancel(status) { this.cancelled = status; },
        };
        channels.push(channel);
        return channel;
      },
      readInputStreamToString: input => { bodyReadCount++; return input; },
    },
    setTimeout: (fn, delay) => {
      if (delay === 1_500) {
        const timer = { fn, delay, cleared: false };
        deadlines.push(timer);
        return timer;
      }
      return delay === 900 ? setTimeout(fn, 0) : 1;
    },
    clearTimeout: timer => {
      if (deadlines.includes(timer)) timer.cleared = true;
      else if (typeof timer === 'object') clearTimeout(timer);
    },
  };
  const context = {
    JSWindowActorChild: class {},
    ChromeUtils: { importESModule: () => imports, generateQI: () => function () { return this; } },
    Services: { uuid: { generateUUID: () => `fixture-target-${++serial}` }, scriptSecurityManager: {
      createContentPrincipal: uri => uri,
    }, io: { newURI: value => {
      const url = new URL(value);
      return { scheme: url.protocol.slice(0, -1), userPass: url.username || url.password,
        spec: url.href, filePath: url.pathname, asciiHost: url.hostname, query: url.search.slice(1), ref: url.hash.slice(1),
        port: url.port ? Number(url.port) : -1 };
    } }, prefs: { getIntPref: (_pref, fallback) => fallback }, tm: { mainThread: {} }, dns: { asyncResolve(...args) {
      dnsQueries.push(args);
      const addresses = [...dnsState.addresses];
      args[4].onLookupComplete({}, { QueryInterface() { return this; }, hasMore: () => addresses.length > 0,
        getNextAddrAsString: () => addresses.shift() }, dnsState.status);
      return { cancel() {} };
    } } },
    Cu: { waiveXrays: value => value, exportFunction: (fn, global, { defineAs }) => { global[defineAs] = fn; } },
    Cc: { '@mozilla.org/security/hash;1': { createInstance: () => {
      const hash = createHash('sha256');
      return { init() {}, update(bytes) { hash.update(bytes); }, finish() { return hash.digest('base64'); } };
    } }, '@mozilla.org/url-classifier/dbservice;1': { getService: () => ({
      classify(uri, complete) {
        safeBrowsing.checked.push(uri.spec);
        complete(safeBrowsing.status);
        return true;
      },
    }) } },
    Ci: { nsILoadInfo: { SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL: 1, SEC_COOKIES_INCLUDE: 2, SEC_COOKIES_OMIT: 4 },
      nsICryptoHash: { SHA256: 4 },
      nsIContentPolicy: { TYPE_SAVEAS_DOWNLOAD: 99, TYPE_IMAGE: 3 }, nsIHttpChannel: {}, nsIHttpChannelInternal: {},
      nsIDNSService: { RESOLVE_TYPE_DEFAULT: 0, RESOLVE_DEFAULT_FLAGS: 0 }, nsIDNSAddrRecord: {},
      nsIRequest: { LOAD_ANONYMOUS: 8, LOAD_BYPASS_CACHE: 16, INHIBIT_CACHING: 32 },
      nsIChannel: { LOAD_BYPASS_SERVICE_WORKER: 64 }, nsILoadContext: { equals(other) { return other === this; } } },
    Cr: { NS_OK: 0, NS_ERROR_ABORT: -1 }, Components: { isSuccessCode: status => status === 0 }, btoa, TextEncoder,
  };
  vm.runInNewContext(source.replace('export class LemmaOwnerMenuChild', 'globalThis.Actor = class LemmaOwnerMenuChild'), context);
  const actor = new context.Actor();
  document.hasFocus = () => true;
  document.elementFromPoint = () => node;
  actor.contentWindow = { document, navigator: {}, getComputedStyle: () => ({ visibility: 'visible' }),
    windowUtils: { setHandlingUserInput: () => ({ destruct() {} }) },
    MouseEvent: { MOZ_SOURCE_TOUCH: 5 },
    addEventListener: (name, listener) => touchListeners.set(name, listener),
    removeEventListener: (name, listener) => { if (touchListeners.get(name) === listener) touchListeners.delete(name); },
    synthesizeMouseEvent: (...args) => synthesized.push(args),
  };
  document.defaultView = actor.contentWindow;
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
  async function media(operation, extra = {}) {
    const replies = [];
    await actor.mediaCommand(document, { operation, request: 1, ...extra }, reply => replies.push(reply));
    return replies;
  }
  return { actor, node, document, notifications, calls, listeners, channels, press, command, touch, synthesized,
    dnsQueries, dnsState, loadContext, interfaces: context.Ci, media, safeBrowsing, deadlines,
    get bodyReadCount() { return bodyReadCount; } };
}

test('B69 image size uses one document-owned HEAD and reads no content', async () => {
  const e = engine('img', { currentSrc: 'https://fixture.invalid/picture.png' });
  e.press();
  const replies = await e.command('file-size');
  assert.equal(e.channels.length, 1);
  const channel = e.channels[0];
  assert.equal(channel.requestMethod, 'HEAD');
  assert.equal(channel.options.loadingNode, e.document);
  assert.equal(channel.blockAuthPrompt, true);
  assert.equal(channel.redirectionLimit, 0);
  channel.getResponseHeader = name => name === 'Content-Length' ? '340000' : '';
  channel.listener.onStartRequest(channel);
  assert.equal(replies.length, 1);
  assert.equal(replies[0].ok, true);
  assert.equal(replies[0].size, 340000);
  assert.equal(channel.cancelled, -1);
  assert.equal(e.deadlines[0].cleared, true);
  channel.listener.onDataAvailable(channel, 'must never be read', 0, 18);
  assert.equal(e.bodyReadCount, 0);
  assert.equal(replies.length, 1);
});

test('B69 absent, compressed, malformed and unsafe size values produce no size', async () => {
  for (const [length, encoding] of [['', ''], ['-1', ''], ['12.5', ''],
    ['9007199254740992', ''], ['340000', 'gzip']]) {
    const e = engine('img'); e.press();
    const replies = await e.command('file-size');
    const channel = e.channels[0];
    channel.getResponseHeader = name => name === 'Content-Length' ? length : encoding;
    channel.listener.onStartRequest(channel);
    assert.equal(replies[0].ok, false);
    assert.equal(replies[0].size, undefined);
    assert.equal(e.bodyReadCount, 0);
  }
});

test('B69 size probe expires at1500ms and late headers cannot update it', async () => {
  const e = engine('img'); e.press();
  const replies = await e.command('file-size');
  const channel = e.channels[0];
  assert.equal(e.deadlines.length, 1);
  assert.equal(e.deadlines[0].delay, 1500);
  e.deadlines[0].fn();
  assert.equal(replies[0].ok, false);
  assert.equal(channel.cancelled, -1);
  channel.getResponseHeader = name => name === 'Content-Length' ? '340000' : '';
  channel.listener.onStartRequest(channel);
  assert.equal(replies.length, 1);
});

test('B69 metadata never follows a redirect or survives a changed selected image', async () => {
  const e = engine('img'); e.press();
  const replies = await e.command('file-size');
  const channel = e.channels[0];
  let redirect;
  channel.notificationCallbacks.asyncOnChannelRedirect(channel, {}, 0,
    { onRedirectVerifyCallback: result => { redirect = result; } });
  assert.equal(redirect, -1);
  e.node.currentSrc = 'https://fixture.invalid/replacement.png';
  channel.getResponseHeader = name => name === 'Content-Length' ? '340000' : '';
  channel.listener.onStartRequest(channel);
  assert.equal(replies[0].ok, false);
  assert.equal(replies[0].size, undefined);
});

test('B69 size probe preserves the selected Private image profile and an active transfer', async () => {
  const e = engine('img');
  e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
  e.document.nodePrincipal.originAttributes.geckoViewSessionContextId = 'private-fixture';
  e.press();
  await e.command('file-size');
  assert.equal(e.channels[0].options.loadingNode, e.document);
  assert.equal(e.channels[0].options.loadingNode.nodePrincipal.originAttributes.privateBrowsingId, 1);
  const pending = e.actor.resource;
  const other = await e.command('file-size', { request: 2 });
  assert.equal(other[0].ok, false);
  assert.equal(e.actor.resource, pending);
  assert.equal(e.channels.length, 1);
  assert.equal(e.channels[0].cancelled, undefined);
  e.actor.cancelResource();
});

test('B69 media size reaches the actor only over its current Personal port', async () => {
  const doc = startBridge(mediaBridge, { media: true });
  const port = doc.ports[0];
  const request = { operation: 'b36-size', id: 'owner-player', source: 'https://fixture.invalid/video.mp4', request: 9 };
  await port.receive(request);
  await port.receive({ ...request, operation: 'b36-size-other' });
  doc.fire('pagehide');
  await port.receive(request);
  assert.deepEqual(doc.commands, ['b36-size', 'b36-release']);
  assert.equal(startBridge(mediaBridge, { media: true, privateMode: true }).ports.length, 0);
});

test('B69 direct media size is bound to its listed player and never becomes an audio-track estimate', async () => {
  const e = engine();
  const [list] = await e.media('b36-list');
  const id = list.media[0].id;
  const bad = await e.media('b36-size', { id, source: 'https://fixture.invalid/another.mp4' });
  assert.equal(bad[0].ok, false);
  assert.equal(e.channels.length, 0);
  const replies = await e.media('b36-size', { id, source: e.node.currentSrc });
  const channel = e.channels[0];
  assert.equal(channel.requestMethod, 'HEAD');
  channel.getResponseHeader = name => name === 'Content-Length' ? '48000000' : '';
  channel.listener.onStartRequest(channel);
  assert.equal(replies[0].size, 48000000);
  assert.equal(replies[0].audioSize, undefined);
  assert.equal(e.bodyReadCount, 0);
});

test('B69 protected media and Private media cannot start a size request', async () => {
  for (const privateMode of [false, true]) {
    const e = engine('video', privateMode ? {} : { mediaKeys: {} });
    const [list] = await e.media('b36-list');
    if (privateMode) e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
    const replies = await e.media('b36-size', { id: list.media[0].id, source: e.node.currentSrc });
    assert.equal(replies[0].ok, false);
    assert.equal(e.channels.length, 0);
  }
});

test('a trusted media context restores the paused player’s native port and lists only that player', async () => {
  const doc = startBridge(bridge, { media: true });
  delete doc.sandbox.lemmaOwnerMediaCommand;
  doc.run(mediaBridge);
  doc.ports[0].closed();
  const e = engine('audio', { currentSrc: 'http://127.0.0.1:8765/b9/tone.wav' }, true, doc.sandbox);
  e.document.querySelectorAll = query => query === '*' ? [e.node, { ...e.node, id: 'second-player' }] : [];
  await e.press(false);
  assert.equal(doc.ports.length, 1);
  await e.press();
  const media = doc.ports.find((port, index) => index > 0 && port.name === 'lemma.media_save');
  assert.ok(media, 'the media route must reopen without a DOM mutation or a new navigation');
  assert.equal(JSON.parse(media.messages[0]).present, true);
  await media.receive({ operation: 'b36-list', request: 21, token: e.actor.target.token });
  await new Promise(resolve => setImmediate(resolve));
  const response = JSON.parse(media.messages.at(-1));
  assert.equal(response.request, 21);
  assert.equal(response.media.length, 1);
  assert.equal(response.media[0].source, e.node.currentSrc);
});

test('B36 uses live decoder evidence for its own file format boundary', async () => {
  for (const [fields, expected] of [
    [{ currentSrc: 'https://fixture.invalid/playlist.m3u8' }, 'STREAM'],
    [{ currentSrc: 'https://fixture.invalid/playlist.mpd' }, 'STREAM'],
    [{ currentSrc: 'blob:https://fixture.invalid/source' }, 'STREAM'],
    [{ mediaKeys: {} }, 'PROTECTED'],
    [{ isEncrypted: true }, 'PROTECTED'],
    [{ isEncrypted: undefined }, 'UNKNOWN'],
    [{ currentSrc: 'https://fixture.invalid/extensionless' }, 'UNKNOWN'],
    [{}, 'DIRECT_FILE'],
  ]) {
    const e = engine('video', fields);
    const [result] = await e.media('b36-list');
    assert.equal(result.media[0].kind, expected);
    if (expected !== 'DIRECT_FILE') {
      const [refused] = await e.media('b36-download', { id: result.media[0].id, source: e.node.currentSrc });
      assert.equal(refused.ok, false);
      assert.equal(e.channels.length, 0);
    }
  }
});

test('B36 refuses forged identities, a changed declared source and a Safe Browsing denial', async () => {
  const e = engine();
  const [result] = await e.media('b36-list');
  const entry = result.media[0];
  const [forged] = await e.media('b36-download', { id: entry.id, source: 'https://fixture.invalid/other.mp4' });
  assert.equal(forged.ok, false);
  e.safeBrowsing.status = -1;
  const [denied] = await e.media('b36-download', entry);
  assert.equal(denied.ok, false);
  assert.deepEqual(e.safeBrowsing.checked, [entry.source]);
  e.node.src = 'https://fixture.invalid/changed.mp4';
  const [changed] = await e.media('b36-download', entry);
  assert.equal(changed.ok, false);
  assert.equal(e.channels.length, 0);
});

test('B36 screens a visible site control against its bound GET destination', async () => {
  const e = engine();
  const site = 'https://fixture.invalid/download?id=17';
  const formSite = 'https://fixture.invalid/download';
  const clicked = [];
  let listener;
  const button = { localName: 'button', textContent: 'Download', type: 'submit', name: '',
    disabled: false, isConnected: true, form: { action: formSite, method: 'post', elements: [true] },
    getAttribute: () => null, hasAttribute: () => false, getClientRects: () => [true], closest: () => null,
    addEventListener: (_, handler) => { listener = handler; },
    removeEventListener: () => { listener = null; },
    click: () => {
      clicked.push(true);
      listener({ cancelable: true, defaultPrevented: false, preventDefault() {} });
    } };
  e.document.querySelectorAll = selector => selector === '*' ? [e.node] :
    selector === 'a[href],button' ? [button] : [];
  let [result] = await e.media('b36-list');
  let [entry] = result.media;
  assert.equal(entry.links.length, 0);
  const [refused] = await e.media('b36-site-download', { ...entry, address: site, index: 0 });
  assert.equal(refused.ok, false);
  assert.equal(clicked.length, 0);
  button.form.method = 'get';
  [result] = await e.media('b36-list');
  [entry] = result.media;
  assert.deepEqual(Array.from(entry.links), [formSite]);
  await e.media('b36-site-download', { ...entry, address: formSite, index: 0 });
  assert.deepEqual(e.safeBrowsing.checked, [formSite]);
  assert.equal(clicked.length, 1);
  assert.equal(e.channels[0].options.uri, formSite);
  await e.media('b36-release');
  const anchor = { ...button, localName: 'a', href: site, form: null };
  e.document.querySelectorAll = selector => selector === '*' ? [e.node] :
    selector === 'a[href],button' ? [anchor] : [];
  [result] = await e.media('b36-list');
  [entry] = result.media;
  assert.deepEqual(Array.from(entry.links), [site]);
  const replies = await e.media('b36-site-download', { ...entry, address: site, index: 0 });
  const channel = e.channels[1];
  assert.equal(channel.options.uri, site);
  const destination = { URI: { spec: 'https://cdn.fixture.invalid/assets/asset-17', scheme: 'https' } };
  const status = [];
  channel.notificationCallbacks.asyncOnChannelRedirect(channel, destination, 0, {
    onRedirectVerifyCallback: value => status.push(value),
  });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(replies[0].url, destination.URI.spec);
  await e.media('b36-resource-redirect', { approved: true });
  assert.deepEqual(status, [0]);
});

test('B36 uses a shadow player identity to refuse reopening a replaced playlist item', async () => {
  const e = engine();
  const anchor = { localName: 'a', href: 'https://fixture.invalid/download', textContent: 'Download',
    getClientRects: () => [true], hasAttribute: () => false, closest: () => null };
  const shadow = { querySelectorAll: selector => selector === '*' ? [e.node, anchor] : selector === 'a[href],button' ? [anchor] : [] };
  e.node.getRootNode = () => shadow;
  e.document.querySelectorAll = selector => selector === '*' ? [
    { localName: 'fixture-player', shadowRoot: shadow },
  ] : [];
  const [list] = await e.media('b36-list');
  assert.equal(list.media.length, 1);
  assert.deepEqual(Array.from(list.media[0].links), [anchor.href]);
  const [capture] = await e.media('b36-moment', { id: list.media[0].id });
  assert.equal(capture.ok, true);
  e.node.currentTime = 0;
  const [restored] = await e.media('b36-resume', { ...capture.moment, seconds: capture.moment.position });
  assert.equal(restored.ok, true);
  assert.equal(e.node.currentTime, 12);
  e.node.currentSrc = 'https://fixture.invalid/replacement.mp4';
  e.node.currentTime = 0;
  const [different] = await e.media('b36-resume', { ...capture.moment, seconds: capture.moment.position });
  assert.equal(different.ok, false);
  assert.equal(e.node.currentTime, 0);
});

test('B36 cancels a saved-moment seek still waiting for metadata when the owner leaves', async () => {
  const e = engine();
  const [list] = await e.media('b36-list');
  const [capture] = await e.media('b36-moment', { id: list.media[0].id });
  e.node.currentTime = 0;
  e.node.readyState = 0;
  const pending = e.media('b36-resume', { ...capture.moment, seconds: capture.moment.position });
  await e.media('b36-release');
  e.node.readyState = 2;
  e.listeners.get('loadedmetadata')();
  const [result] = await pending;
  assert.equal(result.ok, false);
  assert.equal(e.node.currentTime, 0);
});

test('B36 checks the chosen file independently of a protected player in the same document', async () => {
  const e = engine();
  const protectedPlayer = { ...e.node, currentSrc: 'https://fixture.invalid/protected.mp4', mediaKeys: {} };
  e.document.querySelectorAll = selector => selector === '*' ? [e.node, protectedPlayer] : [];
  const [list] = await e.media('b36-list');
  assert.deepEqual(Array.from(list.media, item => item.kind), ['DIRECT_FILE', 'PROTECTED']);
  const target = list.media[0];
  const [clear] = await e.media('b36-check', target);
  assert.equal(clear.media.kind, 'DIRECT_FILE');
  e.node.mediaKeys = {};
  const [nowProtected] = await e.media('b36-check', target);
  assert.equal(nowProtected.media.kind, 'PROTECTED');
});

test('B36 can begin a screened direct transfer above the ordinary menu resource limit', async () => {
  const e = engine();
  const [result] = await e.media('b36-list');
  const replies = await e.media('b36-download', result.media[0]);
  const [channel] = e.channels;
  channel.contentLength = 220 * 1024 * 1024;
  channel.contentType = 'video/mp4';
  channel.listener.onStartRequest(channel);
  assert.deepEqual(replies.map(result => result.phase), ['start']);
  assert.equal(channel.cancelled, undefined);
  await e.media('b36-release');
  assert.equal(channel.cancelled, -1);
});

test('B69 Line media holds the final response before its first byte and never replays it', async () => {
  for (const length of [101_000_000, -1]) {
    const e = engine();
    const [result] = await e.media('b36-list');
    const replies = await e.media('b36-download', { ...result.media[0], wifiGate: true });
    const [channel] = e.channels;
    channel.contentLength = length;
    channel.listener.onStartRequest(channel);
    assert.equal(replies[0].held, true);
    assert.equal(replies[0].size, length > 0 ? length : null);
    assert.equal(channel.suspends, 1);
    await e.media('b36-resource-wait');
    await e.command('resource-ack');
    await e.media('b36-resource-ack', { request: 2 });
    assert.equal(channel.resumes, 0);
    assert.equal(e.bodyReadCount, 0);
    await e.media('b36-resource-ack');
    await e.media('b36-resource-ack');
    assert.equal(channel.resumes, 1);
    channel.listener.onDataAvailable(channel, 'data', 0, 4);
    assert.equal(channel.suspends, 2);
    await e.media('b36-resource-wait');
    e.node.mediaKeys = {};
    await e.media('b36-resource-ack');
    assert.equal(channel.cancelled, -1);
    assert.equal(replies.at(-1).ok, false);
    assert.equal(e.channels.length, 1);
  }
});

test('B69 only the active media bridge forwards a wait and page departure cancels suspension', async () => {
  const doc = startBridge(mediaBridge, { media: true });
  await doc.ports[0].receive({ operation: 'b36-resource-wait', request: 1 });
  doc.fire('pagehide');
  await doc.ports[0].receive({ operation: 'b36-resource-wait', request: 1 });
  assert.deepEqual(doc.commands, ['b36-resource-wait', 'b36-release']);
  const e = engine();
  const [result] = await e.media('b36-list');
  const replies = await e.media('b36-download', { ...result.media[0], wifiGate: true });
  const [channel] = e.channels;
  channel.listener.onStartRequest(channel);
  await e.media('b36-resource-wait');
  await e.media('b36-release');
  await e.media('b36-resource-ack');
  assert.equal(channel.cancelled, -1);
  assert.equal(replies.at(-1).ok, false);
  assert.equal(e.bodyReadCount, 0);
});

test('B36 waits for the phone to approve each classified redirect destination', async () => {
  const e = engine();
  const [result] = await e.media('b36-list');
  const replies = await e.media('b36-download', result.media[0]);
  const [channel] = e.channels;
  const destination = { URI: { spec: 'https://never-ask.fixture.invalid/movie.mp4', scheme: 'https' } };
  const redirectStatus = [];
  channel.notificationCallbacks.asyncOnChannelRedirect(channel, destination, 0, {
    onRedirectVerifyCallback: status => redirectStatus.push(status),
  });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(replies[0].phase, 'redirect');
  assert.equal(replies[0].url, destination.URI.spec);
  assert.equal(redirectStatus.length, 0);
  await e.media('b36-resource-redirect', { approved: false });
  assert.deepEqual(redirectStatus, [-1]);
  await e.media('b36-release');
});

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

function menuExperiment(top) {
  const registrations = new Set();
  const closers = [];
  const chrome = {
    registerWindowActor(name, options) {
      if (registrations.has(name)) {
        throw new DOMException(`ChromeUtils.registerWindowActor: '${name}' actor is already registered.`, 'NotSupportedError');
      }
      assert.equal(options.child.esModuleURI, 'resource://android/assets/lemma-owner-menu/menu_child.mjs');
      registrations.add(name);
    },
    unregisterWindowActor(name) { assert.ok(registrations.delete(name)); },
  };
  const module = readFileSync(new URL('menu-registration.sys.mjs', menuAssets), 'utf8');
  const shared = vm.runInNewContext(module.replace(/^export /gm, '') + '\n({ ACTOR, ensureActor })', { ChromeUtils: chrome });
  chrome.importESModule = uri => {
    assert.equal(uri, 'resource://android/assets/lemma-owner-menu/menu-registration.sys.mjs');
    return shared;
  };
  const newExtension = () => ({ id: 'owner-menu@lemma.invalid', callOnClose: closer => closers.push(closer),
    tabManager: { get: id => { assert.equal(id, 7); return { browser: { browsingContext: top } }; } },
  });
  const extension = newExtension();
  const script = readFileSync(new URL('menu_api.js', menuAssets), 'utf8');
  return { registrations, closers, extension, newExtension, api(owner = extension) {
    const env = { ExtensionAPI: class {}, ChromeUtils: chrome };
    vm.runInNewContext(script, env);
    return new env.lemmaOwnerMenu(owner).getAPI({ extension: owner }).lemmaOwnerMenu;
  } };
}

test('an owner request can bind a paused player before registration and share its lifetime with later API callers', async () => {
  const doc = startBridge(mediaBridge, { media: true });
  delete doc.sandbox.lemmaOwnerMediaCommand;
  const e = engine('video', {}, true, doc.sandbox);
  const host = menuExperiment({ currentWindowGlobal: { getActor(name) {
    assert.ok(host.registrations.has(name));
    return { sendQuery: (name, data) => e.actor.receiveMessage({ name, data }) };
  } } });
  const freshApi = host.api();
  doc.sandbox.browser.runtime.sendMessage = () => freshApi.bindMedia(7, 0);
  const [port] = doc.ports;
  await port.receive({ operation: 'b36-release' });
  assert.equal(host.registrations.size, 0);
  await port.receive({ operation: 'b36-list', request: 1 });
  await new Promise(resolve => setImmediate(resolve));
  const reply = JSON.parse(port.messages.at(-1));
  assert.equal(reply.ok, true);
  assert.deepEqual(reply.media.map(media => media.source), [e.node.currentSrc]);
  assert.equal(reply.media[0].playing, false);

  const secondApi = host.api();
  secondApi.initialize();
  assert.equal(await secondApi.bindMedia(7, 0), true);
  e.document.nodePrincipal.originAttributes.privateBrowsingId = 1;
  assert.equal(await secondApi.bindMedia(7, 0), false);
  assert.equal(host.closers.length, 1);
  host.closers[0].close();
  assert.equal(host.registrations.size, 0);
  secondApi.initialize();
  host.closers[0].close();
  assert.equal(host.registrations.size, 1);
  host.closers[1].close();
});

test('overlapping extension installs can close in either order while the other can still bind', async () => {
  for (const reverse of [false, true]) {
    const e = engine();
    const host = menuExperiment({ currentWindowGlobal: { getActor(name) {
      assert.ok(host.registrations.has(name));
      return { sendQuery: (name, data) => e.actor.receiveMessage({ name, data }) };
    } } });
    const first = host.api();
    const second = host.api(host.newExtension());
    first.initialize();
    assert.equal(await second.bindMedia(7, 0), true);
    const [closing, remaining] = reverse ? [...host.closers].reverse() : host.closers;
    closing.close();
    closing.close();
    assert.equal(await (reverse ? first : second).bindMedia(7, 0), true);
    assert.equal(host.closers.length, 2);
    remaining.close();
    assert.equal(host.registrations.size, 0);
  }
});

test('using an already registered actor leaves its existing owner responsible for cleanup', async () => {
  const e = engine();
  const host = menuExperiment({ currentWindowGlobal: { getActor(name) {
    assert.ok(host.registrations.has(name));
    return { sendQuery: (name, data) => e.actor.receiveMessage({ name, data }) };
  } } });
  host.registrations.add('LemmaOwnerMenu');
  const caller = host.api();
  caller.initialize();
  assert.equal(await caller.bindMedia(7, 0), true);
  assert.equal(host.closers.length, 0);
  host.registrations.clear();
  assert.equal(await caller.bindMedia(7, 0), true);
  assert.equal(host.closers.length, 1);
  host.closers[0].close();
  assert.equal(host.registrations.size, 0);
});

test('only the reporting media frame and its own top document participate', async () => {
  for (const topAlreadyParsed of [false, true]) {
    const top = startBridge('');
    const child = startBridge('', { media: true, frame: true });
    function geckoWindow(doc) {
      const { actor } = engine('video', {}, true, doc.sandbox);
      actor.contentWindow.top = doc === top ? actor.contentWindow : {};
      return { getActor: () => ({
        sendQuery: (name, data) => actor.receiveMessage({ name, data }),
        sendAsyncMessage: (name, data) => actor.receiveMessage({ name, data }),
      }) };
    }
    const frame = { id: 31, currentWindowGlobal: geckoWindow(child) };
    const tab = { currentWindowGlobal: geckoWindow(top), getAllBrowsingContextsInSubtree: () => [tab, frame] };
    const experiment = menuExperiment(tab);
    const lemmaOwnerMenu = experiment.api();
    let handle;
    let connect;
    const runtime = {
      id: experiment.extension.id,
      onMessage: { addListener(listener) { handle = listener; } },
      onConnect: { addListener(listener) { connect = listener; } },
    };
    vm.runInNewContext(readFileSync(new URL('menu_background.js', menuAssets), 'utf8'), {
      browser: { lemmaOwnerMenu, runtime },
    });
    assert.equal(typeof connect, 'function');
    const sender = { id: runtime.id, tab: { id: 7 }, frameId: 31 };
    const message = { type: 'lemma-bind-owner-media' };
    assert.equal(await handle(message, { ...sender, frameId: 32 }), false);
    assert.equal(await handle(message, { ...sender, id: 'another-extension' }), undefined);
    assert.equal(top.sandbox.lemmaOwnerMediaRootNeeded, undefined);
    if (topAlreadyParsed) top.run(mediaBridge);
    assert.equal(top.ports.length, 0);
    child.sandbox.browser.runtime.sendMessage = value => handle(value, sender);
    child.run(mediaBridge);
    if (!topAlreadyParsed) top.run(mediaBridge);
    assert.deepEqual([child, top].map(doc => JSON.parse(doc.ports[0].messages[0]).present), [true, false]);
    assert.ok(top.sandbox.lemmaOwnerMediaRootNeeded);
  }
});

test('release during page loading never starts or revives an owner request', async () => {
  const doc = startBridge(mediaBridge, { media: true });
  delete doc.sandbox.lemmaOwnerMediaCommand;
  const port = doc.ports[0];
  await port.receive({ operation: 'b36-release' });
  assert.deepEqual(doc.bindings, []);
  let finishBind;
  doc.sandbox.browser.runtime.sendMessage = () => new Promise(resolve => { finishBind = resolve; });
  const pending = port.receive({ operation: 'b36-resume', request: 1 });
  await port.receive({ operation: 'b36-release' });
  doc.sandbox.lemmaOwnerMediaCommand = command => doc.commands.push(JSON.parse(command).operation);
  finishBind(true);
  await pending;
  assert.deepEqual(doc.commands, []);
});

test('a missing content sandbox declines an owner media request', () => {
  const e = engine('video', {}, false);
  assert.equal(e.actor.receiveMessage({ name: 'BindMedia', data: 'owner-menu@lemma.invalid' }), false);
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

async function captionPlayer() {
  const e = engine();
  const cue = (startTime, textContent) => ({startTime, getCueAsHTML: () => ({textContent})});
  const other = {...e.node, currentTime: 31, id: 'other'};
  const track = {
    parentElement: e.node, isConnected: true, kind: 'captions', label: 'English', srclang: 'en',
    readyState: 2, src: 'https://fixture.invalid/captions.vtt',
    track: {mode: 'disabled', cues: [cue(0.25, 'First sentence'), cue(2, 'Second sentence')]},
  };
  e.node.querySelectorAll = selector => selector === 'track[src]' ? [track] : [];
  e.document.querySelectorAll = selector => selector === '*' ? [other, e.node] : [];
  const [list] = await e.media('b36-list');
  assert.equal(list.media.length, 2);
  assert.equal(list.media[0].captions.length, 0);
  const entry = list.media[1];
  const target = {id: entry.id, source: entry.source, index: 0};
  const [display] = await e.media('b36-captions', {...target, findMoment: true});
  assert.equal(display.ok, true);
  assert.equal(track.track.mode, 'disabled');
  assert.equal(display.duration, 60);
  assert.deepEqual(Array.from(display.cues, item => item.t), [0.25, 2]);
  const seek = async (seconds, overrides = {}) => {
    const [answer] = await e.media('b36-caption-seek', {...target, review: display.review, seconds, ...overrides});
    return answer.ok;
  };
  return {...e, other, target, seek, track};
}

test('a caption tap seeks the chosen player once, without playing or touching the other video', async () => {
  const e = await captionPlayer();
  assert.equal(e.node.currentTime, 12);
  assert.equal(await e.seek(2, {review: 'unrelated'}), false);
  assert.equal(await e.seek(2, {source: 'https://fixture.invalid/other.mp4'}), false);
  assert.equal(await e.seek(3), false);
  assert.equal(await e.seek(-1), false);
  assert.equal(e.node.currentTime, 12);
  assert.equal(await e.seek(0.25), true);
  assert.equal(await e.seek(2), false);
  assert.equal(e.node.currentTime, 0.25);
  assert.equal(e.other.currentTime, 31);
  assert.equal(e.node.paused, true);
  assert.deepEqual(e.calls, []);
});

test('a caption time cannot outlive its document, track, owner selection or seekable range', async () => {
  for (const change of [
    e => { e.track.src = 'https://fixture.invalid/other.vtt'; },
    e => { e.track.parentElement = e.other; },
    e => { e.node.currentSrc = 'https://fixture.invalid/other.mp4'; },
    e => { e.node.seekable = {length: 2, start: i => i ? 4 : 0, end: i => i ? 10 : 1}; },
    e => { e.node.duration = 1; },
    e => { e.document.URL = 'https://fixture.invalid/moved'; },
    e => { e.document.nodePrincipal.originAttributes.privateBrowsingId = 1; },
    e => e.media('b36-list'),
    e => e.media('b36-release'),
    e => e.media('b36-captions', e.target),
  ]) {
    const e = await captionPlayer();
    await change(e);
    assert.equal(await e.seek(2), false);
    assert.equal(e.node.currentTime, 12);
    assert.equal(e.other.currentTime, 31);
  }
});

test('only the internal Personal media channel carries an owner caption selection', async () => {
  const site = startBridge(mediaBridge, {media: true});
  const port = site.ports[0];
  await port.receive({operation: 'b36-caption-seek', request: 1});
  await port.receive({operation: 'b36-unknown', request: 2});
  assert.deepEqual(site.commands, ['b36-caption-seek']);
  assert.equal(startBridge(mediaBridge, {media: true, privateMode: true}).ports.length, 0);
});

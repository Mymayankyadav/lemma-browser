// SPDX-License-Identifier: MPL-2.0
const { ExtensionProcessScript } = ChromeUtils.importESModule('resource://gre/modules/ExtensionProcessScript.sys.mjs');
const { NetUtil } = ChromeUtils.importESModule('resource://gre/modules/NetUtil.sys.mjs');
const { setTimeout, clearTimeout } = ChromeUtils.importESModule('resource://gre/modules/Timer.sys.mjs');
const EXTENSION = 'owner-menu@lemma.invalid';
const LIMIT = 32 * 1024 * 1024;
ChromeUtils.importGlobalProperties(['btoa']);

function web(value) {
  try {
    const uri = Services.io.newURI(value);
    return ['http', 'https'].includes(uri.scheme) && !uri.userPass && value.length <= 8192;
  } catch { return false; }
}

function stream(value) {
  return /^(?:blob|mediasource|rtsp|rtmp):/i.test(value) ||
    /\.(?:m3u8?|mpd|m4s|cmfa|cmfv|ts|ism|isml)(?:[?#]|$)/i.test(value);
}

function describe(node) {
  const media = ['audio', 'video'].includes(node.localName);
  const source = media || node.localName === 'img' ? node.currentSrc || node.src || '' : '';
  const link = node.closest?.('a[href],area[href]')?.href || '';
  const encrypted = media && node.isEncrypted;
  // isEncrypted is Gecko's ChromeOnly decoder state, set before HAVE_METADATA (Firefox 145).
  // No inference from the extension, a MIME label, a page flag, or an anonymous network response.
  const kind = encrypted === true ? 'PROTECTED' : media && (node.srcObject || stream(source)) ? 'STREAM' :
    media && node.readyState >= 1 && encrypted === false && web(source) &&
      Number.isFinite(node.duration) && node.duration > 0 ? 'DIRECT_FILE' : 'UNKNOWN';
  return {
    type: media ? node.localName : node.localName === 'img' ? 'image' : 'link', source, link,
    kind, position: media && Number.isFinite(node.currentTime) ? node.currentTime : null,
    playing: media && !node.paused && !node.ended,
    seekable: media && Number.isFinite(node.duration) && node.duration > 0 && node.seekable.length > 0,
    duration: media && Number.isFinite(node.duration) ? node.duration : null,
  };
}

export class LemmaOwnerMenuChild extends JSWindowActorChild {
  handleEvent(event) {
    if (event.type === 'pagehide') { this.release(); return; }
    if (event.type !== 'contextmenu' || !event.isTrusted) return;
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION);
    if (!extension) return;
    const document = this.contentWindow.document;
    const sandbox = Cu.waiveXrays(extension.getContext(this.contentWindow).sandbox);
    if (typeof sandbox.lemmaOwnerMenuPost !== 'function') return;
    let node = event.composedTarget || event.target;
    while (node && !['img', 'audio', 'video', 'a', 'area'].includes(node.localName)) node = node.parentElement;
    if (!node || node.ownerDocument !== document) return;
    this.cancelResource();
    this.unobserve?.();
    const initial = describe(node);
    const target = this.target = { node, document, initial, token: Services.uuid.generateUUID().toString(),
      screenX: Math.round(event.screenX), screenY: Math.round(event.screenY) };
    const state = () => this.state(target);
    Cu.exportFunction((json, callback) => {
      let command;
      try { command = JSON.parse(json); } catch { return; }
      const reply = value => callback(JSON.stringify({ type: 'reply', request: command.request, ...value }));
      Promise.resolve().then(() => this.command(command, reply)).catch(() => reply({ ok: false }));
    }, sandbox, { defineAs: 'lemmaOwnerMenuCommand' });
    const post = () => {
      const data = state();
      sandbox.lemmaOwnerMenuPost(JSON.stringify({ ...data, targetType: data?.type, type: 'context', token: target.token,
        screenX: target.screenX, screenY: target.screenY, live: Boolean(data) }));
    };
    if (['audio', 'video'].includes(initial.type)) {
      const events = ['timeupdate', 'play', 'pause', 'durationchange', 'loadedmetadata', 'encrypted', 'emptied'];
      for (const type of events) node.addEventListener(type, post);
      this.unobserve = () => { for (const type of events) node.removeEventListener(type, post); };
    }
    post();
  }

  state(target = this.target) {
    if (!target || this.target !== target || this.contentWindow.document !== target.document ||
        !target.node.isConnected || target.node.ownerDocument !== target.document) return null;
    const data = describe(target.node);
    if (data.source !== target.initial.source || data.link !== target.initial.link || data.type !== target.initial.type) return null;
    return { ...data, token: target.token, loop: this.loops?.has(target.node) === true };
  }

  async command(command, reply) {
    if (command.operation === 'release') { this.release(); return; }
    if (command.operation === 'resource-cancel') { this.cancelResource(); return; }
    if (command.operation === 'resource-ack') {
      const resource = this.resource;
      if (resource && resource.request === command.request && resource.waiting) {
        resource.waiting = false;
        resource.channel.resume();
      }
      return;
    }
    const state = this.state();
    if (!state || command.token !== state.token || !Number.isSafeInteger(command.request)) {
      reply({ ok: false }); return;
    }
    const { node } = this.target;
    if (command.operation === 'inspect') { reply({ ok: true, state }); return; }
    if (command.operation === 'resource') { this.fetchResource(command, reply); return; }
    if (!['audio', 'video'].includes(state.type)) { reply({ ok: false }); return; }
    switch (command.operation) {
      case 'play': if (node.paused) await node.play(); else node.pause(); break;
      case 'seek':
        if (!state.seekable || ![-10, 10].includes(command.delta)) { reply({ ok: false }); return; }
        node.currentTime = Math.max(0, Math.min(node.duration, node.currentTime + command.delta));
        break;
      case 'loop': {
        if (!state.seekable) { reply({ ok: false }); return; }
        this.loops ??= new Map();
        if (this.loops.has(node)) {
          node.removeEventListener('ended', this.loops.get(node));
          this.loops.delete(node);
        } else {
          const source = state.source;
          const repeat = () => {
            if (!node.isConnected || (node.currentSrc || node.src || '') !== source) return;
            node.currentTime = 0;
            node.play().catch(() => {});
          };
          this.loops.set(node, repeat);
          node.addEventListener('ended', repeat);
        }
        break;
      }
      case 'fullscreen':
        if (state.type !== 'video') { reply({ ok: false }); return; }
        // A native owner command in this system actor needs no page-script user-activation grant.
        await node.requestFullscreen();
        if (!this.state() || node.ownerDocument.fullscreenElement !== node) { reply({ ok: false }); return; }
        reply({ ok: true, fullscreen: true, state: this.state() });
        return;
      default: reply({ ok: false }); return;
    }
    reply({ ok: true, state: this.state() });
  }

  fetchResource(command, reply) {
    this.cancelResource();
    const target = this.target;
    const state = this.state(target);
    const url = command.image === true && state?.type === 'image' ? state.source :
      command.image === false && state?.type === 'link' ? state.link : null;
    if (!url || !web(url) || stream(url)) { reply({ ok: false }); return; }
    const privateMode = target.document.nodePrincipal.originAttributes.privateBrowsingId !== 0;
    if (privateMode && !url.startsWith('https:')) { reply({ ok: false }); return; }
    // loadingNode preserves the tab principal, contextId, partitioned cookies, cookie policy and private jar.
    // Cookies/authorization are never read into JavaScript or sent to Android.
    const channel = NetUtil.newChannel({ uri: url, loadingNode: target.document,
      securityFlags: Ci.nsILoadInfo.SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL | Ci.nsILoadInfo.SEC_COOKIES_INCLUDE,
      contentPolicyType: Ci.nsIContentPolicy.TYPE_SAVEAS_DOWNLOAD });
    const resource = this.resource = { channel, request: command.request, waiting: false, size: 0 };
    const emit = data => reply({ resource: true, ...data });
    const valid = () => this.resource === resource && this.state(target);
    let redirects = 0;
    channel.notificationCallbacks = {
      QueryInterface: ChromeUtils.generateQI(['nsIInterfaceRequestor', 'nsIChannelEventSink']),
      getInterface(iid) { return this.QueryInterface(iid); },
      asyncOnChannelRedirect: (_old, next, _flags, callback) => {
        const allowed = valid() && ++redirects <= 6 && web(next.URI.spec) &&
          (!privateMode || next.URI.scheme === 'https');
        if (allowed) resource.channel = next;
        callback.onRedirectVerifyCallback(allowed ? Cr.NS_OK : Cr.NS_ERROR_ABORT);
      },
    };
    resource.timer = setTimeout(() => this.cancelResource(), 30_000);
    channel.asyncOpen({
      QueryInterface: ChromeUtils.generateQI(['nsIStreamListener', 'nsIRequestObserver']),
      onStartRequest: request => {
        try {
          const http = request.QueryInterface(Ci.nsIHttpChannel);
          if (!valid() || !http.requestSucceeded || stream(http.URI.spec)) throw new Error('Unavailable');
          const header = name => { try { return http.getResponseHeader(name).slice(0, 8192); } catch { return ''; } };
          if (http.contentLength > LIMIT) throw new Error('Too large');
          emit({ phase: 'start', url: http.URI.spec, mime: http.contentType,
            disposition: header('Content-Disposition') });
        } catch { resource.channel.cancel(Cr.NS_ERROR_ABORT); }
      },
      onDataAvailable: (_request, input, _offset, count) => {
        if (!valid() || count > 256 * 1024 || resource.size + count > LIMIT) {
          resource.channel.cancel(Cr.NS_ERROR_ABORT); return;
        }
        resource.size += count;
        const bytes = NetUtil.readInputStreamToString(input, count);
        resource.channel.suspend();
        resource.waiting = true;
        emit({ phase: 'chunk', data: btoa(bytes) });
      },
      onStopRequest: (_request, status) => {
        clearTimeout(resource.timer);
        if (this.resource !== resource) return;
        const ok = Components.isSuccessCode(status) && Boolean(valid());
        this.resource = null;
        emit({ phase: 'end', ok });
      },
    });
  }

  cancelResource() {
    const resource = this.resource;
    if (!resource) return;
    this.resource = null;
    clearTimeout(resource.timer);
    if (resource.waiting) { resource.waiting = false; resource.channel.resume(); }
    resource.channel.cancel(Cr.NS_ERROR_ABORT);
  }

  release() {
    this.cancelResource();
    this.unobserve?.();
    this.unobserve = null;
    this.target = null;
    for (const [node, repeat] of this.loops ?? []) node.removeEventListener('ended', repeat);
    this.loops?.clear();
  }

  didDestroy() { this.release(); }
}

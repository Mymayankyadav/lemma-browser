// SPDX-License-Identifier: MPL-2.0
const { ExtensionProcessScript } = ChromeUtils.importESModule('resource://gre/modules/ExtensionProcessScript.sys.mjs');
const { NetUtil } = ChromeUtils.importESModule('resource://gre/modules/NetUtil.sys.mjs');
const { setTimeout, clearTimeout } = ChromeUtils.importESModule('resource://gre/modules/Timer.sys.mjs');
const EXTENSION = 'owner-menu@lemma.invalid';
const LIMIT = 32 * 1024 * 1024;
const IMAGE_TOUCH_EVENTS = ['touchstart', 'touchmove', 'touchend', 'touchcancel'];
const IMAGE_TOUCH_SLOP = 8; // CSS pixels, measured from the start of the press.
const DIRECT_CONTAINERS = new Set(['audio/wave', 'audio/x-wav', 'audio/wav', 'audio/x-pn-wav',
  'audio/mp4', 'audio/x-m4a', 'video/mp4', 'video/quicktime', 'video/x-m4v', 'audio/mpeg',
  'audio/ogg', 'video/ogg', 'application/ogg', 'audio/webm', 'video/webm', 'audio/flac', 'audio/x-flac']);
const STREAM_CONTAINERS = new Set(['application/vnd.apple.mpegurl', 'application/x-mpegurl',
  'audio/x-mpegurl', 'audio/mpegurl', 'application/dash+xml', 'application/vnd.ms-sstr+xml']);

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

// Only globally routed literal addresses count as public reachability evidence. Canonical keys also
// let the actual connection peer be compared to Gecko's DNS answers, excluding a different proxy.
function publicAddressKey(value) {
  if (typeof value !== 'string') return null;
  if (/^\d+(?:\.\d+){3}$/.test(value)) {
    const parts = value.split('.').map(Number);
    if (parts.some(x => x > 255)) return null;
    const [a, b, c] = parts;
    if (a === 0 || a === 10 || a === 127 || a >= 224 || a === 100 && b >= 64 && b <= 127 ||
        a === 169 && b === 254 || a === 172 && b >= 16 && b <= 31 ||
        a === 192 && (b === 168 || b === 0 && (c === 0 || c === 2) || b === 88 && c === 99) ||
        a === 198 && (b === 18 || b === 19 || b === 51 && c === 100) || a === 203 && b === 0 && c === 113) return null;
    return parts.join('.');
  }
  if (!/^[0-9a-f:]+$/i.test(value) || !value.includes(':')) return null;
  const halves = value.toLowerCase().split('::');
  if (halves.length > 2) return null;
  const left = halves[0] ? halves[0].split(':') : [];
  const right = halves[1] ? halves[1].split(':') : [];
  const omitted = 8 - left.length - right.length;
  if (halves.length === 1 && omitted !== 0 || halves.length === 2 && omitted < 1) return null;
  const words = [...left, ...Array(halves.length === 2 ? omitted : 0).fill('0'), ...right];
  if (words.some(word => !/^[0-9a-f]{1,4}$/.test(word))) return null;
  const parts = words.map(word => Number.parseInt(word, 16));
  if (parts[0] < 0x2000 || parts[0] > 0x3fff || parts[0] === 0x2002 ||
      parts[0] === 0x2001 && (parts[1] <= 0x1ff || parts[1] === 0xdb8)) return null;
  return parts.map(word => word.toString(16)).join(':');
}

function describe(node, container = '') {
  const media = ['audio', 'video'].includes(node.localName);
  const source = media || node.localName === 'img' ? node.currentSrc || node.src || '' : '';
  const anchor = node.closest?.('a[href],area[href]');
  const link = anchor?.href || '';
  const encrypted = media && node.isEncrypted;
  // isEncrypted is Gecko's ChromeOnly decoder state, set before HAVE_METADATA (Firefox 145).
  // No inference from the extension, a MIME label, a page flag, or an anonymous network response.
  const kind = encrypted === true ? 'PROTECTED' : media &&
    (node.srcObject || node.mozMediaSourceObject || stream(source) || STREAM_CONTAINERS.has(container)) ? 'STREAM' :
    media && node.readyState >= 1 && encrypted === false && web(source) &&
      Number.isFinite(node.duration) && node.duration > 0 && DIRECT_CONTAINERS.has(container) ? 'DIRECT_FILE' : 'UNKNOWN';
  return {
    type: media ? node.localName : node.localName === 'img' ? 'image' : 'link', source, link,
    linkText: anchor?.textContent?.slice(0, 65_536) || '',
    kind, position: media && Number.isFinite(node.currentTime) ? node.currentTime : null,
    playing: media && !node.paused && !node.ended,
    seekable: media && Number.isFinite(node.duration) && node.duration > 0 && node.seekable.length > 0,
    duration: media && Number.isFinite(node.duration) ? node.duration : null,
  };
}

function imagePageMap(node, document) {
  const view = document.defaultView;
  const excluded = 'script, style, template, noscript, form, input, textarea, select, button, ' +
    '[hidden], [inert], [aria-hidden=true], [contenteditable]';
  function visible(element) {
    for (; element; element = element.parentElement) {
      if (element.matches(excluded)) return false;
      const style = view.getComputedStyle(element);
      if (style.visibility !== 'visible' || style.display === 'none' || Number(style.opacity) === 0) return false;
    }
    return true;
  }
  function contents(element) {
    if (!element) return '';
    const walker = document.createTreeWalker(element, 4);
    const parts = [];
    let remaining = 480;
    for (let count = 0; count < 256 && remaining > 0; count++) {
      const part = walker.nextNode();
      if (!part) break;
      if (!visible(part.parentElement)) continue;
      const value = part.data.slice(0, 960).replace(/\s+/g, ' ').trim().slice(0, remaining);
      if (value) { parts.push(value); remaining -= value.length + 1; }
    }
    return parts.join(' ');
  }
  const meta = selector => (document.querySelector(selector)?.getAttribute('content') || '').slice(0, 480);
  const figure = node.closest('figure');
  const paragraph = node.closest('p') || (figure?.nextElementSibling?.localName === 'p' ? figure.nextElementSibling : null);
  const openGraph = Object.fromEntries(['og:title', 'og:description', 'og:site_name', 'og:type']
    .flatMap(name => { const value = meta(`meta[property="${name}"]`); return value ? [[name, value]] : []; }));
  const reviewRoot = node.closest('main, article, [role=main]') || document.body;
  const review = Array.from(reviewRoot?.querySelectorAll('h1, h2, h3, button, [role=button], iframe') || [])
    .slice(0, 64).filter(element => visible(element.parentElement) &&
      !element.matches('[hidden], [aria-hidden=true]') && view.getComputedStyle(element).display !== 'none')
    .map(element => ({
      role: /^h[1-3]$/.test(element.localName) ? 'heading' : element.localName === 'iframe' ? 'frame' : 'button',
      name: (element.getAttribute('aria-label') || (element.localName === 'iframe' ? element.title : element.innerText) || '')
        .slice(0, 120),
    }));
  return {
    page: document.documentURI.slice(0, 2048),
    title: document.title.slice(0, 480), alt: (node.alt || '').slice(0, 480),
    caption: contents(figure?.querySelector('figcaption')), figure: contents(figure), paragraph: contents(paragraph),
    author: meta('meta[name=author], meta[property="article:author"]'),
    date: meta('meta[property="article:published_time"], meta[itemprop=datePublished]'),
    openGraph, review,
  };
}

export class LemmaOwnerMenuChild extends JSWindowActorChild {
  handleEvent(event) {
    if (event.type === 'pagehide') { this.release(); return; }
    if (!event.isTrusted) return;
    if (event.type !== 'contextmenu') { this.recoverRepeatedImagePress(event); return; }
    this.imageTouch = null;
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
    this.elements ??= new WeakMap();
    if (!this.elements.has(node)) this.elements.set(node, Services.uuid.generateUUID().toString());
    const target = this.target = { node, document, initial, token: Services.uuid.generateUUID().toString(),
      elementId: this.elements.get(node),
      screenX: Math.round(event.screenX), screenY: Math.round(event.screenY) };
    this.observeImageTouches(initial.type === 'image');
    const state = () => this.state(target);
    Cu.exportFunction((json, callback) => {
      let command;
      try { command = JSON.parse(json); } catch { return; }
      const reply = value => callback(JSON.stringify({ type: 'reply', request: command.request, ...value }));
      Promise.resolve().then(() => this.command(command, reply)).catch(() => reply({ ok: false }));
    }, sandbox, { defineAs: 'lemmaOwnerMenuCommand' });
    const post = () => {
      if (this.target !== target) return;
      const data = state();
      try {
        sandbox.lemmaOwnerMenuPost(JSON.stringify({ ...data, targetType: data?.type, type: 'context', token: target.token,
          screenX: target.screenX, screenY: target.screenY, live: Boolean(data) }));
      } catch { /* The originating document or native view was closed. */ }
    };
    if (['audio', 'video'].includes(initial.type)) {
      const events = ['timeupdate', 'play', 'pause', 'durationchange', 'loadedmetadata', 'encrypted', 'emptied', 'loadstart'];
      const update = event => {
        if (event.type === 'emptied' || event.type === 'loadstart') target.invalid = true;
        if (target.classified) post();
      };
      for (const type of events) node.addEventListener(type, update);
      this.unobserve = () => { for (const type of events) node.removeEventListener(type, update); };
    }
    return this.prove(target).then(post);
  }

  observeImageTouches(enabled) {
    if (enabled === Boolean(this.imageTouchWindow)) return;
    const options = { capture: true, mozSystemGroup: true, passive: true };
    if (enabled) {
      this.imageTouchWindow = this.contentWindow;
      for (const type of IMAGE_TOUCH_EVENTS) this.imageTouchWindow.addEventListener(type, this, options);
    } else {
      for (const type of IMAGE_TOUCH_EVENTS) this.imageTouchWindow.removeEventListener(type, this, options);
      this.imageTouchWindow = null;
    }
  }

  recoverRepeatedImagePress(event) {
    const target = this.target;
    const point = event.changedTouches?.length === 1 ? event.changedTouches[0] : null;
    if (event.type === 'touchstart') {
      this.imageTouch = null;
      if (point && !event.defaultPrevented && event.touches.length === 1 &&
          target?.initial.type === 'image' && point.target === target.node && this.state(target)) {
        this.imageTouch = { target, id: point.identifier, x: point.clientX, y: point.clientY, start: event.timeStamp };
      }
      return;
    }
    const touch = this.imageTouch;
    if (!touch) return;
    if (event.type === 'touchcancel' || event.defaultPrevented || !point || point.identifier !== touch.id ||
        Math.hypot(point.clientX - touch.x, point.clientY - touch.y) > IMAGE_TOUCH_SLOP) {
      this.imageTouch = null;
      return;
    }
    if (event.type !== 'touchend') return;
    this.imageTouch = null;
    const delay = Services.prefs.getIntPref('ui.click_hold_context_menus.delay', 500);
    if (event.touches.length !== 0 || event.timeStamp - touch.start < delay || !this.state(touch.target) ||
        !target.document.hasFocus() || target.document.elementFromPoint(point.clientX, point.clientY) !== target.node) return;
    // Gecko 145 can drop the first image press's APZ release after a scroll-controller change.
    // If the next hold completed without a context event, ask Gecko to hit-test it once. A normal
    // contextmenu or its touchcancel already cleared this candidate. Only Gecko's delegate opens UI.
    const win = this.contentWindow;
    try {
      win.synthesizeMouseEvent('contextmenu', point.clientX, point.clientY,
        { identifier: touch.id, button: 0, buttons: 1, inputSource: win.MouseEvent.MOZ_SOURCE_TOUCH },
        { toWindow: true, isDOMEventSynthesized: false });
    } catch { /* The compositor window can close before dispatch. */ }
  }

  state(target = this.target) {
    if (!target || target.invalid || this.target !== target || this.contentWindow.document !== target.document ||
        !target.node.isConnected || target.node.ownerDocument !== target.document) return null;
    const data = describe(target.node, target.container);
    if (data.source !== target.initial.source || data.link !== target.initial.link || data.type !== target.initial.type) return null;
    return { ...data, token: target.token, elementId: target.elementId, loop: this.loops?.has(target.node) === true };
  }

  async prove(target) {
    target.container = '';
    target.classified = false;
    let timer;
    try {
      const state = this.state(target);
      if (!state || !['audio', 'video'].includes(state.type) || state.kind === 'PROTECTED' || state.kind === 'STREAM') return;
      // The actual decoder type selects Gecko's HLS decoder even for extensionless or misleading URLs.
      // The large debug dictionary stays in the system actor; only this allowlisted classification leaves it.
      const info = await Promise.race([
        target.node.mozRequestDebugInfo(),
        new Promise(resolve => { timer = setTimeout(() => resolve(null), 900); }),
      ]);
      if (this.state(target)) target.container = typeof info?.decoder?.containerType === 'string'
        ? info.decoder.containerType.toLowerCase() : '';
    } catch { /* Missing/failed native decoder evidence remains UNKNOWN. */ }
    finally { clearTimeout(timer); target.classified = true; }
  }

  async command(command, reply) {
    if (command.operation === 'release') { this.release(); return; }
    if (command.operation === 'resource-cancel') {
      if (this.resource?.request === command.request) this.cancelResource();
      return;
    }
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
    if (typeof command.operation === 'string' && command.operation.startsWith('provenance-')) {
      const { document } = this.target;
      if (state.type !== 'image' || document.nodePrincipal.originAttributes.privateBrowsingId !== 0) {
        reply({ ok: false }); return;
      }
      switch (command.operation) {
        case 'provenance-context':
          reply({ ok: true, image: state.source.slice(0, 2048), map: imagePageMap(node, document) });
          return;
        case 'provenance-image-proof':
          await this.probePublicImage(command, reply);
          return;
        case 'provenance-pixels':
          this.rasterImage(command, reply);
          return;
        default: reply({ ok: false }); return;
      }
    }
    if (command.operation === 'inspect') {
      await this.prove(this.target);
      const current = this.state();
      reply({ ok: Boolean(current), state: current });
      return;
    }
    if (command.operation === 'resource') { this.fetchResource(command, reply); return; }
    if (command.operation === 'raster') { this.rasterImage(command, reply); return; }
    if (command.operation === 'public-image') { await this.probePublicImage(command, reply); return; }
    if (!['audio', 'video'].includes(state.type)) { reply({ ok: false }); return; }
    switch (command.operation) {
      case 'play': {
        if (!node.paused) { node.pause(); break; }
        // Like Gecko's context menu, carry the owner's input through the synchronous play call.
        const input = this.contentWindow.windowUtils.setHandlingUserInput(true);
        let playback;
        try { playback = node.play(); } finally { input.destruct(); }
        await playback;
        break;
      }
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
        // A native owner command in this system actor needs no page-script user-activation grant.
        await node.requestFullscreen();
        if (!this.state() || node.ownerDocument.fullscreenElement !== node) { reply({ ok: false }); return; }
        reply({ ok: true, fullscreen: true, state: this.state() });
        return;
      default: reply({ ok: false }); return;
    }
    reply({ ok: true, state: this.state() });
  }

  async probePublicImage(command, reply) {
    this.cancelResource();
    const target = this.target;
    const state = this.state(target);
    const uri = state?.type === 'image' && web(state.source) ? Services.io.newURI(state.source) : null;
    if (!uri || uri.scheme !== 'https' || uri.query || uri.ref || ![-1, 443].includes(uri.port)) {
      reply({ ok: false }); return;
    }
    let dns;
    const resource = this.resource = { request: command.request, reply, waiting: false,
      channel: { cancel: status => dns?.cancel(status) } };
    resource.timer = setTimeout(() => this.cancelResource(), 10_000);
    const valid = () => this.resource === resource && this.state(target);
    const finish = allowed => {
      if (this.resource !== resource) return;
      this.resource = null;
      clearTimeout(resource.timer);
      resource.channel.cancel(Cr.NS_ERROR_ABORT);
      reply({ ok: allowed, publicImage: allowed });
    };
    try {
      const addresses = await new Promise(resolve => {
        dns = Services.dns.asyncResolve(uri.asciiHost, Ci.nsIDNSService.RESOLVE_TYPE_DEFAULT,
          Ci.nsIDNSService.RESOLVE_DEFAULT_FLAGS, null, {
            onLookupComplete(_request, record, status) {
              const keys = [];
              try {
                if (!Components.isSuccessCode(status)) throw new Error('DNS unavailable');
                const answers = record.QueryInterface(Ci.nsIDNSAddrRecord);
                while (answers.hasMore()) keys.push(publicAddressKey(answers.getNextAddrAsString()));
              } catch { keys.push(null); }
              resolve(keys);
            },
          }, Services.tm.mainThread, target.document.nodePrincipal.originAttributes);
      });
      if (!valid()) return;
      if (!addresses.length || addresses.some(key => key === null)) { finish(false); return; }
      const channel = resource.channel = NetUtil.newChannel({ uri: state.source, loadingNode: target.document,
        securityFlags: Ci.nsILoadInfo.SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL | Ci.nsILoadInfo.SEC_COOKIES_OMIT,
        contentPolicyType: Ci.nsIContentPolicy.TYPE_IMAGE });
      channel.loadFlags |= Ci.nsIRequest.LOAD_ANONYMOUS | Ci.nsIRequest.LOAD_BYPASS_CACHE |
        Ci.nsIRequest.INHIBIT_CACHING | Ci.nsIChannel.LOAD_BYPASS_SERVICE_WORKER;
      const http = channel.QueryInterface(Ci.nsIHttpChannel);
      http.redirectionLimit = 0;
      http.QueryInterface(Ci.nsIHttpChannelInternal).blockAuthPrompt = true;
      const loadContext = this.docShell.QueryInterface(Ci.nsILoadContext);
      channel.notificationCallbacks = {
        QueryInterface: ChromeUtils.generateQI(['nsIInterfaceRequestor', 'nsIChannelEventSink']),
        getInterface(iid) { return iid.equals(Ci.nsILoadContext) ? loadContext : this.QueryInterface(iid); },
        asyncOnChannelRedirect: (_old, _next, _flags, callback) => callback.onRedirectVerifyCallback(Cr.NS_ERROR_ABORT),
      };
      channel.asyncOpen({
        QueryInterface: ChromeUtils.generateQI(['nsIStreamListener', 'nsIRequestObserver']),
        onStartRequest: request => {
          try {
            const response = request.QueryInterface(Ci.nsIHttpChannel);
            const peer = response.QueryInterface(Ci.nsIHttpChannelInternal);
            finish(Boolean(valid() && response.requestSucceeded && response.contentType.startsWith('image/') &&
              response.URI.spec === state.source && peer.remotePort === 443 &&
              addresses.includes(publicAddressKey(peer.remoteAddress))));
          } catch { finish(false); }
        },
        onDataAvailable: () => finish(false),
        onStopRequest: () => finish(false),
      });
    } catch { finish(false); }
  }

  rasterImage(command, reply) {
    this.cancelResource();
    const target = this.target;
    const { node, document } = target;
    if (this.state(target)?.type !== 'image' || !node.complete || node.naturalWidth <= 0 || node.naturalHeight <= 0) {
      reply({ ok: false }); return;
    }
    // Firefox's context-menu actor uses this off-DOM canvas path for decoded images, including SVG/AVIF.
    // A system-principal caller can read cross-origin pixels; no page UI or DOM tree is changed.
    const canvas = document.createElement('canvas');
    const provenance = command.operation === 'provenance-pixels';
    const scale = Math.min(1, (provenance ? 1600 : 2048) / Math.max(node.naturalWidth, node.naturalHeight));
    canvas.width = Math.max(1, Math.round(node.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(node.naturalHeight * scale));
    canvas.getContext('2d').drawImage(node, 0, 0, canvas.width, canvas.height);
    let encoded = canvas.toDataURL('image/jpeg', provenance ? 0.86 : 0.92);
    if (provenance && encoded.length > 1_333_355) encoded = canvas.toDataURL('image/jpeg', 0.66);
    if (!this.state(target) || !encoded.startsWith('data:image/jpeg;base64,') ||
        encoded.length > (provenance ? 1_333_355 : 11_184_840)) {
      reply({ ok: false }); return;
    }
    const payload = encoded.slice(encoded.indexOf(',') + 1);
    let offset = 0;
    const resource = this.resource = { request: command.request, waiting: false, reply };
    const emit = data => reply({ resource: true, ...data });
    const next = () => {
      if (this.resource !== resource) return;
      if (!this.state(target)) { this.cancelResource(); return; }
      if (offset >= payload.length) {
        clearTimeout(resource.timer);
        this.resource = null;
        emit({ phase: 'end', ok: true });
        return;
      }
      const data = payload.slice(offset, offset + 65_536);
      offset += data.length;
      resource.waiting = true;
      emit({ phase: 'chunk', data });
    };
    resource.channel = { resume: next, cancel() {} };
    resource.timer = setTimeout(() => this.cancelResource(), 30_000);
    emit({ phase: 'start', url: provenance ? '' : target.initial.source, mime: 'image/jpeg', disposition: '' });
    next();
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
    const resource = this.resource = { channel, request: command.request, waiting: false, size: 0, reply };
    const emit = data => reply({ resource: true, ...data });
    const valid = () => this.resource === resource && this.state(target);
    let redirects = 0;
    const loadContext = this.docShell.QueryInterface(Ci.nsILoadContext);
    channel.notificationCallbacks = {
      QueryInterface: ChromeUtils.generateQI(['nsIInterfaceRequestor', 'nsIChannelEventSink']),
      getInterface(iid) { return iid.equals(Ci.nsILoadContext) ? loadContext : this.QueryInterface(iid); },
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
    // Settle the old native request now. Its eventual deadline must never cancel a later transfer.
    try { resource.reply({ resource: true, phase: 'end', ok: false }); }
    catch { /* The native port can already be closed during pagehide. */ }
  }

  release() {
    this.imageTouch = null;
    this.observeImageTouches(false);
    this.cancelResource();
    this.unobserve?.();
    this.unobserve = null;
    this.target = null;
    for (const [node, repeat] of this.loops ?? []) node.removeEventListener('ended', repeat);
    this.loops?.clear();
  }

  didDestroy() { this.release(); }
}

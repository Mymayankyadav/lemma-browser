// SPDX-License-Identifier: MPL-2.0
const { ExtensionProcessScript } = ChromeUtils.importESModule('resource://gre/modules/ExtensionProcessScript.sys.mjs');
const { NetUtil } = ChromeUtils.importESModule('resource://gre/modules/NetUtil.sys.mjs');
const { setTimeout, clearTimeout } = ChromeUtils.importESModule('resource://gre/modules/Timer.sys.mjs');
const EXTENSION = 'owner-menu@lemma.invalid';
const LIMIT = 32 * 1024 * 1024;
const MEDIA_LIMIT = 1024 * 1024 * 1024;
const IMAGE_TOUCH_EVENTS = ['touchstart', 'touchmove', 'touchend', 'touchcancel'];
const IMAGE_TOUCH_SLOP = 8; // CSS pixels, measured from the start of the press.
const DIRECT_CONTAINERS = new Set(['audio/wave', 'audio/x-wav', 'audio/wav', 'audio/x-pn-wav',
  'audio/mp4', 'audio/x-m4a', 'video/mp4', 'video/quicktime', 'video/x-m4v', 'audio/mpeg',
  'audio/ogg', 'video/ogg', 'application/ogg', 'audio/webm', 'video/webm', 'audio/flac', 'audio/x-flac']);
const STREAM_CONTAINERS = new Set(['application/vnd.apple.mpegurl', 'application/x-mpegurl',
  'audio/x-mpegurl', 'audio/mpegurl', 'application/dash+xml', 'application/vnd.ms-sstr+xml']);
const B36_FILE = /\.(?:mp4|webm|mp3|m4a)$/i;

function mediaFile(value) {
  return web(value) && B36_FILE.test(Services.io.newURI(value).filePath);
}

function mediaSelection(node) {
  return JSON.stringify([node.getAttribute('src'), ...[...node.querySelectorAll('source[src]')].slice(0, 32)
    .map(source => source.getAttribute('src'))]);
}

function pageMedia(document) {
  const matches = [];
  const roots = [document];
  let inspected = 0;
  for (const root of roots) {
    for (const node of root.querySelectorAll('*')) {
      if (node.shadowRoot) roots.push(node.shadowRoot);
      if (['audio', 'video'].includes(node.localName)) matches.push(node);
      if (++inspected >= 12_000 || matches.length === 64) return matches;
    }
  }
  return matches;
}

function momentSource(node) {
  const address = node.currentSrc || node.src || '';
  const embedded = node.ownerDocument.defaultView;
  const identity = /^blob:/i.test(address) ? JSON.stringify([
    node.ownerDocument.URL, embedded.navigator.mediaSession?.metadata?.title ?? '', node.title, node.duration,
  ]) : address.split('#', 1)[0];
  const bytes = new TextEncoder().encode(identity);
  const hash = Cc['@mozilla.org/security/hash;1'].createInstance(Ci.nsICryptoHash);
  hash.init(Ci.nsICryptoHash.SHA256);
  hash.update(bytes, bytes.length);
  return hash.finish(true);
}

function safeMediaDownload(uri, document) {
  return new Promise(resolve => {
    const timer = setTimeout(() => resolve(false), 1_800);
    const done = allowed => { clearTimeout(timer); resolve(allowed); };
    try {
      const principal = Services.scriptSecurityManager.createContentPrincipal(uri, document.nodePrincipal.originAttributes);
      const classifier = Cc['@mozilla.org/url-classifier/dbservice;1'].getService(Ci.nsIURIClassifier);
      if (!classifier.classify(principal, status => done(status === Cr.NS_OK))) done(true);
    } catch { done(false); }
  });
}

async function decoderType(node) {
  let timer;
  try {
    const detail = await Promise.race([
      node.mozRequestDebugInfo(),
      new Promise(resolve => { timer = setTimeout(() => resolve(null), 900); }),
    ]);
    return typeof detail?.decoder?.containerType === 'string' ? detail.decoder.containerType.toLowerCase() : '';
  } catch { return ''; }
  finally { clearTimeout(timer); }
}

function licenceHint(document, source) {
  const links = [...document.querySelectorAll('[rel~="license"],[itemprop~="license"],a[href*="creativecommons.org/"]')].slice(0, 16);
  const urls = links.map(link => link.getAttribute('href') || link.getAttribute('content'));
  for (const script of [...document.querySelectorAll('script[type="application/ld+json"]')].slice(0, 8)) {
    if (script.textContent.length > 65_536) continue;
    try {
      const data = JSON.parse(script.textContent);
      const graph = Array.isArray(data?.['@graph']) ? data['@graph'].slice(0, 16) : [];
      for (const item of [...(Array.isArray(data) ? data.slice(0, 16) : [data]), ...graph]) {
        urls.push(typeof item?.license === 'string' ? item.license : item?.license?.['@id']);
      }
    } catch { /* Malformed markup provides no evidence. */ }
  }
  let generic = false;
  for (const value of urls) {
    if (typeof value !== 'string' || !value.trim() || value.length > 8192) continue;
    try {
      const uri = Services.io.newURI(value, null, document.baseURIObject);
      if (!web(uri.spec) || uri.spec === source || mediaFile(uri.spec) || stream(uri.spec)) continue;
      if (['creativecommons.org', 'www.creativecommons.org'].includes(uri.asciiHost)) {
        if (/^\/publicdomain\/(?:zero|mark)\//i.test(uri.filePath)) return 'public_domain';
        if (/^\/licenses\/[a-z-]+\/\d+\.\d+(?:\/(?:deed(?:\.[a-z-]+)?)?)?$/i.test(uri.filePath)) return 'cc';
      } else generic = true;
    } catch { /* Ignore non-URL metadata. */ }
  }
  for (const badge of [...document.querySelectorAll('img[alt*="creative commons" i][src]')].slice(0, 8)) {
    try {
      const uri = Services.io.newURI(badge.src);
      if (web(uri.spec) && ['i.creativecommons.org', 'licensebuttons.net'].includes(uri.asciiHost) &&
          /^\/l\/[a-z-]+\/\d+\.\d+\//i.test(uri.filePath)) return 'cc';
    } catch { /* Ignore invalid badge addresses. */ }
  }
  return generic ? 'site' : '';
}

function downloadAddress(node) {
  if (node.localName === 'a') return web(node.href) && !stream(node.href) ? node.href : null;
  const form = node.form;
  if (node.type !== 'submit' || !form || node.name || form.elements.length !== 1) return null;
  const method = node.getAttribute('formmethod') ?? form.method;
  const target = node.getAttribute('formtarget') ?? form.target;
  const address = node.hasAttribute('formaction') ? node.formAction : form.action;
  try {
    const uri = Services.io.newURI(address);
    return method.toLowerCase() === 'get' && (!target || target === '_self') &&
      web(address) && !uri.query && !uri.ref && !stream(address) ? address : null;
  } catch { return null; }
}

function offeredDownloads(document, root) {
  const links = [];
  const roots = !root || root === document ? [document] : [root, document];
  for (const node of roots.flatMap(scope => [...scope.querySelectorAll('a[href],button')])) {
    if (node.disabled || !node.getClientRects().length || node.closest('[hidden],[inert],[aria-hidden="true"]') ||
        document.defaultView.getComputedStyle(node).visibility !== 'visible' ||
        !(node.hasAttribute('download') || /^download(?:\s|$)/i.test(node.textContent.trim()))
    ) continue;
    const address = downloadAddress(node);
    if (address) links.push({ link: node, address });
    if (links.length === 8) break;
  }
  return links;
}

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
  receiveMessage({ name, data }) {
    if (data !== EXTENSION || (name !== 'BindMedia' && name !== 'MediaFrame')) return false;
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION);
    return Boolean(extension && this.bindMedia(extension, name === 'MediaFrame'));
  }

  bindMedia(extension, mediaFrame = false) {
    const window = this.contentWindow;
    const document = window?.document;
    if (document?.nodePrincipal?.originAttributes?.privateBrowsingId !== 0) return false;
    const context = extension.getContext(window);
    if (!context?.sandbox) return false;
    const sandbox = Cu.waiveXrays(context.sandbox);
    if (mediaFrame) {
      if (window !== window.top) return false;
      // The child may discover media before the top document's content script has run.
      sandbox.lemmaOwnerMediaRootNeeded = true;
      sandbox.lemmaOwnerMediaRootReady?.();
      return true;
    }
    if (!Object.hasOwn(sandbox, 'lemmaOwnerMediaCommand')) {
      Cu.exportFunction((json, callback) => {
        let command;
        try { command = JSON.parse(json); } catch { return; }
        const reply = result => callback(JSON.stringify({ type: 'reply', request: command.request, ...result }));
        this.mediaCommand(document, command, reply).catch(() => reply({ ok: false }));
      }, sandbox, { defineAs: 'lemmaOwnerMediaCommand' });
    }
    return true;
  }

  handleEvent(event) {
    if (event.type === 'pagehide') { this.release(); return; }
    if (!event.isTrusted) return;
    if (event.type !== 'contextmenu') { this.recoverRepeatedImagePress(event); return; }
    const extension = ExtensionProcessScript.getExtensionChild(EXTENSION);
    if (!extension) return;
    this.imageTouch = null;
    const document = this.contentWindow.document;
    const context = extension.getContext(this.contentWindow);
    if (!context?.sandbox) return;
    const sandbox = Cu.waiveXrays(context.sandbox);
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
      // A paused player may have lost its native port since document_end. Restore the
      // document's own media route while its trusted context gesture is still current.
      if (this.bindMedia(extension)) sandbox.lemmaOwnerMediaRootReady?.();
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
    try {
      const state = this.state(target);
      if (!state || !['audio', 'video'].includes(state.type) || state.kind === 'PROTECTED' || state.kind === 'STREAM') return;
      // The actual decoder type selects Gecko's HLS decoder even for extensionless or misleading URLs.
      // The large debug dictionary stays in the system actor; only this allowlisted classification leaves it.
      const container = await decoderType(target.node);
      if (this.state(target)) target.container = container;
    } finally { target.classified = true; }
  }

  liveMedia(entry) {
    return entry && this.mediaEntries?.get(entry.id) === entry && this.contentWindow.document === entry.root &&
      entry.node.isConnected && entry.document.defaultView?.document === entry.document && entry.node.ownerDocument === entry.document &&
      entry.root.URL === entry.page && entry.document.URL === entry.frame &&
      (entry.node.currentSrc || entry.node.src || '') === entry.source && mediaSelection(entry.node) === entry.declaration;
  }

  async inspectMedia(entry) {
    if (!this.liveMedia(entry)) return null;
    const { node, document } = entry;
    const initial = describe(node);
    const container = initial.kind === 'PROTECTED' || initial.kind === 'STREAM' || node.readyState < 1 ? '' : await decoderType(node);
    if (!this.liveMedia(entry)) return null;
    const state = describe(node, container);
    const kind = node.mediaKeys ? 'PROTECTED' : state.kind === 'DIRECT_FILE' && !mediaFile(state.source) ? 'UNKNOWN' : state.kind;
    entry.links = kind === 'DIRECT_FILE' ? offeredDownloads(document, node.getRootNode?.()) : [];
    entry.tracks = [...node.querySelectorAll('track[src]')].filter(track =>
      ['captions', 'subtitles'].includes(track.kind) && web(track.src)
    ).slice(0, 16);
    return {
      id: entry.id, kind, type: state.type, source: state.source, position: state.position, duration: state.duration,
      title: (node.title || document.title || '').slice(0, 512), playing: state.playing, frame: entry.frame,
      licence: licenceHint(document, state.source),
      links: entry.links.map(item => item.address),
      captions: entry.tracks.map(track => ({ lang: track.srclang || 'und', label: track.label.slice(0, 80) })),
    };
  }

  async mediaCommand(document, command, reply) {
    const { operation, request } = command;
    if (operation === 'b36-release') {
      this.releaseMedia();
      return;
    }
    if (operation === 'b36-resource-wait') {
      // Only a suspended Line owner download can wait for a connection change.
      const resource = this.resource;
      if (resource?.gated && resource.waiting && resource.request === request) {
        if (!resource.current()) this.cancelResource();
        else { resource.wifiWait = true; clearTimeout(resource.timer); }
      }
      return;
    }
    if (operation === 'b36-resource-ack' || operation === 'b36-resource-cancel') {
      if (this.resource?.media && this.resource.request === request) {
        await this.command({ operation: operation.slice(4), request }, reply, true);
      }
      return;
    }
    if (operation === 'b36-resource-redirect') {
      const resource = this.resource;
      if (resource?.media && resource.request === request) {
        const redirect = resource.redirect;
        resource.redirect = null;
        redirect?.(command.approved === true);
      }
      return;
    }
    if (!Number.isSafeInteger(request) || this.contentWindow.document !== document ||
        document.nodePrincipal.originAttributes.privateBrowsingId !== 0) { reply({ ok: false }); return; }
    if (operation === 'b36-list') {
      const target = command.token ? this.target : null;
      if (command.token && (this.state(target)?.token !== command.token ||
          !['video', 'audio'].includes(target.node.localName))) { reply({ ok: false }); return; }
      const nodes = target ? [target.node] : pageMedia(document).slice(0, 16);
      const entries = new Map();
      this.mediaEntries = entries;
      for (const node of nodes) {
        const id = Services.uuid.generateUUID().toString();
        entries.set(id, { id, node, root: document, document: node.ownerDocument, page: document.URL,
          frame: node.ownerDocument.URL, source: node.currentSrc || node.src || '', declaration: mediaSelection(node) });
      }
      const media = (await Promise.all([...entries.values()].map(entry => this.inspectMedia(entry)))).filter(Boolean);
      if (this.mediaEntries !== entries) { reply({ ok: false }); return; }
      media.sort((first, second) => Number(second.playing) - Number(first.playing));
      reply({ ok: true, media });
      return;
    }
    if (operation === 'b36-resume') {
      const revision = this.mediaRevision;
      const result = await this.resumeMoment(document, command, () => this.mediaRevision === revision);
      reply({ ok: result });
      return;
    }
    const entry = this.mediaEntries?.get(command.id);
    if (!this.liveMedia(entry)) { reply({ ok: false }); return; }
    if (operation === 'b36-size') {
      if (command.source !== entry.source) { reply({ ok: false }); return; }
      await this.probeFileSize(command, reply, entry);
      return;
    }
    if (operation === 'b36-moment') {
      const moment = this.captureMoment(entry);
      reply({ ok: Boolean(moment), moment });
      return;
    }
    if (operation === 'b36-captions') {
      const wanted = command.findMoment === true;
      const track = entry.tracks?.[command.index];
      const address = track?.src;
      const review = wanted ? Services.uuid.generateUUID().toString() : null;
      entry.captionReview = null;
      entry.captionRequest = review;
      const cues = await this.readCaptions(entry, command.index);
      if (!wanted) { reply({ ok: Boolean(cues), cues }); return; }
      const node = entry.node;
      if (!cues || entry.captionRequest !== review || !this.liveMedia(entry) || node.localName !== 'video' ||
          command.source !== entry.source || !track?.isConnected || track.parentElement !== node ||
          track.src !== address || entry.tracks?.[command.index] !== track ||
          !Number.isFinite(node.duration) || node.duration <= 0 || !node.seekable.length) {
        reply({ ok: false }); return;
      }
      // Only this owner-selected player and these exact cue times can be used once. Keep no cue text.
      entry.captionReview = { track, address, review, positions: new Set(cues.map(cue => cue.t)) };
      reply({ ok: true, cues, review, duration: node.duration });
      return;
    }
    if (operation === 'b36-caption-seek') {
      const shown = entry.captionReview;
      const { seconds } = command;
      const node = entry.node;
      if (!shown || command.review !== shown.review || command.source !== entry.source ||
          !shown.positions.has(seconds) || !Number.isFinite(seconds) || seconds < 0 ||
          !shown.track.isConnected || shown.track.parentElement !== node || shown.track.src !== shown.address ||
          !Number.isFinite(node.duration) || seconds > node.duration || node.duration <= 0) {
        reply({ ok: false }); return;
      }
      entry.captionReview = null;
      for (let i = 0; i < node.seekable.length; ++i) {
        if (node.seekable.start(i) <= seconds && seconds <= node.seekable.end(i)) {
          try { node.currentTime = seconds; reply({ ok: true }); }
          catch (_) { reply({ ok: false }); }
          return;
        }
      }
      reply({ ok: false }); return;
    }
    const previousLink = entry.links?.[command.index];
    const state = await this.inspectMedia(entry);
    if (!state) { reply({ ok: false }); return; }
    if (operation === 'b36-check') { reply({ ok: true, media: state }); return; }
    if (state.kind !== 'DIRECT_FILE' || entry.source !== command.source) { reply({ ok: false }); return; }
    if (operation === 'b36-download') {
      if (!await safeMediaDownload(Services.io.newURI(entry.source), entry.document) || !this.liveMedia(entry)) {
        reply({ ok: false }); return;
      }
      this.fetchResource(command, reply, entry);
      return;
    }
    if (operation === 'b36-site-download' && previousLink && command.address === previousLink.address &&
        entry.links.some(item => item.link === previousLink.link && item.address === previousLink.address) &&
        await safeMediaDownload(Services.io.newURI(previousLink.address), entry.document) && this.liveMedia(entry) &&
        previousLink.link.isConnected && downloadAddress(previousLink.link) === previousLink.address) {
      const link = previousLink.link;
      let browserDefault = false;
      const retainDownload = event => {
        if (event.cancelable && !event.defaultPrevented && downloadAddress(link) === previousLink.address) {
          event.preventDefault();
          browserDefault = true;
        }
      };
      // Deliver the owner's click, then route its verified default GET through the same
      // classified transfer as Save video file. A custom handler can consume its own click.
      const options = { mozSystemGroup: true };
      link.addEventListener('click', retainDownload, options);
      const input = entry.document.defaultView.windowUtils.setHandlingUserInput(true);
      try { link.click(); } finally { input.destruct(); link.removeEventListener('click', retainDownload, options); }
      if (browserDefault && this.liveMedia(entry)) this.fetchResource(command, reply, entry, previousLink.address);
      else reply({ ok: false });
      return;
    }
    reply({ ok: false });
  }

  captureMoment(entry) {
    const { node, document } = entry;
    const ordinal = pageMedia(document).filter(player => player.localName === node.localName).indexOf(node);
    const position = node.currentTime;
    if (ordinal < 0 || !Number.isFinite(position) || position < 0 || !this.liveMedia(entry)) return null;
    let thumbnail = '';
    if (node.localName === 'video' && !node.mediaKeys && node.isEncrypted === false && node.readyState >= 2 &&
        node.videoWidth > 0 && node.videoHeight > 0) {
      try {
        const canvas = document.createElement('canvas');
        const scale = Math.min(1, 240 / Math.max(node.videoWidth, node.videoHeight));
        canvas.width = Math.max(1, Math.round(node.videoWidth * scale));
        canvas.height = Math.max(1, Math.round(node.videoHeight * scale));
        canvas.getContext('2d').drawImage(node, 0, 0, canvas.width, canvas.height);
        thumbnail = canvas.toDataURL('image/jpeg', 0.7).split(',')[1] || '';
      } catch { /* The capture inbox uses its media icon when pixels are unavailable. */ }
    }
    return this.liveMedia(entry) ? { position, ordinal, domId: node.id.slice(0, 256), sourceId: momentSource(node),
      kind: node.localName, frame: entry.frame, thumbnail: thumbnail.length <= 80_000 ? thumbnail : '' } : null;
  }

  async resumeMoment(document, { kind, ordinal, domId, seconds, frame, sourceId }, current) {
    if (!['video', 'audio'].includes(kind) || !Number.isInteger(ordinal) || ordinal < 0 ||
        typeof domId !== 'string' || domId.length > 256 || !Number.isFinite(seconds) || seconds < 0 ||
        frame !== document.URL || typeof sourceId !== 'string' || !/^[A-Za-z0-9+/]{43}=$/.test(sourceId)) return false;
    const media = pageMedia(document).filter(player => player.localName === kind);
    const node = domId ? media.find(player => player.id === domId) : media[ordinal];
    if (!node || node.localName !== kind) return false;
    if (node.readyState < 1) {
      let timer;
      await new Promise(resolve => {
        const settle = () => { clearTimeout(timer); node.removeEventListener('loadedmetadata', settle); resolve(); };
        node.addEventListener('loadedmetadata', settle, { once: true });
        timer = setTimeout(settle, 8_000);
      });
    }
    if (!current() || this.contentWindow.document !== document || document.URL !== frame || !node.isConnected ||
        node.readyState < 1 || momentSource(node) !== sourceId) return false;
    if (node.seekable.length) {
      const first = node.seekable.start(0);
      const last = node.seekable.end(node.seekable.length - 1);
      if (seconds < first || seconds > last) return false;
    }
    node.currentTime = seconds;
    return true;
  }

  async readCaptions(entry, index) {
    const element = Number.isInteger(index) && entry.tracks?.[index];
    if (!element?.isConnected || element.parentElement !== entry.node || !web(element.src)) return null;
    const address = element.src;
    const track = element.track;
    const original = track.mode;
    if (original === 'disabled') track.mode = 'hidden';
    try {
      if (element.readyState < 2) {
        let timer;
        await new Promise(resolve => {
          const settle = () => {
            clearTimeout(timer);
            element.removeEventListener('load', settle);
            element.removeEventListener('error', settle);
            resolve();
          };
          element.addEventListener('load', settle, { once: true });
          element.addEventListener('error', settle, { once: true });
          timer = setTimeout(settle, 5_000);
        });
      }
      if (!this.liveMedia(entry) || !element.isConnected || element.src !== address || !track.cues) return null;
      let length = 0;
      const cues = [];
      for (const cue of track.cues) {
        const text = (cue.getCueAsHTML?.().textContent || '').trim().slice(0, 1_000);
        if (!text || !Number.isFinite(cue.startTime) || cue.startTime < 0) continue;
        length += text.length;
        if (length > 35_000 || cues.length === 1_000) return null;
        cues.push({ t: cue.startTime, text });
      }
      return cues.length ? cues : null;
    } finally {
      if (original === 'disabled' && track.mode === 'hidden') track.mode = original;
    }
  }

  releaseMedia() {
    this.mediaRevision = (this.mediaRevision ?? 0) + 1;
    this.mediaEntries = null;
    if (this.resource?.media) this.cancelResource();
  }

  async command(command, reply, media = false) {
    if (command.operation === 'release') { this.release(); return; }
    if (command.operation === 'resource-cancel') {
      if (this.resource?.request === command.request) this.cancelResource();
      return;
    }
    if (command.operation === 'resource-ack') {
      const resource = this.resource;
      if (resource && Boolean(resource.media) === media && resource.request === command.request && resource.waiting) {
        if (resource.gated) {
          if (resource.wifiWait && !resource.current()) { this.cancelResource(); return; }
          resource.wifiWait = false;
          resource.refresh();
        }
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
    if (command.operation === 'file-size') { await this.probeFileSize(command, reply); return; }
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

  async probeFileSize(command, reply, mediaEntry = null) {
    // Metadata must never displace an already authorized file transfer.
    if (this.resource) { reply({ ok: false }); return; }
    const target = this.target;
    const state = this.state(target);
    const document = mediaEntry?.document || target?.document;
    const url = mediaEntry?.source || (state?.type === 'image' ? state.source : null);
    if (!document || !url || !web(url) || stream(url) ||
        (document.nodePrincipal.originAttributes.privateBrowsingId !== 0 && !url.startsWith('https:'))) {
      reply({ ok: false }); return;
    }
    const resource = this.resource = { request: command.request, reply, metadata: true,
      media: Boolean(mediaEntry), channel: { cancel() {} }, waiting: false };
    const valid = () => this.resource === resource && (mediaEntry ?
      this.liveMedia(mediaEntry) && mediaEntry.node.isEncrypted === false && !mediaEntry.node.mediaKeys &&
        !mediaEntry.node.srcObject && !mediaEntry.node.mozMediaSourceObject : this.state(target));
    const finish = size => {
      if (this.resource !== resource) return;
      this.resource = null;
      clearTimeout(resource.timer);
      resource.channel.cancel(Cr.NS_ERROR_ABORT);
      reply(size == null ? { ok: false } : { ok: true, size });
    };
    resource.timer = setTimeout(() => finish(null), 1_500);
    try {
      if (!valid() || (mediaEntry && (!mediaFile(url) ||
          !await safeMediaDownload(Services.io.newURI(url), document)))) { finish(null); return; }
      if (!valid()) return;
      // Keep the selected document's normal principal, partition and transport verification.
      const channel = resource.channel = NetUtil.newChannel({ uri: url, loadingNode: document,
        securityFlags: Ci.nsILoadInfo.SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL | Ci.nsILoadInfo.SEC_COOKIES_INCLUDE,
        contentPolicyType: Ci.nsIContentPolicy.TYPE_SAVEAS_DOWNLOAD });
      const http = channel.QueryInterface(Ci.nsIHttpChannel);
      http.requestMethod = 'HEAD';
      http.redirectionLimit = 0;
      http.QueryInterface(Ci.nsIHttpChannelInternal).blockAuthPrompt = true;
      channel.loadFlags |= Ci.nsIRequest.LOAD_BYPASS_CACHE | Ci.nsIRequest.INHIBIT_CACHING |
        Ci.nsIChannel.LOAD_BYPASS_SERVICE_WORKER;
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
            if (!valid() || !response.requestSucceeded || response.responseStatus < 200 ||
                response.responseStatus >= 300 || response.URI.spec !== url) { finish(null); return; }
            const header = name => { try { return response.getResponseHeader(name).trim(); } catch { return ''; } };
            const length = header('Content-Length');
            const encoding = header('Content-Encoding').toLowerCase();
            const size = /^\d{1,16}$/.test(length) ? Number(length) : NaN;
            finish((!encoding || encoding === 'identity') && Number.isSafeInteger(size) && size >= 0 ? size : null);
          } catch { finish(null); }
        },
        // A server that incorrectly sends a body cannot turn this into a content download.
        onDataAvailable: () => finish(null),
        onStopRequest: () => finish(null),
      });
    } catch { finish(null); }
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

  fetchResource(command, reply, mediaEntry = null, offeredAddress = null) {
    this.cancelResource();
    const target = this.target;
    const state = this.state(target);
    const document = mediaEntry?.document || target?.document;
    const url = offeredAddress || mediaEntry?.source || (command.image === true && state?.type === 'image' ? state.source :
      command.image === false && state?.type === 'link' ? state.link : null);
    if (!document || !url || !web(url) || stream(url)) { reply({ ok: false }); return; }
    const privateMode = document.nodePrincipal.originAttributes.privateBrowsingId !== 0;
    if (privateMode && !url.startsWith('https:')) { reply({ ok: false }); return; }
    // loadingNode preserves the tab principal, contextId, partitioned cookies, cookie policy and private jar.
    // Cookies/authorization are never read into JavaScript or sent to Android.
    const channel = NetUtil.newChannel({ uri: url, loadingNode: document,
      securityFlags: Ci.nsILoadInfo.SEC_ALLOW_CROSS_ORIGIN_SEC_CONTEXT_IS_NULL | Ci.nsILoadInfo.SEC_COOKIES_INCLUDE,
      contentPolicyType: Ci.nsIContentPolicy.TYPE_SAVEAS_DOWNLOAD });
    const resource = this.resource = { channel, request: command.request, waiting: false, size: 0, reply, media: Boolean(mediaEntry) };
    resource.gated = Boolean(mediaEntry) && command.wifiGate === true;
    const offer = offeredAddress && mediaEntry?.links?.[command.index]?.link;
    const limit = mediaEntry ? MEDIA_LIMIT : LIMIT;
    const emit = data => reply({ resource: true, ...data });
    const valid = () => this.resource === resource && (mediaEntry ?
      this.liveMedia(mediaEntry) && mediaEntry.node.isEncrypted === false && !mediaEntry.node.mediaKeys &&
        !mediaEntry.node.srcObject && !mediaEntry.node.mozMediaSourceObject :
      this.state(target));
    if (resource.gated) resource.current = () => valid() &&
      (!offeredAddress || (offer?.isConnected && downloadAddress(offer) === offeredAddress)) &&
      licenceHint(document, mediaEntry.source) === command.licence;
    let redirects = 0;
    const loadContext = this.docShell.QueryInterface(Ci.nsILoadContext);
    channel.notificationCallbacks = {
      QueryInterface: ChromeUtils.generateQI(['nsIInterfaceRequestor', 'nsIChannelEventSink']),
      getInterface(iid) { return iid.equals(Ci.nsILoadContext) ? loadContext : this.QueryInterface(iid); },
      asyncOnChannelRedirect: (_old, next, _flags, callback) => {
        const allowed = valid() && ++redirects <= 6 && web(next.URI.spec) &&
          (!privateMode || next.URI.scheme === 'https') &&
          (!mediaEntry || (offeredAddress || mediaFile(next.URI.spec)) && next.URI.scheme === 'https');
        function settle(ok) {
          if (ok) resource.channel = next;
          callback.onRedirectVerifyCallback(ok ? Cr.NS_OK : Cr.NS_ERROR_ABORT);
        }
        if (allowed && mediaEntry) {
          safeMediaDownload(next.URI, document).then(ok => {
            if (!ok || !valid()) { settle(false); return; }
            resource.redirect = approved => settle(approved && valid());
            emit({ phase: 'redirect', url: next.URI.spec });
          });
        } else settle(allowed);
      },
    };
    const refreshDeadline = () => {
      clearTimeout(resource.timer);
      resource.timer = setTimeout(() => {
        if (this.resource === resource) this.cancelResource();
      }, 30_000);
    };
    if (resource.gated) resource.refresh = refreshDeadline;
    refreshDeadline();
    channel.asyncOpen({
      QueryInterface: ChromeUtils.generateQI(['nsIStreamListener', 'nsIRequestObserver']),
      onStartRequest: request => {
        try {
          const http = request.QueryInterface(Ci.nsIHttpChannel);
          if (!valid() || !http.requestSucceeded || stream(http.URI.spec)) throw new Error('Unavailable');
          if (mediaEntry && (http.responseStatus !== 200 || !offeredAddress && !mediaFile(http.URI.spec))) {
            throw new Error('Not a direct file');
          }
          const header = name => { try { return http.getResponseHeader(name).slice(0, 8192); } catch { return ''; } };
          if (http.contentLength > limit) throw new Error('Too large');
          if (mediaEntry) refreshDeadline();
          // Retain this exact response, including a one-use site download. No
          // content enters the native staging file until the first admission.
          if (resource.gated) {
            if (!resource.current()) throw new Error('Changed player');
            resource.channel.suspend();
            resource.waiting = true;
          }
          emit({ phase: 'start', url: http.URI.spec, mime: http.contentType,
            ...(resource.gated ? { held: true, size: Number.isSafeInteger(http.contentLength) &&
              http.contentLength >= 0 ? http.contentLength : null } : {}),
            disposition: header('Content-Disposition') });
        } catch { resource.channel.cancel(Cr.NS_ERROR_ABORT); }
      },
      onDataAvailable: (_request, input, _offset, count) => {
        if (!valid() || (resource.gated && resource.waiting) || count > 256 * 1024 || resource.size + count > limit) {
          resource.channel.cancel(Cr.NS_ERROR_ABORT); return;
        }
        resource.size += count;
        if (mediaEntry) refreshDeadline();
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
    const redirect = resource.redirect;
    resource.redirect = null;
    redirect?.(false);
    if (resource.waiting) { resource.waiting = false; resource.channel.resume(); }
    resource.channel.cancel(Cr.NS_ERROR_ABORT);
    // Settle the old native request now. Its eventual deadline must never cancel a later transfer.
    try { resource.reply(resource.metadata ? { ok: false } : { resource: true, phase: 'end', ok: false }); }
    catch { /* The native port can already be closed during pagehide. */ }
  }

  release() {
    this.releaseMedia();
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

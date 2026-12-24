// SPDX-License-Identifier: MPL-2.0

let lemmaNativePort = null;
let companionPort = null;
let companionCapture = null;
let pendingCompanionBegin = null;
let retiredCompanionProof = null;
let shown = true;
let canRetry = true;
let requestHold = null;
const requestHoldTimeout = 140_000;

function forgetRequestHold(hold = requestHold) {
  if (!hold || hold !== requestHold) return;
  clearTimeout(hold.timer);
  requestHold = null;
}

function ownsRequestHold(hold) {
  return shown && requestHold === hold && hold.page === location.href && Date.now() < hold.expiresAt &&
    hold.document === document && hold.root === document.documentElement && document.lemmaInputBoundary?.captures() === true;
}

function nativeWorkerController() {
  try { return globalThis.lemmaNativeWorkerController?.() ?? null; } catch { return null; }
}

// A host without a window.top (a unit fixture) is the top document.
const isTopFrame = !window.top || window === window.top;

// B48 Part E · cross-origin frames. The browser, not the page, says which frame an iframe element is
// (runtime.getFrameId) and which origin it holds (the background's authenticated port for that frame id).
// Iframe src and any postMessage are never evidence.
function iframeElements() {
  const found = [];
  const roots = [document];
  let visited = 0;
  for (const root of roots) {
    for (const node of root.querySelectorAll('*')) {
      if (++visited > 12_000) return found;
      const shadow = pagePrivacy.shadowTree(node);
      if (shadow) roots.push(shadow);
      if (!node.matches('iframe,frame')) continue;
      found.push(node);
      // A readable frame can hold one that is not.
      try { if (node.contentDocument) roots.push(node.contentDocument); } catch { /* Cross-origin. */ }
    }
  }
  return found;
}

function opaqueFrameBindings() {
  const bindings = [];
  for (const node of iframeElements()) {
    let readable = false;
    try { readable = Boolean(node.contentDocument); } catch { readable = false; }
    if (readable) continue;
    const frameId = browserFrameId(node);
    if (Number.isSafeInteger(frameId) && frameId > 0) bindings.push({ node, frameId });
    if (bindings.length >= 16) break;
  }
  return bindings;
}

function browserFrameId(node) {
  try { return browser.runtime.getFrameId(node); } catch { return -1; }
}

// One native Personal map scope for this document. The earliest live grant expiry
// retires old deltas, staged routes and child pins, even with the tab left idle.
let personalRead = null;
function currentPersonalRead(grant) {
  return grant === personalRead && (!grant || grant.ownerTop || Date.now() < grant.until);
}

function bindPersonalRead(scope) {
  if (scope === undefined && !personalRead) return null;
  // The local Owner API can observe the top document during takeover without
  // minting a grant. No opaque frame is asked and this map cannot be pinned.
  if (scope?.ownerTop === true && Object.keys(scope).length === 1) {
    if (!personalRead?.ownerTop) {
      releaseDriveSnapshot();
      personalRead = { ownerTop: true };
    }
    return personalRead;
  }
  if (!scope || scope.top !== location.origin || !scope.top.startsWith('https://') ||
      !Number.isSafeInteger(scope.until) || scope.until <= Date.now() ||
      typeof scope.revision !== 'string' || !/^[1-9][0-9]*$/.test(scope.revision) ||
      !Array.isArray(scope.origins) || !scope.origins.includes(scope.top) ||
      !scope.origins.every(origin => typeof origin === 'string' && origin.startsWith('https://'))) {
    releaseDriveSnapshot();
    throw new Error('personal-read-scope');
  }
  const key = JSON.stringify([scope.revision, scope.origins]);
  if (personalRead?.key === key && currentPersonalRead(personalRead)) return personalRead;
  releaseDriveSnapshot();
  const grant = { key, scope, until: scope.until };
  grant.timer = setTimeout(() => {
    if (grant === personalRead) releaseDriveSnapshot();
  }, grant.until - Date.now());
  personalRead = grant;
  return grant;
}

// Ask permitted cross-origin frames for their own maps within the deadline of lemmaFrameMaps. A frame that does not
// answer is still reported with the origin the browser holds for it, so it can be listed as not readable.
async function collectFrameReports(grant, boxesOnly = false, op = 'read') {
  if (!currentPersonalRead(grant)) throw new Error('personal-read-expired');
  if (grant?.ownerTop || !isTopFrame || typeof lemmaFrameMaps === 'undefined') return [];
  const bindings = opaqueFrameBindings();
  if (!bindings.length) return [];
  const answer = await lemmaFrameMaps.withinDeadline(() => browser.runtime.sendMessage({
    type: 'lemma-frame-read', op: grant && boxesOnly ? 'none' : op,
    frames: bindings.map(binding => binding.frameId), options: { scope: 'viewport' },
    ...(grant && { personalRead: grant.scope }),
  }));
  if (!currentPersonalRead(grant)) throw new Error('personal-read-expired');
  const byId = new Map((answer?.frames ?? []).map(frame => [frame.frameId, frame]));
  return bindings.map(({ node, frameId }) => {
    const frame = byId.get(frameId);
    if (grant && !grant.scope.origins.includes(frame?.origin)) {
      return { node, frameId, origin: null, documentId: null, reply: null };
    }
    if (!frame?.reply) console.warn('B48: frame map missing authenticated reply');
    return { node, frameId, origin: frame?.origin ?? null, documentId: frame?.documentId ?? null,
      reply: frame?.reply ?? null, children: frame?.children ?? [] };
  });
}

// Native delivery, never a raw read (including frame-boxes), decides which map to keep.
// Port handlers run independently. Install this barrier before returning to the event loop
// so the next map cannot start trimming a child while its publication is still in transit.
let publishedMap = null;
let framePublication = null;
let candidate = null;
const mapReads = new Set();
function beginMapRead() {
  let finish;
  const read = new Promise(resolve => { finish = resolve; });
  mapReads.add(read);
  return () => { mapReads.delete(read); finish(); };
}

async function retainFrame(route, release = false) {
  try {
    return await browser.runtime.sendMessage({ type: 'lemma-frame-publication', ...route, release }) === true;
  } catch { return false; }
}

function releaseDriveSnapshot() {
  lemmaPageMap.publishSnapshot?.(null);
  if (personalRead) {
    clearTimeout(personalRead.timer);
    personalRead = null;
    lemmaPageMap.retirePersonalReads();
  }
  const previous = publishedMap;
  publishedMap = null;
  if (candidate) {
    candidate.retired = true;
    candidate.decide(false);
  }
  for (const route of previous?.routes ?? []) void retainFrame(route, true);
}

function stageDriveSnapshot(snapshot) {
  const grant = personalRead;
  if (grant?.ownerTop) return false;
  const routes = lemmaPageMap.publicationRoutes(snapshot);
  if (!routes || candidate) return false;
  const previous = publishedMap;
  const pending = { snapshot };
  candidate = pending;
  const decision = new Promise(resolve => { pending.decide = resolve; });
  // Drain reads already collecting frame reports. A late ordinary read must never
  // trim the previous publication while a child is holding a provisional pin.
  const ready = Promise.all(mapReads).then(async () => {
    if (pending.retired || !currentPersonalRead(grant)) return false;
    const replies = await Promise.all(routes.map(route => retainFrame(route)));
    if (!currentPersonalRead(grant)) {
      if (grant === personalRead) releaseDriveSnapshot();
      return false;
    }
    return !pending.retired && replies.every(Boolean) && lemmaPageMap.publicationRoutes(snapshot) !== null;
  });
  // Native owns the deadline and sends an exact commit or abort. A second timer here
  // could revoke a successfully claimed publication while its commit is in transit.
  framePublication = ready.then(async acknowledged => {
    const keep = acknowledged && await decision && !pending.retired && currentPersonalRead(grant);
    if (keep && lemmaPageMap.publishSnapshot(snapshot)) {
      publishedMap = { snapshot, routes };
      // A child absent from the new map has no continuing publication.
      await Promise.all((previous?.routes ?? []).filter(old => !routes.some(route =>
        route.frameId === old.frameId && route.documentId === old.documentId)).map(old => retainFrame(old, true)));
    } else {
      // While this barrier is active, the provisional map trades places with the
      // prior pin in the same bounded history. Restore only the exact old documents.
      await Promise.all(routes.map(route => {
        const old = !pending.retired && currentPersonalRead(grant) && previous?.routes.find(item => item.frameId === route.frameId &&
          item.origin === route.origin && item.documentId === route.documentId);
        return old ? retainFrame(old) : retainFrame(route, true);
      }));
    }
  }).finally(() => {
    framePublication = null;
    candidate = null;
  });
  return ready;
}

async function frameOriginOf(node) {
  let frameId = -1;
  try { frameId = browser.runtime.getFrameId(node); } catch { frameId = -1; }
  if (!(frameId > 0) || typeof lemmaFrameMaps === 'undefined') return null;
  const answer = await lemmaFrameMaps.withinDeadline(() => browser.runtime.sendMessage({ type: 'lemma-frame-origin', frameId }));
  return typeof answer?.origin === 'string' ? answer.origin : null;
}

// B48 Part E · input into a cross-origin frame is routed by frame-input.js (see there). The browser, not the page,
// names the frame: runtime.getFrameId for the iframe element, the background's port for its origin and document.
// Without the module (a unit host that loads fewer scripts) no input is routed into a frame: it is refused.
const frameInput = typeof lemmaFrameInput === 'undefined' ? null : lemmaFrameInput.create({
  frameIdOf(node) { try { return browser.runtime.getFrameId(node); } catch { return -1; } },
  send: message => browser.runtime.sendMessage(message),
  map: lemmaPageMap,
  frameMaps: typeof lemmaFrameMaps === 'undefined' ? null : lemmaFrameMaps,
  boundary: () => document.lemmaInputBoundary,
  pointFrame: (x, y) => lemmaPageInput.pointFrame(x, y),
  repeatsNothing,
  paint: () => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))),
  retireLocal: () => lemmaPageInput.retire(),
  bindWidget: async () => {
    if (typeof exportFunction === 'function' && !globalThis.lemmaNativeWidgetBounds) {
      await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
    }
  },
  widget: rect => {
    const projected = globalThis.lemmaNativeWidgetBounds?.(...rect);
    return projected ? JSON.parse(projected) : null;
  },
});
const releaseFrameGesture = () => frameInput?.release();
window.addEventListener('pagehide', event => {
  if (event.isTrusted) {
    releaseFrameGesture();
    releaseDriveSnapshot();
  }
});

browser.runtime.onMessage.addListener((message, sender) => {
  if (message?.type !== 'lemma-frame-event' || sender.id !== browser.runtime.id || sender.tab) return undefined;
  const event = frameInput?.accept(message);
  if (event && shown && lemmaNativePort) postPageMessage(lemmaNativePort, { ...event, document: location.href });
  return undefined;
});

function contentDigest(elements, reports = []) {
  // Hash only screened labels and text. Field values, geometry, refs and raw DOM text are excluded.
  // A frame's report is cut to the size of a map, so the frame sends the digest of everything it holds.
  const inFrame = report => [report.reply?.digest ?? null, (report.children ?? []).map(inFrame)];
  const text = JSON.stringify([elements.map(({ role, name }) => [role, name]), reports.map(inFrame)]);
  let hash = 0x811c9dc5;
  for (let index = 0; index < text.length; index++) hash = Math.imul(hash ^ text.charCodeAt(index), 0x01000193) >>> 0;
  return `${hash.toString(16)}/${text.length}`;
}

async function settleSample(grant) {
  const before = lemmaPageSettle.sample();
  const frames = before?.opaqueFrames.map(node => {
    let frameId = -1;
    try { frameId = browser.runtime.getFrameId(node); } catch { frameId = -1; }
    return frameId;
  }) ?? [];
  const [content, traffic] = await Promise.all([
    collectFrameReports(grant, false, 'content').then(async frameReports => {
      const map = await lemmaPageMap.read({ scope: 'page', frameReports, contentOnly: true,
        personalProof: grant && (() => currentPersonalRead(grant)) });
      return { digest: contentDigest(map.elements, frameReports), url: map.url, title: map.title };
    }).catch(() => null),
    before && frames.every(id => id > 0)
      ? browser.runtime.sendMessage({ type: 'lemma-settle-sample', frames,
          ...(grant && { personalRead: grant.scope }) }).catch(() => null) : null,
  ]);
  const dom = lemmaPageSettle.sample();
  const evidence = content ?? {};
  if (!dom || !traffic || !Number.isSafeInteger(traffic.inFlight) || !Number.isSafeInteger(traffic.revision) ||
      frames.length && !Array.isArray(traffic.frames)) return evidence;
  const framesRevision = (traffic.frames ?? []).reduce((sum, value) => sum + value, 0);
  return { ...evidence, mutationRevision: dom.mutationRevision + framesRevision, requestRevision: traffic.revision,
    requestsInFlight: traffic.inFlight };
}

let lemmaFrameDocument;

// B48 Part E · input into this frame, asked for by the top document through the background. The frame's own page-input
// state machine runs here, in this document: it proves the target, arms this document's input boundary and the
// native release fence of this window's own actor, and answers. The top document never touches this document's nodes.
const FRAME_INPUT_OPERATIONS = new Set(['input-prepare', 'input-validate', 'input-hit', 'input-clear', 'input-screen',
  'input-confirm-choice', 'input-editor', 'input-prove', 'input-commit', 'input-effect', 'input-key-prepare',
  'input-key-verify', 'input-key-arm', 'input-point-prepare', 'input-embedding', 'input-hold-arm', 'input-hold-crop',
  'input-hold-parent-screen', 'input-parent-screen']);

function makeRequestHold(token, target) {
  forgetRequestHold();
  const hold = { token, target, page: location.href, document, root: document.documentElement,
    clicked: false, expiresAt: Date.now() + requestHoldTimeout };
  requestHold = hold;
  return hold;
}

async function armChildRequest(options, documentId) {
  const { ticket, token, hostPage, target } = options;
  if (typeof target?.name !== 'string' || !target.name || target.name.length > 160 ||
      !lemmaPageInput.handle('input-hold-check', { ticket, ref: target.ref, snapshot: target.snapshot }) ||
      lemmaPageInput.handle('input-screen', { ticket }) !== true || !requestSecrets()) return false;
  const hold = makeRequestHold(token, target);
  hold.ticket = ticket;
  hold.documentId = documentId;
  hold.timer = setTimeout(() => forgetRequestHold(hold), requestHoldTimeout);
  const accepted = await browser.runtime.sendMessage({ type: 'lemma-hold-request', token, page: hold.page,
    hostPage, documentId }).catch(() => false);
  if (accepted === true && ownsRequestHold(hold)) return true;
  forgetRequestHold(hold);
  return false;
}

function proveChildCrop(options) {
  const hold = requestHold;
  if (!hold?.documentId || !ownsRequestHold(hold) || hold.clicked || hold.ticket !== options.ticket ||
      hold.token !== options.token || hold.crop || !/^[0-9-]{7,43}$/.test(options.cropProof) ||
      !lemmaPageInput.handle('input-hold-check', { ticket: hold.ticket, ref: hold.target.ref, snapshot: hold.target.snapshot }) ||
      lemmaPageInput.handle('input-screen', { ticket: hold.ticket }) !== true) return false;
  hold.crop = { id: options.cropProof, verified: true };
  return true;
}

// This document's own screening of a step in a frame inside it.
function repeatsNothing({ labels, address }) {
  const secrets = requestSecrets();
  return Boolean(secrets) && Array.isArray(labels) && !labels.some(label => pagePrivacy.containsCredential(label, secrets)) &&
    (address === null || Boolean(pagePrivacy.safeUrl(address, null, secrets)));
}

async function answerFrameInput(operation, options, port, documentId) {
  if (typeof operation !== 'string' || !FRAME_INPUT_OPERATIONS.has(operation) || !options || typeof options !== 'object') return null;
  if (operation === 'input-hold-arm') return armChildRequest(options, documentId);
  if (operation === 'input-hold-crop') return proveChildCrop(options);
  if (operation === 'input-hold-parent-screen') return requestSecrets()?.length === 0;
  if (operation === 'input-parent-screen') return repeatsNothing(options);
  if (operation === 'input-embedding') {
    const { x, y, focused, frameId, box } = options;
    if (focused !== true && (!Number.isFinite(x) || !Number.isFinite(y)) || !Number.isInteger(frameId) || frameId <= 0 ||
        !Array.isArray(box) || box.length !== 4 || !box.every(Number.isFinite)) return false;
    const node = focused === true ? lemmaPageInput.focusedFrameNode() : lemmaPageInput.pointFrame(x, y);
    const live = node?.ownerDocument === document && browserFrameId(node) === frameId &&
      lemmaPageMap.frameContentBox(node, lemmaPageMap.viewport());
    return Boolean(live && live.every((edge, index) => Math.abs(edge - box[index]) <= 0.5));
  }
  if (typeof exportFunction === 'function' &&
      ['input-prepare', 'input-key-prepare', 'input-point-prepare'].includes(operation) &&
      (!globalThis.lemmaNativeInputFence || !globalThis.lemmaNativeEditor)) {
    // The actor child of THIS window binds on this frame's own request, named by the frame id the browser gives it.
    await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
  }
  if (operation === 'input-prepare') {
    // A frame inside this frame has no independent origin proof here: only a direct control is routed.
    if (lemmaPageMap.hasSnapshot?.(options.snapshot) === false) {
      lemmaPageInput.retire();
      return { code: 'stale_ref' };
    }
    const item = lemmaPageMap.currentTarget(options.ref, options.snapshot);
    if (!item || item.frames.length) {
      console.warn('B48: frame input target missing or nested');
      return null;
    }
  }
  const hold = requestHold;
  const requestClick = options.requestClick === true && hold?.documentId === documentId &&
    hold.ticket === options.ticket && !hold.clicked && hold.crop?.verified === true && ownsRequestHold(hold);
  if (options.requestClick === true && !requestClick) return null;
  const clean = { ...options, requestClick };
  const notify = event => {
    if (event?.event === 'editor-invalidated') {
      try { port.postMessage({ event: { event: event.event, ticket: event.ticket }, documentId }); } catch { /* closed */ }
    } else if (event?.event === 'request-click' && requestClick && !hold.clicked && matchesHeldTarget(hold, event) &&
        ownsRequestHold(hold) && requestSecrets()) {
      hold.clicked = true;
      void browser.runtime.sendMessage({ type: 'lemma-request-click', token: hold.token, page: hold.page,
        time: event.time, documentId }).catch(() => {});
    }
  };
  if (operation === 'input-key-prepare' || operation === 'input-point-prepare') {
    const data = lemmaPageInput.handle(operation, clean, notify);
    const node = data?.frameNode;
    if (!node) return data;
    if (node.ownerDocument !== document) return null;
    const frameId = browserFrameId(node);
    const box = lemmaPageMap.frameContentBox(node, lemmaPageMap.viewport());
    const clip = lemmaPageMap.viewportRect(node, []);
    return frameId > 0 && box && clip ? { nextFrame: { frameId, box, clip } } : null;
  }
  if (operation === 'input-validate') {
    const data = lemmaPageInput.handle('input-validate', clean, notify);
    // The paint after the embedded hit-test surfaces were disabled is the top document's to wait for (below).
    return data ?? null;
  }
  if (operation === 'input-prove' && !await lemmaPageInput.bindNativeEditor(options.ticket)) {
    console.warn('B48: frame input native editor binding or active type ticket unavailable');
    return 'sensitive';
  }
  return lemmaPageInput.handle(operation, clean, notify);
}

// Sub-frames never open the native page-map port. They answer only their own authenticated extension port.
function connectFrame() {
  let link = null;
  let live = true;
  const answer = async (message, port) => {
    const { request, op, options } = message ?? {};
    if (!Number.isSafeInteger(request) || !live || link !== port) return;
    const documentId = lemmaFrameDocument ??= crypto.randomUUID();
    try {
      let data = null;
      if (op !== 'publication' && !(op === 'approved-file' && options?.operation === 'retire') &&
          typeof lemmaFillFields !== 'undefined') {
        lemmaFillFields.enableDetection();
        if (!lemmaFillFields.hasProof()) throw new Error('redaction-unavailable');
      }
      if (op === 'publication') {
        if (options?.documentId !== documentId) throw new Error('stale-document');
        data = Boolean(options.release ? lemmaPageMap.publishSnapshot(null, options.snapshot)
          : lemmaPageMap.publishSnapshot(options.snapshot));
      }
      else if (op === 'approved-file') {
        if (options?.documentId !== documentId ||
            options.operation === 'probe' && options.options?.frame !== location.origin) throw new Error('stale-document');
        // Ask from the actual child after delivery, never on the top's earlier count.
        const consume = async ticket => {
          const current = await browser.runtime.sendMessage({
            type: 'lemma-frame-file-consume', request, documentId, ticket,
          });
          return current === true && live && link === port && lemmaFrameDocument === documentId;
        };
        data = await lemmaPageInput.approvedFile(options.operation, options.options, consume);
      }
      else if (op === 'read' || op === 'content') {
        const until = options?.personalUntil;
        const personalProof = until === undefined ? null : () => Number.isSafeInteger(until) && Date.now() < until;
        if (personalProof && !personalProof()) throw new Error('personal-read-expired');
        data = await lemmaPageMap.read({ scope: 'viewport', screenshotMarks: true, personalProof,
          contentOnly: op === 'content', frameIdOf: browserFrameId });
        if (personalProof && !personalProof()) throw new Error('personal-read-expired');
        if (op === 'content') data = { ...data, digest: contentDigest(data.elements), elements: data.elements.slice(0, 150) };
      }
      else if (op === 'screen') {
        if (options?.personalUntil !== undefined && !(Date.now() < options.personalUntil)) throw new Error('personal-read-expired');
        data = lemmaPageMap.nestedRepeats(options?.frames);
      }
      else if (op === 'describe') data = lemmaPageInput.handle('input-frame-describe', options);
      else if (op === 'settle') {
        const sample = lemmaPageSettle.sample();
        if (sample) data = { mutationRevision: sample.mutationRevision, frames: sample.opaqueFrames.map(browserFrameId) };
      }
      else if (op === 'input') {
        // The top named a document. A frame that has since navigated is another document and does nothing.
        if (options?.documentId !== null && options?.documentId !== documentId) throw new Error('stale-document');
        data = await answerFrameInput(options?.operation, options?.options, port, documentId);
      }
      if (op === 'read' && !data) console.warn('B48: frame map read returned no data');
      if (op === 'input' && (data == null || data === false || data === 'sensitive')) {
        console.warn('B48: frame input operation returned no proof or was refused');
      }
      port.postMessage({ request, ok: true, data, documentId });
    } catch {
      console.warn('B48: frame operation failed before reply (redaction, document or handler)');
      try { port.postMessage({ request, ok: false, documentId }); } catch { /* The background closed. */ }
    }
  };
  const connect = () => {
    if (!live || link) return;
    const port = browser.runtime.connect({ name: 'lemma-frame' });
    link = port;
    lemmaPageSettle.start({ allowOpaque: true });
    // A timed-out earlier frame read may still be computing its map.
    let maps = Promise.resolve();
    port.onMessage.addListener(message => {
      if (message?.op === 'read' || message?.op === 'publication') {
        maps = maps.then(() => answer(message, port));
      } else void answer(message, port);
    });
    port.onDisconnect.addListener(() => {
      if (link !== port) return;
      lemmaPageInput.retireFile?.();
      forgetRequestHold();
      lemmaPageSettle.stop();
      lemmaPageInput.retire();
      lemmaPageMap.retire();
      link = null;
    });
  };
  window.addEventListener('pagehide', event => {
    if (!event.isTrusted) return;
    live = false;
    lemmaPageInput.retireFile?.();
    forgetRequestHold();
    lemmaPageMap.retire();
    lemmaPageInput.retire();
    lemmaPageSettle.stop();
    link?.disconnect();
    link = null;
  });
  window.addEventListener('pageshow', event => {
    if (!event.isTrusted || !event.persisted) return;
    live = true;
    connect();
  });
  connect();
}

function matchesHeldTarget(hold, target) {
  return target?.ref === hold.target.ref && target.snapshot === hold.target.snapshot;
}

async function beginRequestCrop(crop) {
  const hold = requestHold;
  if (!hold || hold.crop || hold.clicked || !matchesHeldTarget(hold, crop) || !ownsRequestHold(hold)) return null;
  let cropTarget = crop;
  if (hold.frame) {
    const node = frameInput?.requestCropNode(hold.target, crop.rect);
    const around = node && lemmaPageMap.embeddingFrames(node);
    const rect = around && lemmaPageMap.viewportRect(node, around, lemmaPageMap.viewport());
    if (!node || !rect || !crop.rect.every((edge, index) =>
      index < 2 ? edge >= rect[index] : edge <= rect[index])) return null;
    const privateRef = lemmaPageMap.registerPointTarget(node, around);
    if (!privateRef) return null;
    // The existing top compositor witness covers the entire opaque frame.
    // The Android host extracts only the target area from that covered region.
    cropTarget = { ...privateRef, rect };
  }
  const plan = await lemmaPageCapture.begin(cropTarget, cropTarget.snapshot);
  if (!plan) return null;
  if (!ownsRequestHold(hold)) {
    lemmaPageCapture.end(plan.id);
    return null;
  }
  hold.crop = { id: plan.id, snapshot: cropTarget.snapshot, verified: false };
  return plan;
}

async function endCapture(id) {
  const verified = lemmaPageCapture.end(id);
  const hold = requestHold;
  if (!hold?.crop || hold.crop.id !== id) return verified;
  if (hold.crop.verified) return false;
  hold.crop.verified = verified && ownsRequestHold(hold) && (!hold.frame ||
    await frameInput?.requestCropProved(hold.target, hold.token, id) === true && ownsRequestHold(hold));
  // An invalidated frame never authorized a click. Only a fresh plan for
  // this same held target can establish a new witness.
  if (!hold.crop.verified && !hold.clicked) {
    hold.crop = null;
    return false;
  }
  return hold.crop.verified;
}

function postPageMessage(port, message) {
  // GeckoBundle cannot carry nested arrays such as a capture's mask rectangles.
  port.postMessage(JSON.stringify(message));
}

function reportOrigin(port, visible) {
  if (port && shown && lemmaNativePort === port) {
    postPageMessage(port, { event: 'origin-visibility', visible, document: location.href });
  }
}

function requestSecrets(snapshot) {
  try {
    const secrets = pagePrivacy.canInspectShadows() && (snapshot === undefined
      ? lemmaPageMap.redactionSecrets() : lemmaPageMap.heldRedactionSecrets(snapshot));
    if (secrets) {
      reportOrigin(lemmaNativePort, Boolean(pagePrivacy.safeUrl(location.origin, null, secrets)));
      return secrets;
    }
  } catch { /* The request and its origin require redaction evidence. */ }
  reportOrigin(lemmaNativePort, false);
  return null;
}

browser.runtime.onMessage.addListener((message, sender) => {
  if (sender.id !== browser.runtime.id || sender.tab) return undefined;
  const hold = requestHold;
  if (!hold || hold.token !== message?.token || hold.page !== message.page) return undefined;
  if (hold.documentId !== undefined && message.documentId !== hold.documentId) return undefined;
  if (message.type === 'lemma-clear-held') {
    forgetRequestHold(hold);
    return undefined;
  }
  const screeningParent = message.type === 'lemma-mask-frame-parent' && hold.frame;
  if (!ownsRequestHold(hold) || (screeningParent ? !hold.crop?.verified : message.type !== 'lemma-mask-held' || !hold.clicked)) {
    return undefined;
  }
  const { phase, requestId, url, fields, cooperative = false, worker = false } = message;
  if (typeof cooperative !== 'boolean' || typeof worker !== 'boolean' || typeof requestId !== 'string' || requestId.length < 1 ||
      requestId.length > 128 || typeof url !== 'string' ||
      url.length > 65_536 || !Array.isArray(fields) || fields.length > 40 || fields.some(field => !Array.isArray(field) ||
      field.length !== 3 || typeof field[0] !== 'string' || field[0].length > 160 ||
      typeof field[1] !== 'string' || field[1].length > 512 || typeof field[2] !== 'string' || field[2].length > 7)) {
    return undefined;
  }
  try {
    const address = new URL(url);
    if (address.origin.length + address.pathname.length > 8_192) return undefined;
    if (screeningParent) {
      const secrets = requestSecrets(hold.crop.snapshot);
      if (!secrets || !pagePrivacy.safeUrl(url, null, secrets) || pagePrivacy.containsCredential(hold.target.name, secrets)) return undefined;
      const masks = fields.map(([name, value]) =>
        [pagePrivacy.containsCredential(name, secrets), pagePrivacy.containsCredential(value, secrets)]);
      return hold.screenAncestors().then(ancestorsSafe => ancestorsSafe && ownsRequestHold(hold) ? {
        requestId, phase, masks, sourceVisible: Boolean(pagePrivacy.safeUrl(location.origin, null, secrets)), cropProof: hold.crop.id,
      } : undefined);
    }
    if (worker && (!hold.controller || nativeWorkerController() !== hold.controller)) return undefined;
    const binding = JSON.stringify([requestId, url, fields, cooperative, worker]);
    if (phase === 'preview' && !hold.binding) hold.binding = binding;
    else if (hold.binding !== binding) return undefined;
    else if (phase === 'release' && hold.screenStage === 'previewed') hold.screenStage = 'releasing';
    else if (phase === 'final-release' && cooperative && hold.screenStage === 'release-checked') hold.screenStage = 'finalized';
    else if (phase !== 'redisplay' || hold.screenStage !== 'previewed') return undefined;
    // A new credential can be present in the previously captured pixels even
    // when the outgoing fields are public. The capture used this read snapshot.
    if (!hold.crop?.verified) return undefined;
    const secrets = requestSecrets(hold.target.snapshot);
    if (!secrets || !pagePrivacy.safeUrl(url, null, secrets) || !ownsRequestHold(hold)) return undefined;
    const matchesSecret = value => pagePrivacy.containsCredential(value, secrets);
    if (matchesSecret(hold.target.name)) return undefined;
    if (phase === 'redisplay') {
      const item = lemmaPageMap.currentTarget(hold.target.ref, hold.target.snapshot);
      if (!item || pagePrivacy.sensitive(item.node) || !lemmaPageMap.redactionSecrets('map')) return undefined;
      const names = lemmaPageMap.liveNames(secrets);
      let role = lemmaPageMap.roleOf(item.node);
      if (role === 'clickable') role = lemmaPageMap.clickableRole(item, names);
      if (names(item.node, role, false) !== hold.target.name || !ownsRequestHold(hold)) return undefined;
    }
    const masks = fields.map(([name, value, type]) => [
      matchesSecret(name), matchesSecret(value) || type === 'string' && matchesSecret(JSON.parse(value)) ||
        // An opaque text body can declare a credential even if its value was never in the DOM.
        type === 'text' && pagePrivacy.credentialLabel(value),
    ]);
    const sourceVisible = Boolean(pagePrivacy.safeUrl(location.origin, null, secrets));
    if (phase === 'preview') hold.screenStage = 'previewed';
    else if (phase === 'release' && cooperative && masks.every(([name, value]) => !name && !value)) {
      hold.screenStage = 'release-checked';
    }
    return Promise.resolve({ requestId, phase, masks, sourceVisible, cropProof: hold.crop.id });
  } catch { return undefined; }
});

window.addEventListener('pagehide', event => {
  if (!event.isTrusted) return;
  lemmaPageInput.retireFile?.();
  frameInput?.retireFile?.();
});

function connectLemmaPage() {
  // This also runs on a persisted pageshow and on the reconnect timer. Neither may open a native port in a child frame.
  if (!isTopFrame || !shown || lemmaNativePort) return;
  const port = browser.runtime.connectNative('lemma.page_map');
  lemmaNativePort = port;
  const refreshOrigin = () => {
    if (!shown || lemmaNativePort !== port) return;
    try {
      const secrets = lemmaPageMap.redactionSecrets();
      reportOrigin(port, Boolean(secrets && pagePrivacy.safeUrl(location.origin, null, secrets)));
    } catch { reportOrigin(port, false); }
  };
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', refreshOrigin, { once: true });
  } else refreshOrigin();
  document.addEventListener('input', refreshOrigin, true);
  const detached = () => {
    document.removeEventListener('input', refreshOrigin, true);
    if (lemmaNativePort !== port) return;
    releaseDriveSnapshot();
    lemmaPageInput.retireFile?.();
    frameInput?.retireFile?.();
    lemmaPageCapture.clear();
    lemmaPageInput.retire();
    // A verified sender can still screen an assembled form request until its document leaves.
    if (!requestHold?.clicked) forgetRequestHold();
    lemmaNativePort = null;
    if (shown && canRetry) {
      canRetry = false;
      setTimeout(connectLemmaPage, 75);
    }
  };
  port.onDisconnect.addListener(detached);
  port.onMessage.addListener(async message => {
    if (!shown || lemmaNativePort !== port) return;
    if (message?.type === 'close-port') {
      detached();
      port.disconnect();
      return;
    }
    if (!currentPersonalRead(personalRead)) releaseDriveSnapshot();
    if (message?.type === 'drive-snapshot') {
      if (message.snapshot === null) releaseDriveSnapshot();
      else if (candidate && message.snapshot === candidate.snapshot) candidate.decide(message.commit === true);
      return;
    }
    if (!Number.isSafeInteger(message?.request) || message.request < 1) return;
    const { request, operation, options } = message;
    let endRead;
    try {
      const isRead = ['settle-start', 'settle-sample', 'read', 'read-review', 'media-info', 'frame-boxes', 'owner-order'].includes(operation);
      const grant = isRead ? bindPersonalRead(options?.personalRead) : null;
      // A second publication must never queue behind the first and miss its own abort.
      while (framePublication && ['read', 'read-review', 'media-info', 'frame-boxes', 'input-prepare'].includes(operation)) {
        await framePublication;
        if (!shown || lemmaNativePort !== port) return;
      }
      if (isRead) {
        if (!currentPersonalRead(grant)) throw new Error('personal-read-expired');
        endRead = beginMapRead();
      }
      let data, frameRefusal, frameDetail;
      if (operation === 'read') {
        // B48 Part D: the privileged listener query is bound once per document, as the native editor is.
        if (typeof exportFunction === 'function' && typeof globalThis.lemmaNativeListeners !== 'function') {
          await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
        }
        if (typeof exportFunction === 'function' && typeof globalThis.lemmaNativeListeners !== 'function') {
          console.warn('B48: privileged listener query unavailable for map');
        }
        const frameReports = options.scope === 'element' ? [] : await collectFrameReports(grant);
        if (!currentPersonalRead(grant)) throw new Error('personal-read-expired');
        data = await lemmaPageMap.read({ ...options, frameReports,
          personalProof: grant && (() => currentPersonalRead(grant)) });
        if (grant?.ownerTop) lemmaPageMap.retirePersonalReads();
      }
      else if (operation === 'media-info' || operation === 'media-download-proof') {
        if (typeof exportFunction === 'function' && typeof globalThis.lemmaNativeMediaEvidence !== 'function') {
          await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
        }
        data = operation === 'media-info' ? await lemmaPageMap.mediaInfo() :
          await lemmaPageMap.mediaDownloadProof(options.destination);
      }
      else if (operation === 'read-publish') data = await stageDriveSnapshot(options.snapshot);
      else if (operation.startsWith('approved-file-')) {
        const op = operation.slice('approved-file-'.length);
        if (!['probe', 'chunk', 'commit', 'verify', 'retire'].includes(op)) throw new Error('file-operation');
        const remote = op === 'probe' ? options?.frame !== 'top' && options?.frame !== location.origin
          : frameInput?.hasFile?.(options?.ticket);
        data = remote ? await frameInput?.approvedFile(op, options) : await lemmaPageInput.approvedFile(op, options);
      }
      else if (operation === 'read-review') data = await lemmaPageMap.review();
      else if (operation === 'frame-boxes') data = lemmaPageMap.frameBoxes(await collectFrameReports(grant, true));
      else if (operation === 'settle-start') data = lemmaPageSettle.start({ allowOpaque: true }) ? await settleSample(grant) : null;
      else if (operation === 'settle-sample') data = await settleSample(grant);
      else if (operation === 'settle-stop') { lemmaPageSettle.stop(); data = true; }
      else if (operation === 'input-prepare' && lemmaPageMap.hasSnapshot?.(options.snapshot) === false) {
        releaseFrameGesture();
        lemmaPageInput.retire();
        data = { code: 'stale_ref' };
      }
      else if (operation === 'input-prepare' && lemmaPageMap.frameRoute?.(options.ref, options.snapshot)) {
        data = frameInput ? await frameInput.prepare(options) : null;
      }
      else if (operation.startsWith('input-') && frameInput?.owns(operation, options)) {
        data = await frameInput.operate(operation, options, (stage, detail) => {
          frameRefusal = stage;
          frameDetail = detail;
        });
      }
      else if (operation === 'read-validate') data = lemmaPageMap.validateRead(options.snapshot, true);
      else if (operation === 'owner-order') {
        data = grant?.ownerTop === true && currentPersonalRead(grant) ? lemmaPageMap.ownerOrder() : null;
      }
      else if (operation === 'owner-message-focus') {
        data = lemmaPageMap.focusOwnerMessage(options.snapshot, options.ref);
      }
      else if (operation === 'screenshot-mask') data = lemmaPageMap.screenshotMask();
      else if (operation === 'capture-begin') data = options.requestCrop === true ? await beginRequestCrop(options.crop) :
        await lemmaPageCapture.begin(options.crop, options.readSnapshot);
      else if (operation === 'capture-end') data = await endCapture(options.id);
      else if (operation === 'hold-request') {
        const target = options.target;
        const hold = makeRequestHold(options.token, target);
        const child = options.frame === true;
        if (child) {
          hold.frame = true;
          hold.timer = setTimeout(() => forgetRequestHold(hold), requestHoldTimeout);
          hold.screenAncestors = ownsRequestHold(hold) ? await frameInput?.armRequest(target, hold.token, hold.page) : null;
          data = typeof hold.screenAncestors === 'function' && ownsRequestHold(hold);
        } else data = typeof target?.name === 'string' && target.name.length <= 160 &&
          Boolean(lemmaPageMap.currentTarget(target.ref, target.snapshot)) && ownsRequestHold(hold) && Boolean(requestSecrets());
        if (!child && data) {
          hold.timer = setTimeout(() => forgetRequestHold(hold), requestHoldTimeout);
          // Gecko hides service-worker bindings from the add-on's expanded principal.
          if (typeof exportFunction === 'function' && typeof globalThis.lemmaNativeWorkerController !== 'function') {
            await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
          }
          if (ownsRequestHold(hold)) {
            hold.controller = nativeWorkerController();
            data = await browser.runtime.sendMessage({ type: 'lemma-hold-request', token: hold.token, page: hold.page,
              controller: hold.controller });
          }
          data = data === true && ownsRequestHold(hold);
        }
        if (!data) forgetRequestHold(hold);
      } else if (operation.startsWith('input-')) {
        // Any other target ends a frame's gesture: one gesture at a time, in one document.
        if (['input-prepare', 'input-point-prepare', 'input-key-prepare'].includes(operation)) releaseFrameGesture();
        const hold = requestHold;
        if (typeof exportFunction === 'function' &&
            (!globalThis.lemmaNativeWidgetBounds || !globalThis.lemmaNativeInputFence) &&
            (operation === 'input-point-prepare' || operation === 'input-key-prepare')) {
          await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
        }
        if (typeof exportFunction === 'function' &&
            (!globalThis.lemmaNativeWidgetBounds || !globalThis.lemmaNativeInputFence) &&
            (operation === 'input-prepare' || operation === 'input-locate')) {
          await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
        }
        if (operation === 'input-prove' && !await lemmaPageInput.bindNativeEditor(options.ticket)) {
          data = 'sensitive';
        } else data = lemmaPageInput.handle(operation, options, event => {
          if (!shown || lemmaNativePort !== port) return;
          if (event.event === 'request-click') {
            if (!hold?.crop?.verified || hold.clicked || !matchesHeldTarget(hold, event) ||
                !ownsRequestHold(hold) || !requestSecrets()) return;
            hold.clicked = true;
            void browser.runtime.sendMessage({ type: 'lemma-request-click', token: hold.token, page: hold.page, time: event.time })
              .catch(() => {});
          } else postPageMessage(port, { ...event, document: location.href });
        });
        if (operation === 'input-key-prepare' && data?.frameNode) {
          // The focus is inside a cross-origin frame: that frame's own script proves the focused element and answers.
          if (data.code === 'unreadable_frame' && frameInput) {
            const routed = await frameInput.prepareFocused(data.frameNode, options, refusal => { data = refusal; });
            if (routed) data = routed;
          }
        }
        if (operation === 'input-point-prepare' && data?.frameNode && frameInput) {
          data = await frameInput.preparePoint(data.frameNode, options) ?? data;
        }
        if ((operation === 'input-point-prepare' || operation === 'input-key-prepare') && data?.frameNode) {
          // The point or the focus is in a cross-origin frame. Say which origin the browser itself holds there.
          data = { ...(data.code ? { code: data.code } : { unresolved: true }), frameOrigin: await frameOriginOf(data.frameNode) };
        }
        if (operation === 'input-validate' && data && !data.already) {
          // Give Gecko a paint after the embedded hit-test surfaces were disabled.
          await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
          data = await lemmaPageInput.fenceEmbeddedInput(options.ticket) ? lemmaPageInput.handle('input-hit', options) : null;
        }
        if (data?.rect && data.view && globalThis.lemmaNativeWidgetBounds) {
          const projected = globalThis.lemmaNativeWidgetBounds(...data.rect);
          if (projected) data.widget = JSON.parse(projected);
        }
        if (operation === 'input-origins') reportOrigin(port, data?.source === true);
        else if (operation === 'input-prepare' || operation === 'input-hit' || operation === 'input-validate' ||
            operation === 'input-point-prepare' || operation === 'input-key-prepare') {
          reportOrigin(port, Boolean(data?.displaySource));
        } else if (operation === 'input-effect' || operation === 'input-commit') {
          refreshOrigin();
        }
      }
      else return;
      if (isRead && !currentPersonalRead(grant)) throw new Error('personal-read-expired');
      const captureReason = operation === 'capture-end' && data === false ? lemmaPageCapture.endReason(options.id) :
        operation === 'capture-begin' && !data ? lemmaPageCapture.beginReason() : undefined;
      if (operation === 'read' && !data) console.warn('B48: top map read returned no data');
      if (operation === 'read-validate' && !data) console.warn('B48: map snapshot validation failed');
      if (operation === 'capture-begin' && !data) console.warn('B48: capture begin returned no mask plan');
      if (operation === 'capture-end' && data === false) console.warn('B48: capture end proof rejected:', captureReason);
      if (['input-prepare', 'input-validate', 'input-hit', 'input-prove', 'input-commit', 'input-effect'].includes(operation) &&
          (data == null || data === false || data === 'sensitive')) console.warn('B48: input proof refused:', operation);
      if (shown && lemmaNativePort === port) postPageMessage(port, { request, ok: true, data, captureReason, frameRefusal, frameDetail,
        document: location.href });
      else console.warn('B48: native reply dropped: document hidden or port replaced');
    } catch {
      console.warn('B48: native request handler failed before reply');
      if (shown && lemmaNativePort === port) postPageMessage(port, { request, ok: false, document: location.href });
    } finally {
      endRead?.();
    }
  });
}

window.addEventListener('pagehide', event => {
  if (!event.isTrusted) return;
  shown = false;
  lemmaPageMap.retire();
  lemmaPageCapture.clear();
  lemmaPageInput.retire();
  forgetRequestHold();
  const port = lemmaNativePort;
  lemmaNativePort = null;
  port?.disconnect();
});

window.addEventListener('pageshow', event => {
  if (!event.isTrusted || !event.persisted) return;
  shown = true;
  canRetry = true;
  connectLemmaPage();
});

function stopCompanionCapture(reason = 'retired') {
  pendingCompanionBegin = null;
  const capture = companionCapture;
  companionCapture = null;
  capture?.listeners.abort();
  capture?.mutations.disconnect();
  try { capture?.unpaint?.('release'); } catch { /* A departed document already removed the cover. */ }
  if (capture) {
    capture.reason = reason;
    retiredCompanionProof = { id: capture.id, reason };
    cancelAnimationFrame(capture.sample);
    clearTimeout(capture.timeout);
  }
  return capture;
}

async function beginCompanionCapture(options, refuse) {
  stopCompanionCapture();
  if (document.visibilityState !== 'visible' || !document.documentElement) return refuse('document');
  // A picker can close and reopen before the previous request's layout frames arrive.
  const ticket = Symbol();
  pendingCompanionBegin = ticket;
  if (typeof globalThis.lemmaNativeCompanionCover !== 'function') {
    await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }).catch(() => false);
  }
  const cover = globalThis.lemmaNativeCompanionCover;
  if (typeof cover !== 'function') return refuse('cover-unavailable');
  // Read layout after the native picker has left the content viewport.
  await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  if (pendingCompanionBegin !== ticket) return refuse('retired');
  pendingCompanionBegin = null;
  if (location.href !== options.address || document.visibilityState !== 'visible') return refuse('document');
  const plan = lemmaPageMap.companionPlan(options);
  if (!plan) return refuse('plan');
  const { width, height, pageLeft, pageTop, scale } = plan.view;
  if (width < 24 || height < 24 || !Number.isFinite(scale) || scale <= 0) return refuse('viewport');
  const padding = Math.max(2, Math.ceil(3 / scale));
  const opaque = plan.rectangles.map(([x, y, right, bottom]) => [
    Math.max(0, Math.floor(x) - padding), Math.max(0, Math.floor(y) - padding),
    Math.min(width, Math.ceil(right) + padding),
    Math.min(height, Math.ceil(bottom) + padding),
  ]).filter(([x, y, right, bottom]) => right > x && bottom > y);
  // Corners at opposite edges bind both axes of the document-to-pixel projection.
  // The Android encoder covers these four small witnesses before encoding.
  const random = crypto.getRandomValues(new Uint8Array(12));
  const witnesses = Array.from({ length: 4 }, (_, index) => {
    const left = index % 2 ? Math.floor(width) - 10 : 2;
    const top = index >= 2 ? Math.floor(height) - 10 : 2;
    const color = '#' + Array.from(random.subarray(index * 3, index * 3 + 3), byte =>
      (32 + byte % 192).toString(16).padStart(2, '0')).join('');
    return [left, top, left + 8, top + 8, color];
  });
  const listeners = new AbortController();
  const retire = reason => {
    if (companionCapture === capture) stopCompanionCapture(reason);
  };
  const changes = new MutationObserver(() => retire('mutated'));
  const capture = { id: crypto.randomUUID(), plan, listeners, mutations: changes };
  const pending = [document.documentElement];
  let inspected = 0;
  while (pending.length) {
    const root = pending.pop();
    changes.observe(root, { subtree: true, childList: true, characterData: true, attributes: true });
    for (const node of root.querySelectorAll('*')) {
      if (++inspected > 12000) {
        changes.disconnect();
        return refuse('node-limit');
      }
      const shadow = pagePrivacy.shadowTree(node);
      if (shadow) pending.push(shadow);
      if (node.matches('iframe,frame') && node.contentDocument?.documentElement) pending.push(node.contentDocument.documentElement);
    }
  }
  const eventOptions = { capture: true, signal: listeners.signal };
  const retireOnEvent = () => retire('event');
  for (const type of ['scroll','resize','focusin','focusout','input','change','visibilitychange','transitionrun','animationstart','load',
    'pointerdown','touchmove','keydown']) {
    window.addEventListener(type, retireOnEvent, eventOptions);
  }
  for (const type of ['scroll','resize']) visualViewport.addEventListener(type, retireOnEvent, eventOptions);
  const initialPlan = JSON.stringify(plan);
  const unchanged = () => companionCapture === capture && JSON.stringify(lemmaPageMap.companionPlan(options)) === initialPlan;
  const sample = () => {
    if (!unchanged()) retire('layout');
    else capture.sample = requestAnimationFrame(sample);
  };
  capture.unchanged = unchanged;
  const regions = [...opaque.map(rect => [...rect, '#000000']), ...witnesses];
  capture.unpaint = cover(JSON.stringify({ width, height, pageLeft, pageTop, regions }));
  companionCapture = capture;
  if (typeof capture.unpaint !== 'function') {
    stopCompanionCapture('cover-insert');
    return refuse('cover-insert');
  }
  capture.timeout = setTimeout(() => retire(capture.awaitingPaint ? 'paint-pending' : 'timeout'), 2500);
  capture.sample = requestAnimationFrame(sample);
  await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  while (!capture.reason && unchanged()) {
    const sealed = capture.unpaint('seal');
    if (sealed === true) {
      capture.awaitingPaint = false;
      return { ...plan, opaque, witnesses, proof: capture.id };
    }
    if (sealed !== 'pending') {
      retire('seal');
      return refuse('seal');
    }
    capture.awaitingPaint = true;
    await new Promise(resolve => requestAnimationFrame(resolve));
  }
  const reason = capture.reason ?? 'layout';
  retire(reason);
  return refuse(reason);
}

function endCompanionCapture(proof, refuse) {
  const capture = companionCapture;
  if (!capture || capture.id !== proof) {
    return refuse(retiredCompanionProof && retiredCompanionProof.id === proof ? retiredCompanionProof.reason : 'retired');
  }
  let reason;
  if (capture.mutations.takeRecords().length) reason = 'mutated';
  else if (!capture.unchanged()) reason = 'layout';
  else if (!capture.unpaint('verify')) reason = 'transaction';
  let counters;
  if (reason === 'transaction') {
    try {
      const values = JSON.parse(capture.unpaint('counters'));
      if (Array.isArray(values) && values.length === 10 && values.every(n => Number.isSafeInteger(n) && n >= 0)) counters = values;
    } catch { /* Diagnostics cannot change a refusal. */ }
  }
  stopCompanionCapture(reason);
  return reason ? refuse(reason, counters) : true;
}

function connectCompanion(retries = 8) {
  if (!shown || companionPort) return;
  const port = browser.runtime.connectNative('lemma.companion');
  companionPort = port;
  const detached = () => {
    if (companionPort !== port) return;
    companionPort = null;
    stopCompanionCapture();
    if (retries > 0) setTimeout(() => connectCompanion(retries - 1), 350);
  };
  port.onDisconnect.addListener(detached);
  port.onMessage.addListener(async message => {
    if (companionPort === port && message?.type === 'close-port') {
      detached();
      port.disconnect();
      return;
    }
    const { request, operation, options } = message ?? {};
    if (!shown || companionPort !== port || !Number.isSafeInteger(request) || request < 1 ||
        !options || options.address !== location.href) return;
    const root = document.documentElement;
    const isCapture = operation === 'begin' || operation === 'end';
    let captureFailure, captureCounters;
    const refuse = (reason, counters) => {
      console.warn('B48: Companion capture refused:', reason);
      captureFailure = reason;
      captureCounters = counters;
      return operation === 'end' ? false : null;
    };
    try {
      if (typeof lemmaFillFields !== 'undefined') {
        lemmaFillFields.enableDetection();
        if (!lemmaFillFields.hasProof()) {
          if (isCapture) captureFailure = 'classifier';
          throw new Error('redaction-unavailable');
        }
      }
      let data;
      switch (operation) {
        case 'guide-map': data = lemmaPageMap.guideMap(); break;
        case 'guide-proof': case 'guide-locate': case 'guide-edit': case 'guide-stop': data = lemmaPageMap.guideStep(operation, options); break;
        case 'label': {
          const secrets = lemmaPageMap.companionSecrets('map');
          data = secrets && lemmaPageMap.companionLabels(secrets);
          break;
        }
        case 'selection': data = lemmaPageMap.companionSelection(options.text); break;
        case 'page': {
          while (framePublication) await framePublication;
          if (!shown || companionPort !== port || document.documentElement !== root || options.address !== location.href) return;
          const endRead = beginMapRead();
          try { data = await lemmaPageMap.companionMap(options.visible === true); } finally { endRead(); }
          break;
        }
        case 'picker': data = lemmaPageMap.companionPicker(options.kind, options.source); break;
        case 'target': data = lemmaPageMap.companionDetails(options.id, options.media); break;
        case 'begin': data = await beginCompanionCapture(options, refuse); break;
        case 'end': data = endCompanionCapture(options.proof, refuse); break;
        case 'reveal': data = await lemmaPageMap.companionReveal(options.id); break;
        default: return;
      }
      if (shown && companionPort === port && document.documentElement === root && options.address === location.href) {
        postPageMessage(port, { request, data, captureFailure, captureCounters, address: location.href });
      } else if (isCapture) console.warn('B48: Companion capture reply dropped: document or port changed');
    } catch {
      if (isCapture) {
        captureFailure ??= 'capture-error';
        console.warn('B48: Companion capture failed:', captureFailure);
      }
      if (shown && companionPort === port) postPageMessage(port, { request, data: null, captureFailure, address: location.href });
    }
  });
}

if (isTopFrame) connectLemmaPage();
if (!isTopFrame) connectFrame();
if (isTopFrame && typeof lemmaPageMap.companionMap === 'function') {
  window.addEventListener('pagehide', event => {
    if (!event.isTrusted) return;
    stopCompanionCapture();
    const port = companionPort;
    companionPort = null;
    port?.disconnect();
  });
  window.addEventListener('pageshow', event => {
    if (event.isTrusted && event.persisted) connectCompanion();
  });
  connectCompanion();
  document.addEventListener('selectionchange', event => {
    if (event.isTrusted && shown) lemmaPageMap.rememberCompanionSelection();
  });
}

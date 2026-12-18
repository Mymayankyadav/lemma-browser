// SPDX-License-Identifier: MPL-2.0

// B48 Parts C and E · the extension's background half of frame identity and page settlement.
//
// Frame identity is whatever the browser itself reports for a runtime port: the tab, `sender.frameId` and
// `sender.url` of the content script that connected. Nothing here trusts iframe.src, a page postMessage or a
// field a frame supplies about itself. The top document binds an iframe element to its frame id with
// `browser.runtime.getFrameId(element)`; this hub only maps that id to what the browser said about that port.
//
// It also counts requests in flight per tab with a non-blocking webRequest listener, for page settlement.
function installFrameHub(api) {
  const FRAME_DEADLINE_MS = 300;
  // A routed input operation waits for the frame's own proof work (a paint, a native fence). The step has its own
  // 2.5 s gesture budget in the host; this bound only stops a lost reply from outliving it.
  const INPUT_DEADLINE_MS = 3000;
  // The only page event a frame may send up. Anything else a frame says is dropped.
  const FRAME_EVENTS = new Set(['editor-invalidated']);
  const MAX_FRAMES = 16;
  const MAX_DEPTH = 4;
  const tabs = new Map();
  const traffic = new Map();

  function frames(tab) {
    if (!tabs.has(tab)) tabs.set(tab, new Map());
    return tabs.get(tab);
  }

  function webOrigin(url) {
    try {
      const parsed = new URL(url);
      return parsed.protocol === 'https:' || parsed.protocol === 'http:' ? parsed.origin : null;
    } catch { return null; }
  }

  function ask(frame, op, options, deadline = FRAME_DEADLINE_MS) {
    return new Promise(resolve => {
      const request = ++frame.sequence;
      const timer = setTimeout(() => {
        frame.pending.delete(request);
        resolve(null);
      }, deadline);
      frame.pending.set(request, reply => {
        clearTimeout(timer);
        resolve(reply);
      });
      try { frame.port.postMessage({ request, op, options }); } catch {
        clearTimeout(timer);
        frame.pending.delete(request);
        resolve(null);
      }
    });
  }

  function retire(frame) {
    for (const done of frame.pending.values()) done(null);
    frame.pending.clear();
  }

  async function readFrame(tab, id, op, options, deadline, visited, depth) {
    const frame = tabs.get(tab)?.get(id);
    const unreadable = { frameId: id, origin: frame?.origin ?? null, reply: null };
    if (!frame || !frame.origin || visited.has(id) || visited.size >= MAX_FRAMES || depth > MAX_DEPTH) return unreadable;
    visited.add(id);
    const remaining = deadline - Date.now();
    const reply = remaining > 0 ? await ask(frame, op, options, remaining) : null;
    if (reply?.ok !== true || typeof reply.documentId !== 'string' || tabs.get(tab)?.get(id) !== frame) return unreadable;
    const edges = Array.isArray(reply.data?.embeddings) ? reply.data.embeddings.slice(0, MAX_FRAMES) : [];
    const children = await Promise.all(edges.flatMap(edge => {
      if (!/^e[1-9][0-9]{0,10}$/.test(edge?.ref) || !Number.isInteger(edge.frameId) || edge.frameId <= 0 ||
          edges.some(other => other !== edge && (other?.ref === edge.ref || other?.frameId === edge.frameId))) return [];
      return [readFrame(tab, edge.frameId, op, options, deadline, visited, depth + 1).then(child =>
        ({ ...child, ref: edge.ref, box: edge.box, clip: edge.clip }))];
    }));
    if (tabs.get(tab)?.get(id) !== frame) return unreadable;
    return { frameId: id, origin: frame.origin, documentId: reply.documentId, reply: reply.data, children };
  }

  async function settleFrame(tab, id, deadline, visited, depth) {
    const frame = tabs.get(tab)?.get(id);
    const remaining = deadline - Date.now();
    if (!frame || !Number.isInteger(id) || id <= 0 || visited.has(id) ||
        visited.size >= MAX_FRAMES || depth > MAX_DEPTH || remaining <= 0) return null;
    visited.add(id);
    const reply = await ask(frame, 'settle', {}, remaining);
    const revision = reply?.data?.mutationRevision;
    const children = reply?.data?.frames ?? [];
    if (reply?.ok !== true || typeof reply.documentId !== 'string' || !Number.isSafeInteger(revision) ||
        !Array.isArray(children) || children.length > MAX_FRAMES) return null;
    const nested = await Promise.all(children.map(child => settleFrame(tab, child, deadline, visited, depth + 1)));
    if (nested.some(value => value === null) || tabs.get(tab)?.get(id) !== frame) return null;
    const proof = JSON.stringify([id, reply.documentId, revision, nested]);
    let hash = 0x811c9dc5;
    for (let index = 0; index < proof.length; index++) hash = Math.imul(hash ^ proof.charCodeAt(index), 0x01000193) >>> 0;
    return hash;
  }

  api.runtime.onConnect.addListener(port => {
    if (port.name !== 'lemma-frame') return;
    const tab = port.sender?.tab?.id;
    const id = port.sender?.frameId;
    const url = port.sender?.url;
    // Only a sub-frame of a real tab, from this extension's own content script.
    if (!Number.isInteger(tab) || tab < 0 || !Number.isInteger(id) || id <= 0 || typeof url !== 'string' ||
        port.sender.id !== api.runtime.id) {
      port.disconnect();
      return;
    }
    const frame = { port, url, origin: webOrigin(url), pending: new Map(), sequence: 0 };
    const replaced = tabs.get(tab)?.get(id);
    if (replaced) retire(replaced);
    frames(tab).set(id, frame);
    port.onMessage.addListener(message => {
      if (tabs.get(tab)?.get(id) !== frame) return;
      if (message?.request === undefined && FRAME_EVENTS.has(message?.event?.event) && typeof message.documentId === 'string') {
        // A page event of a frame's gesture goes to the top document, which checks it against its live route.
        void api.tabs.sendMessage(tab, { type: 'lemma-frame-event', frameId: id, documentId: message.documentId,
          event: { event: message.event.event, ticket: message.event.ticket } }, { frameId: 0 }).catch(() => {});
        return;
      }
      const done = frame.pending.get(message?.request);
      if (!done) return;
      frame.pending.delete(message.request);
      done(message);
    });
    port.onDisconnect.addListener(() => {
      retire(frame);
      const live = tabs.get(tab);
      if (live?.get(id) === frame) live.delete(id);
      if (live?.size === 0) tabs.delete(tab);
    });
  });

  // ---- request counting for settlement
  function counters(tab) {
    if (!traffic.has(tab)) traffic.set(tab, { open: new Set(), revision: 0 });
    return traffic.get(tab);
  }

  function opened(details) {
    if (!Number.isInteger(details.tabId) || details.tabId < 0) return;
    const state = counters(details.tabId);
    state.open.add(details.requestId);
    state.revision++;
  }

  function closed(details) {
    const state = traffic.get(details.tabId);
    if (!state) return;
    state.open.delete(details.requestId);
    state.revision++;
  }

  if (api.webRequest) {
    const filter = { urls: ['http://*/*', 'https://*/*'] };
    api.webRequest.onBeforeRequest.addListener(opened, filter);
    api.webRequest.onCompleted.addListener(closed, filter);
    api.webRequest.onErrorOccurred.addListener(closed, filter);
  }
  if (api.tabs?.onRemoved) api.tabs.onRemoved.addListener(tab => {
    for (const frame of tabs.get(tab)?.values() ?? []) retire(frame);
    tabs.delete(tab);
    traffic.delete(tab);
  });

  api.runtime.onMessage.addListener((message, sender) => {
    const tab = sender.tab?.id;
    // Everything below is for the top document of a tab, from this extension's own content script.
    if (!message || sender.id !== api.runtime.id || sender.frameId !== 0 || !Number.isInteger(tab) || tab < 0) return undefined;
    if (message.type === 'lemma-frame-read') {
      // Ask the named frames for their own map. Every frame the browser knows is reported with its authenticated
      // origin, answered or not, so an unreadable frame can still be black in a screenshot.
      const ids = Array.isArray(message.frames) ? [...new Set(message.frames.filter(id => Number.isInteger(id) && id > 0))].slice(0, MAX_FRAMES) : [];
      const op = message.op ?? 'read';
      if (op !== 'read' && op !== 'content') return Promise.resolve({ frames: [] });
      const deadline = Date.now() + FRAME_DEADLINE_MS;
      const visited = new Set();
      return Promise.all(ids.map(id => readFrame(tab, id, op, message.options ?? {}, deadline, visited, 1)))
        .then(list => ({ frames: list }));
    }
    if (message.type === 'lemma-frame-publication') {
      const { frameId, origin, documentId, snapshot, release } = message;
      const frame = Number.isInteger(frameId) && frameId > 0 ? tabs.get(tab)?.get(frameId) : null;
      if (!frame || !frame.origin || frame.origin !== origin || typeof documentId !== 'string' ||
          typeof snapshot !== 'string' || typeof release !== 'boolean') return Promise.resolve(false);
      return ask(frame, 'publication', { documentId, snapshot, release }).then(reply =>
        reply?.ok === true && reply.documentId === documentId && reply.data === true && tabs.get(tab)?.get(frameId) === frame);
    }
    if (message.type === 'lemma-frame-input') {
      // Input into a cross-origin frame is the frame's own script's work. It is accepted only for the exact frame,
      // origin and document the top document routed to, and the answer names the same three.
      const frame = Number.isInteger(message.frameId) && message.frameId > 0 ? tabs.get(tab)?.get(message.frameId) : null;
      // A focused or point prepare names the frame the top actually hit, and learns its current origin and document here.
      const learning = (message.operation === 'input-key-prepare' || message.operation === 'input-point-prepare') &&
        message.origin === null && message.documentId === null;
      if (!frame || frame.origin === null || typeof message.operation !== 'string' || !message.operation.startsWith('input-') ||
          !learning && (frame.origin !== message.origin || typeof message.documentId !== 'string')) {
        return Promise.resolve({ ok: false });
      }
      return ask(frame, 'input', { operation: message.operation, options: message.options ?? {}, documentId: message.documentId },
        INPUT_DEADLINE_MS)
        .then(reply => reply?.ok === true && typeof reply.documentId === 'string' &&
          (learning || reply.documentId === message.documentId) && tabs.get(tab)?.get(message.frameId) === frame
          ? { ok: true, data: reply.data ?? null, origin: frame.origin, documentId: reply.documentId } : { ok: false });
    }
    if (message.type === 'lemma-frame-origin') {
      const frame = Number.isInteger(message.frameId) ? tabs.get(tab)?.get(message.frameId) : null;
      return Promise.resolve({ origin: frame?.origin ?? null });
    }
    if (message.type === 'lemma-settle-sample') {
      const state = counters(tab);
      const ids = Array.isArray(message.frames) ? message.frames.filter(id => Number.isInteger(id) && id > 0).slice(0, 16) : [];
      const deadline = Date.now() + FRAME_DEADLINE_MS;
      const visited = new Set();
      return Promise.all(ids.map(id => settleFrame(tab, id, deadline, visited, 1))).then(revisions => ({
        inFlight: state.open.size, revision: state.revision,
        // null when any named frame did not answer: DOM quiet in the frames is then unproved.
        frames: revisions.every(value => value !== null) ? revisions : null,
      }));
    }
    return undefined;
  });
}

if (typeof browser !== 'undefined') installFrameHub(browser);

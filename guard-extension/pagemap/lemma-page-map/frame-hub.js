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
      const done = reply => {
        clearTimeout(timer);
        resolve(reply);
      };
      // A commit in transit is not an assignment permit. Only its destination may
      // consume this check, once, while the original request is still pending.
      if (op === 'approved-file' && options.operation === 'commit') {
        done.file = { ticket: options.options?.ticket, documentId: options.documentId };
      }
      frame.pending.set(request, done);
      try { frame.port.postMessage({ request, op, options }); } catch {
        clearTimeout(timer);
        frame.pending.delete(request);
        resolve(null);
      }
    });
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
    frames(tab).set(id, frame);
    port.onMessage.addListener(message => {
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
      if (frames(tab).get(id) === frame) frames(tab).delete(id);
      if (!frames(tab).size) tabs.delete(tab);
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
  if (api.tabs?.onRemoved) api.tabs.onRemoved.addListener(tab => { tabs.delete(tab); traffic.delete(tab); });

  function soleFileRoute(tab, frame, origin) {
    return frame && origin?.startsWith('https://') && frame.origin === origin &&
      ![...frames(tab).values()].some(other => other !== frame && other.origin === origin);
  }

  api.runtime.onMessage.addListener((message, sender) => {
    const tab = sender.tab?.id;
    if (message?.type === 'lemma-frame-file-consume') {
      if (sender.id !== api.runtime.id || !Number.isInteger(tab) || tab < 0 ||
          !Number.isInteger(sender.frameId) || sender.frameId <= 0) return undefined;
      const frame = tabs.get(tab)?.get(sender.frameId);
      const pending = frame?.pending.get(message.request);
      const proof = pending?.file;
      if (!proof || !proof.ticket || proof.ticket !== message.ticket ||
          proof.documentId !== message.documentId) return Promise.resolve(false);
      delete pending.file;
      return Promise.resolve(Boolean(soleFileRoute(tab, frame, webOrigin(sender.url))));
    }
    // Everything below is for the top document of a tab, from this extension's own content script.
    if (!message || sender.id !== api.runtime.id || sender.frameId !== 0 || !Number.isInteger(tab) || tab < 0) return undefined;
    if (message.type === 'lemma-frame-read') {
      // Ask the named frames for their own map. Every frame the browser knows is reported with its authenticated
      // origin, answered or not, so an unreadable frame can still be black in a screenshot.
      const ids = Array.isArray(message.frames) ? message.frames.filter(id => Number.isInteger(id) && id > 0).slice(0, 16) : [];
      return Promise.all(ids.map(async id => {
        const frame = frames(tab).get(id);
        if (!frame) return { frameId: id, url: null, origin: null, reply: null };
        const reply = ['none', 'publication', 'approved-file'].includes(message.op) ? null : await ask(frame, message.op ?? 'read', message.options ?? {});
        return { frameId: id, url: frame.url, origin: frame.origin, documentId: reply?.documentId ?? null,
          reply: reply?.ok === true ? reply.data : null };
      })).then(list => ({ frames: list }));
    }
    if (message.type === 'lemma-frame-publication') {
      const { frameId, origin, documentId, snapshot, release } = message;
      const frame = Number.isInteger(frameId) && frameId > 0 ? frames(tab).get(frameId) : null;
      if (!frame || !frame.origin || frame.origin !== origin || typeof documentId !== 'string' ||
          typeof snapshot !== 'string' || typeof release !== 'boolean') return Promise.resolve(false);
      return ask(frame, 'publication', { documentId, snapshot, release }).then(reply =>
        reply?.ok === true && reply.documentId === documentId && reply.data === true && frames(tab).get(frameId) === frame);
    }
    if (message.type === 'lemma-frame-file-local') {
      // The top script can inspect a same-origin document synchronously. Still
      // require the browser to authenticate its embedding and the unique route.
      const frame = tabs.get(tab)?.get(message.frameId);
      const origin = webOrigin(sender.url);
      return Promise.resolve(Boolean(origin && origin === message.origin && soleFileRoute(tab, frame, origin)));
    }
    if (message.type === 'lemma-frame-file') {
      const { frameId, documentId, origin, operation, options } = message;
      const frame = Number.isInteger(frameId) && frameId > 0 ? frames(tab).get(frameId) : null;
      // A proposal names a child origin, not a caller-chosen frame id. Include siblings with no file fields.
      // Retiring the exact old ticket must remain possible if another frame appeared during the operation.
      const unique = () => operation === 'retire' || soleFileRoute(tab, frame, origin);
      if (!frame || frame.origin !== origin || !origin?.startsWith('https://') || !unique() ||
          typeof documentId !== 'string' || !documentId ||
          !['probe', 'chunk', 'commit', 'verify', 'retire'].includes(operation)) return Promise.resolve({ ok: false });
      return ask(frame, 'approved-file', { operation, documentId, options }, INPUT_DEADLINE_MS).then(reply =>
        reply?.ok === true && reply.documentId === documentId && frames(tab).get(frameId) === frame &&
          (unique() || operation === 'commit' && reply.data?.assigned === false)
          ? { ok: true, data: reply.data, origin, documentId } : { ok: false });
    }
    if (message.type === 'lemma-frame-input') {
      // Input into a cross-origin frame is the frame's own script's work. It is accepted only for the exact frame,
      // origin and document the top document routed to, and the answer names the same three.
      const frame = Number.isInteger(message.frameId) && message.frameId > 0 ? frames(tab).get(message.frameId) : null;
      // The one operation that has no earlier map to name its frame is the focused-element prepare (a key or typing
      // into whichever frame holds focus): it names the frame by id only, and learns the origin and document here.
      const learning = message.operation === 'input-key-prepare' && message.origin === null && message.documentId === null;
      if (!frame || frame.origin === null || typeof message.operation !== 'string' || !message.operation.startsWith('input-') ||
          !learning && (frame.origin !== message.origin || typeof message.documentId !== 'string')) {
        return Promise.resolve({ ok: false });
      }
      return ask(frame, 'input', { operation: message.operation, options: message.options ?? {}, documentId: message.documentId },
        INPUT_DEADLINE_MS)
        .then(reply => reply?.ok === true && typeof reply.documentId === 'string' &&
          (learning || reply.documentId === message.documentId) && frames(tab).get(message.frameId) === frame
          ? { ok: true, data: reply.data ?? null, origin: frame.origin, documentId: reply.documentId } : { ok: false });
    }
    if (message.type === 'lemma-frame-origin') {
      const frame = Number.isInteger(message.frameId) ? frames(tab).get(message.frameId) : null;
      return Promise.resolve({ origin: frame?.origin ?? null });
    }
    if (message.type === 'lemma-settle-sample') {
      const state = counters(tab);
      const ids = Array.isArray(message.frames) ? message.frames.filter(id => Number.isInteger(id) && id > 0).slice(0, 16) : [];
      return Promise.all(ids.map(async id => {
        const frame = frames(tab).get(id);
        const reply = frame ? await ask(frame, 'settle', {}) : null;
        return reply?.ok === true && Number.isFinite(reply.data?.mutationRevision) ? reply.data.mutationRevision : null;
      })).then(revisions => ({
        inFlight: state.open.size, revision: state.revision,
        // null when any named frame did not answer: DOM quiet in the frames is then unproved.
        frames: revisions.every(value => value !== null) ? revisions : null,
      }));
    }
    return undefined;
  });
}

if (typeof browser !== 'undefined') installFrameHub(browser);

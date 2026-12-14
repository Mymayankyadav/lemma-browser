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

  function ask(frame, op, options) {
    return new Promise(resolve => {
      const request = ++frame.sequence;
      const timer = setTimeout(() => {
        frame.pending.delete(request);
        resolve(null);
      }, FRAME_DEADLINE_MS);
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

  api.runtime.onMessage.addListener((message, sender) => {
    const tab = sender.tab?.id;
    // Everything below is for the top document of a tab, from this extension's own content script.
    if (!message || sender.id !== api.runtime.id || sender.frameId !== 0 || !Number.isInteger(tab) || tab < 0) return undefined;
    if (message.type === 'lemma-frame-read') {
      // Ask the named frames for their own map. Every frame the browser knows is reported with its authenticated
      // origin, answered or not, so an unreadable frame can still be black in a screenshot.
      const ids = Array.isArray(message.frames) ? message.frames.filter(id => Number.isInteger(id) && id > 0).slice(0, 16) : [];
      return Promise.all(ids.map(async id => {
        const frame = frames(tab).get(id);
        if (!frame) return { frameId: id, url: null, origin: null, reply: null };
        const reply = message.op === 'none' ? null : await ask(frame, message.op ?? 'read', message.options ?? {});
        return { frameId: id, url: frame.url, origin: frame.origin, documentId: reply?.documentId ?? null,
          reply: reply?.ok === true ? reply.data : null };
      })).then(list => ({ frames: list }));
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

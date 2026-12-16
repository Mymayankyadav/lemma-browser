// SPDX-License-Identifier: MPL-2.0

function installInputBoundaryRegistry(api) {
  const tabs = new Map();

  function tabState(id) {
    if (!tabs.has(id)) tabs.set(id, { frames: new Map(), lease: null });
    return tabs.get(id);
  }

  function notify(frame, blocked, token, blockKeys = false) {
    try { frame.port.postMessage({ blocked, token, ...(blockKeys ? { blockKeys: true } : {}) }); }
    catch { /* Unacknowledged frames keep the lease closed. */ }
  }

  function release(tab, state, token) {
    const lease = state.lease;
    if (!lease || lease.token !== token) return;
    state.lease = null;
    clearTimeout(lease.timeout);
    lease.resolve(false);
    for (const frame of state.frames.values()) notify(frame, false, null);
    if (!state.frames.size) tabs.delete(tab);
  }

  api.runtime.onConnect.addListener(port => {
    if (port.name !== 'lemma-input-boundary') return;
    const tab = port.sender?.tab?.id;
    const id = port.sender?.frameId;
    if (!Number.isInteger(tab) || tab < 0 || !Number.isInteger(id) || id <= 0) return;
    const state = tabState(tab);
    const frame = { port, relay: false };
    state.frames.set(id, frame);
    port.onMessage.addListener(message => {
      if (message?.type === 'ready') frame.relay = message.relay === true;
      const lease = state.lease;
      if (message?.type === 'locked' && lease?.token === message.token && lease.pending.delete(frame) && !lease.pending.size) {
        lease.resolve(true);
      }
    });
    port.onDisconnect.addListener(() => {
      if (state.frames.get(id) === frame) state.frames.delete(id);
      const lease = state.lease;
      if (lease?.destination === frame) lease.resolve(false);
      else if (lease?.pending.delete(frame) && !lease.pending.size) lease.resolve(true);
      if (!lease && !state.frames.size) tabs.delete(tab);
    });
    // A new document starts locked. It cannot inherit a departing frame's grant.
    notify(frame, Boolean(state.lease), null, state.lease?.keys);
  });

  api.runtime.onMessage.addListener((message, sender) => {
    if (message?.type === 'lemma-bind-native-editor') {
      const tab = sender.tab?.id;
      // B48 Part E: a frame binds only itself, by the frame id the browser reports for its sender.
      if (sender.id !== api.runtime.id || !Number.isInteger(sender.frameId) || sender.frameId < 0 ||
          !Number.isInteger(tab) || tab < 0) {
        return Promise.resolve(false);
      }
      return api.lemmaNativeEditor?.bind(tab, sender.frameId).catch(() => false) ?? Promise.resolve(false);
    }
    if (!['lemma-input-fence', 'lemma-input-release'].includes(message?.type)) return undefined;
    const tab = sender.tab?.id;
    if (!Number.isInteger(tab) || tab < 0 || sender.frameId !== 0 || typeof message.token !== 'string') {
      return Promise.resolve(false);
    }
    if (message.type === 'lemma-input-release') {
      const state = tabs.get(tab);
      if (state) release(tab, state, message.token);
      return Promise.resolve(true);
    }
    const state = tabState(tab);
    const route = message.frames;
    // B48 Part E: `own` names a cross-origin frame that judges its own events. It needs no relay into the top
    // document, but it must be one registered frame, alone, and it must be that frame (not the top) that is unlocked.
    const own = message.own === true;
    if (own && (!Array.isArray(route) || route.length !== 1 || !Number.isInteger(route[0]) || route[0] <= 0 ||
        state.lease || !state.frames.has(route[0]))) {
      if (!state.lease && !state.frames.size) tabs.delete(tab);
      return Promise.resolve(false);
    }
    if (state.lease || !Array.isArray(route) || !own && route.some(id => !state.frames.get(id)?.relay)) {
      if (!state.lease && !state.frames.size) tabs.delete(tab);
      return Promise.resolve(false);
    }
    return new Promise(resolve => {
      const token = message.token;
      const destination = state.frames.get(route.at(-1));
      const pending = new Set(state.frames.values());
      const timeout = setTimeout(() => release(tab, state, token), 6_000);
      const keys = own && message.keys === true;
      state.lease = { token, destination, pending, resolve, timeout, keys };
      for (const frame of pending) notify(frame, frame !== destination, token, keys && frame !== destination);
      if (!pending.size) resolve(true);
    });
  });
}

if (typeof browser !== 'undefined') installInputBoundaryRegistry(browser);

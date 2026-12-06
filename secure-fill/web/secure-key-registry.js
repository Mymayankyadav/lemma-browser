// SPDX-License-Identifier: MPL-2.0

function installSecureKeyRegistry(api) {
  const tabs = new Map();

  function state(id) {
    if (!tabs.has(id)) tabs.set(id, { frames: new Map(), lease: null });
    return tabs.get(id);
  }

  function notify(frame, blocked, token, leased) {
    try { frame.port.postMessage({ blocked, token, leased }); } catch { /* No acknowledgement means no key lease. */ }
  }

  function release(tab, current, token, complete = false) {
    const lease = current.lease;
    if (!lease || lease.token !== token) return;
    current.lease = null;
    clearTimeout(lease.timer);
    lease.resolve(false);
    for (const frame of current.frames.values()) notify(frame, false, null, false);
    for (const request of lease.requests) {
      request.resume({ cancel: !complete || request.origin !== lease.origin });
    }
    if (!current.frames.size) tabs.delete(tab);
  }

  api.runtime.onConnect.addListener(port => {
    const tab = port.sender?.tab?.id;
    const id = port.sender?.frameId;
    if (port.name !== 'lemma-secure-keys' || !Number.isInteger(tab) || !Number.isInteger(id) || id < 0) return;
    const current = state(tab);
    const frame = { port, local: false };
    current.frames.set(id, frame);
    notify(frame, Boolean(current.lease), null, Boolean(current.lease));
    port.onMessage.addListener(message => {
      if (typeof message?.local === 'boolean') frame.local = message.local;
      const lease = current.lease;
      if (lease && message?.token === lease.token && lease.pending.delete(frame) && !lease.pending.size) lease.resolve(true);
    });
    port.onDisconnect.addListener(() => {
      if (current.frames.get(id) === frame) current.frames.delete(id);
      const lease = current.lease;
      if (lease?.target === frame || lease?.pending.delete(frame)) lease.resolve(false);
      if (!current.lease && !current.frames.size) tabs.delete(tab);
    });
  });

  // A fresh document has not registered for the keyboard fence yet. Defer document
  // loads until the key pairs drain, including a site's final-input form submission.
  api.webRequest.onBeforeRequest.addListener(details => {
    const lease = tabs.get(details.tabId)?.lease;
    if (!lease) return undefined;
    if (lease.requests.length >= 8) return { cancel: true };
    const origin = new URL(details.url).origin;
    return new Promise(resume => lease.requests.push({ origin, resume }));
  }, { urls: ['http://*/*', 'https://*/*'], types: ['main_frame', 'sub_frame'] }, ['blocking']);

  api.runtime.onMessage.addListener((message, sender) => {
    const tab = sender.tab?.id;
    if (!Number.isInteger(tab) || sender.frameId !== 0 || typeof message?.token !== 'string') return undefined;
    if (message.type === 'lemma-secure-keys-release') {
      const current = tabs.get(tab);
      if (current) release(tab, current, message.token, message.complete === true);
      return Promise.resolve(true);
    }
    if (message.type !== 'lemma-secure-keys-arm') return undefined;
    const current = state(tab);
    const route = message.frames;
    const owner = current.frames.get(0);
    if (current.lease || !owner?.local || !Array.isArray(route) || route.some(id => id <= 0 || !current.frames.get(id)?.local)) {
      return Promise.resolve(false);
    }
    const origin = new URL(sender.url).origin;
    return new Promise(resolve => {
      const token = message.token;
      const target = route.length ? current.frames.get(route.at(-1)) : owner;
      const pending = new Set(current.frames.values());
      // Native approval lasts at most 60 s, including renderer round trips and pause.
      const timer = setTimeout(() => release(tab, current, token), 75_000);
      current.lease = { token, target, pending, resolve, timer, origin, requests: [] };
      for (const frame of pending) notify(frame, frame !== target, token, true);
      if (!pending.size) resolve(true);
    });
  });
}

if (typeof browser !== 'undefined') installSecureKeyRegistry(browser);

// SPDX-License-Identifier: MPL-2.0
export const FIXTURE_ORIGIN = 'http://127.0.0.1:8766';
export const PROTECTED_ORIGIN = 'http://localhost:8766';
export const NATIVE_APP = 'lemmaB4';
export const DECISION_MS = 600;

const READ_PATHS = new Set([
  '/', '/fixture/page', '/fixture/refuse', '/fixture/expire', '/fixture/worker', '/fixture/protected',
  '/fixture/protected-host', '/fixture/upi', '/fixture/intent', '/fixture.mjs', '/worker.js',
]);
const WRITE_PATHS = new Map([
  ['/write', 'page'],
  ['/worker-write', 'worker-fixture'],
]);
const WRITE_METHODS = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);
const CANCEL = Object.freeze({ cancel: true });
const ALLOW = Object.freeze({ cancel: false });

function parseUrl(value) {
  if (typeof value !== 'string') return null;
  try {
    const url = new URL(value);
    return url.username || url.password ? null : url;
  } catch {
    return null;
  }
}

function attribution(details) {
  // The destination and absence of a tab cannot establish the initiating origin.
  if (parseUrl(details.originUrl)?.origin !== FIXTURE_ORIGIN) return null;
  if (details.documentUrl != null &&
      parseUrl(details.documentUrl)?.origin !== FIXTURE_ORIGIN) return null;
  return Number.isInteger(details.tabId) && details.tabId >= 0 ? 'tab' : 'origin-only';
}

export function createGuard(requestDecision, {
  timeout = DECISION_MS, now = () => performance.now(), reportBlocked = () => {},
} = {}) {
  let pending = false;
  let sequence = 0;

  return async function guard(details) {
    const url = parseUrl(details.url);
    if (!url || url.search || url.hash) return CANCEL;
    if (details.method === 'POST' && attribution(details)) {
      const host = url.origin === PROTECTED_ORIGIN && url.pathname === '/write';
      const path = url.origin === FIXTURE_ORIGIN && url.pathname === '/protected-payment';
      if (host || path) {
        try {
          reportBlocked(host ? 'protected-host' : 'protected-path');
        } catch {
          // A fixture diagnostic never controls the enforcement decision.
        }
        return CANCEL;
      }
    }
    if (url.origin !== FIXTURE_ORIGIN) return CANCEL;

    const method = details.method;
    if (method === 'GET' || method === 'HEAD') {
      return READ_PATHS.has(url.pathname) ? ALLOW : CANCEL;
    }

    const target = WRITE_PATHS.get(url.pathname);
    if (!target || !WRITE_METHODS.has(method) || pending) return CANCEL;
    const source = attribution(details);
    if (!source) return CANCEL;

    const started = now();
    const id = String(++sequence);
    pending = true;
    let timer;
    try {
      const deadline = new Promise(resolve => { timer = setTimeout(resolve, timeout); });
      const reply = await Promise.race([
        deadline,
        Promise.resolve().then(() => requestDecision({
          type: 'request', id, origin: FIXTURE_ORIGIN, method, target, source,
        })),
      ]);
      return now() - started < timeout && reply?.type === 'decision' &&
        reply.id === id && reply.allow === true && Object.keys(reply).length === 3
        ? ALLOW : CANCEL;
    } catch {
      return CANCEL;
    } finally {
      clearTimeout(timer);
      pending = false;
    }
  };
}

export function installGuard(api, { retry = reconnect => setTimeout(reconnect, 250) } = {}) {
  let generation = null;
  const send = message => api.runtime.sendNativeMessage(NATIVE_APP, message);
  const guard = createGuard(async message => {
    const current = generation;
    if (current === null) return null;
    const reply = await send({ ...message, generation: current });
    return generation === current ? reply : null;
  }, {
    reportBlocked(reason) {
      if (generation !== null) {
        const message = { type: 'fixture-blocked', reason, generation };
        void Promise.resolve().then(() => send(message)).catch(() => {});
      }
    },
  });
  api.webRequest.onBeforeRequest.addListener(details => generation === null ? CANCEL : guard(details), {
    urls: ['http://127.0.0.1/*', 'http://localhost/*'],
  }, ['blocking']);

  // The background listener lives across hosts. Each host must get its own acknowledgement.
  function connect() {
    let port;
    try {
      port = api.runtime.connectNative(NATIVE_APP);
    } catch {
      retry(connect);
      return;
    }
    let connected = true;
    let latest = 0;
    const disconnect = () => {
      if (!connected) return;
      connected = false;
      generation = null;
      retry(connect);
    };
    function post(message) {
      try {
        port.postMessage(message);
      } catch {
        disconnect();
      }
    }
    port.onDisconnect.addListener(disconnect);
    port.onMessage.addListener(message => {
      if (!connected || !message || typeof message !== 'object' || Object.keys(message).length !== 2 ||
          typeof message.generation !== 'string' || !/^[1-9][0-9]{0,11}$/.test(message.generation)) return;
      if (message.type === 'retire') {
        if (generation === message.generation) generation = null;
        return;
      }
      const incoming = Number(message.generation);
      if (message.type !== 'probe' || incoming < latest || (incoming === latest && generation === null)) return;
      latest = incoming;
      generation = message.generation;
      post({ type: 'ready', generation });
    });
    post({ type: 'listener-registered' });
  }
  connect();
}

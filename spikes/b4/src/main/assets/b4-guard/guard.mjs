// SPDX-License-Identifier: MPL-2.0
export const FIXTURE_ORIGIN = 'http://127.0.0.1:8766';
export const NATIVE_APP = 'lemmaB4';
export const DECISION_MS = 600;

const READ_PATHS = new Set([
  '/', '/fixture/page', '/fixture/refuse', '/fixture/expire', '/fixture/worker',
  '/fixture/worker-unattributed', '/fixture/protected', '/fixture/protected-host',
  '/fixture/upi', '/fixture/intent', '/fixture.mjs', '/worker.js',
]);
const WRITE_PATHS = new Map([
  ['/write', 'page'],
  ['/worker-write', 'worker-fixture'],
]);
const PAYMENT_GATEWAYS = new Map([
  ['checkout-gateway.localhost', 'protected-checkout-host'],
  ['payments-gateway.localhost', 'protected-payments-host'],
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

function initiatingOrigin(details) {
  const initiator = parseUrl(details.originUrl);
  if (initiator?.protocol !== 'http:' || initiator.origin !== FIXTURE_ORIGIN) return null;
  if (details.documentUrl != null &&
      parseUrl(details.documentUrl)?.origin !== initiator.origin) return null;
  return initiator.origin;
}

function requestSource(target, tabId) {
  const hasTab = Number.isInteger(tabId) && tabId >= 0;
  if (target === 'page' && hasTab) return 'tab';
  // The fixture worker has no Gecko tab ID. The app checks the owning tab's origin.
  if (target === 'worker-fixture' && tabId === -1) return 'service-worker';
  return null;
}

export function createGuard(requestDecision, {
  timeout = DECISION_MS, now = () => performance.now(), reportDiagnostic = () => {},
} = {}) {
  let pending = null;
  let sequence = 0;

  function report(message) {
    try {
      reportDiagnostic(message);
    } catch {
      // Diagnostic failure cannot change a request decision.
    }
  }

  return async function guard(details, signal) {
    if (signal?.aborted) return CANCEL;
    const url = parseUrl(details.url);
    if (!url) return CANCEL;
    const protectedPath = url.origin === FIXTURE_ORIGIN && url.pathname === '/protected-payment';
    const blocked = PAYMENT_GATEWAYS.get(url.hostname) ?? (protectedPath ? 'protected-path' : null);
    if (blocked) {
      if (initiatingOrigin(details)) report({ type: 'fixture-blocked', reason: blocked });
      return CANCEL;
    }
    if (url.origin !== FIXTURE_ORIGIN || url.search || url.hash) return CANCEL;

    const method = details.method;
    if (method === 'GET' || method === 'HEAD') {
      return READ_PATHS.has(url.pathname) ? ALLOW : CANCEL;
    }

    const target = WRITE_PATHS.get(url.pathname);
    if (!target || !WRITE_METHODS.has(method) || (pending && !pending.signal?.aborted)) return CANCEL;
    const origin = initiatingOrigin(details);
    const source = requestSource(target, details.tabId);
    if (!origin || !source) return CANCEL;

    const started = now();
    const id = String(++sequence);
    const request = { signal };
    pending = request;
    let sentAt;
    let timer;
    let cancel;
    try {
      const deadline = new Promise(resolve => {
        cancel = () => resolve(null);
        timer = setTimeout(cancel, timeout);
        signal?.addEventListener('abort', cancel, { once: true });
      });
      const reply = await Promise.race([
        deadline,
        Promise.resolve().then(() => {
          if (signal?.aborted) return null;
          sentAt = now();
          return requestDecision({ type: 'request', id, origin, method, target, source });
        }),
      ]);
      const answeredAt = now();
      if (signal?.aborted || answeredAt - started >= timeout || reply?.type !== 'decision' ||
          reply.id !== id || reply.allow !== true || Object.keys(reply).length !== 3) return CANCEL;
      report({ type: 'fixture-timing', id, elapsedMs: Math.floor(answeredAt - sentAt) });
      return ALLOW;
    } catch {
      return CANCEL;
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener('abort', cancel);
      if (pending === request) pending = null;
    }
  };
}

export function installGuard(api, { retry = reconnect => setTimeout(reconnect, 250) } = {}) {
  let active = null;
  let latest = 0;
  const send = message => api.runtime.sendNativeMessage(NATIVE_APP, message);
  const guard = createGuard(message => {
    return active && send({ ...message, generation: active.generation });
  }, {
    reportDiagnostic(message) {
      const scope = active;
      if (scope === null) return;
      void Promise.resolve().then(() => {
        if (scope === active) return send({ ...message, generation: scope.generation });
      }).catch(() => {});
    },
  });
  api.webRequest.onBeforeRequest.addListener(
    details => active === null ? CANCEL : guard(details, active.controller.signal),
    { urls: ['http://*/*', 'https://*/*'] },
    ['blocking'],
  );

  function retire() {
    const previous = active;
    active = null;
    previous?.controller.abort();
  }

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
    const disconnect = () => {
      if (!connected) return;
      connected = false;
      retire();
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
      const incoming = Number(message.generation);
      if (incoming < latest) return;
      if (message.type === 'retire') {
        latest = incoming;
        retire();
        return;
      }
      if (message.type !== 'probe' || (incoming === latest && active === null)) return;
      if (incoming > latest) {
        retire();
        latest = incoming;
        active = { generation: message.generation, controller: new AbortController() };
      }
      post({ type: 'ready', generation: active.generation });
    });
    post({ type: 'listener-registered' });
  }
  connect();
}

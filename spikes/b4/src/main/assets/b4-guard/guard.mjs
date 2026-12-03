// SPDX-License-Identifier: MPL-2.0
export const FIXTURE_ORIGIN = 'http://127.0.0.1:8766';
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
  timeout = DECISION_MS, now = () => performance.now(),
} = {}) {
  let pending = false;
  let sequence = 0;

  return async function guard(details) {
    const url = parseUrl(details.url);
    if (!url || url.origin !== FIXTURE_ORIGIN || url.search || url.hash) return CANCEL;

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

export function installGuard(api) {
  const send = message => api.runtime.sendNativeMessage(NATIVE_APP, message);
  const guard = createGuard(send);
  api.webRequest.onBeforeRequest.addListener(guard, {
    urls: ['http://127.0.0.1/*', 'http://localhost/*'],
  }, ['blocking']);
  // The host opens its fixture page only after receiving this registration signal.
  void Promise.resolve().then(() => send({ type: 'ready' })).catch(() => {});
}

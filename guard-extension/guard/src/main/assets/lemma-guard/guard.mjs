// SPDX-License-Identifier: MPL-2.0
export const NATIVE_APP = 'lemma_guard';
export const HOLD_MS = 600;

const CANCEL = Object.freeze({ cancel: true });
const ALLOW = Object.freeze({ cancel: false });
const OFFLINE = Object.freeze({ mode: 'stopped', epoch: '0' });
const MAX_AUDIT_BACKLOG = 256;
const GATEWAYS = [
  'razorpay.com', 'payu.in', 'payu.com', 'cashfree.com', 'juspay.in', 'juspay.com',
  'billdesk.com', 'ccavenue.com', 'paytm.com', 'phonepe.com', 'stripe.com', 'paypal.com',
];
const DOCUMENT_CSP = "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; " +
  "form-action 'none'; base-uri 'none'; frame-ancestors 'none'";

function networkUrl(value) {
  try {
    const url = new URL(value);
    return ['http:', 'https:', 'ws:', 'wss:'].includes(url.protocol) ? url : null;
  } catch {
    return null;
  }
}

function matchesRoute(route, url, method) {
  return route.method === method && route.url === url.href;
}

function matchesGuardedRoute(route, url, method) {
  return route.method === method &&
    (route.url === url.href || route.url === url.origin + url.pathname);
}

function gatewayHost(url, additional) {
  const host = url.hostname.replace(/\.$/, '');
  return [...GATEWAYS, ...additional].some(domain => host === domain || host.endsWith('.' + domain));
}

function originOf(value) {
  const url = networkUrl(value);
  return url && !url.username && !url.password ? url.origin : null;
}

function fromSite(details, site) {
  return originOf(details.originUrl) === site &&
    (details.documentUrl == null || originOf(details.documentUrl) === site);
}

function normalizePolicy(message) {
  if (message.mode !== 'drive') return message;
  const normalizeRoutes = routes => routes.map(route => ({ ...route, url: new URL(route.url).href }));
  return { ...message, safe: normalizeRoutes(message.safe), guarded: normalizeRoutes(message.guarded) };
}

function decideDrive(details, url, policy) {
  if (gatewayHost(url, policy.gatewayHosts)) return ['block', 'payment-gateway'];
  if (url.protocol === 'ws:' || url.protocol === 'wss:' || details.type === 'websocket') {
    return ['block', 'websocket'];
  }
  const attributed = fromSite(details, policy.site);
  const guarded = policy.guarded.find(route => matchesGuardedRoute(route, url, details.method));
  if (guarded) return attributed ? ['hold', guarded.action] : ['block', 'unattributed'];
  if (details.method === 'GET') return ['allow', 'get'];
  if (!attributed) return ['block', 'unattributed'];
  if (policy.safe.some(route => matchesRoute(route, url, details.method))) return ['allow', 'safe-list'];
  return ['hold', 'form.submit'];
}

export function installGuard(api, {
  now = () => performance.now(),
  retry = reconnect => setTimeout(reconnect, 250),
} = {}) {
  let active;
  let sequence = 0;
  let pending = 0;
  const documents = new Map();
  const auditBacklog = [];
  let auditOverflow = 0;

  function enqueueAudit(event) {
    if (auditBacklog.length < MAX_AUDIT_BACKLOG) auditBacklog.push(event);
    else auditOverflow += 1;
  }

  async function hold(port, scope, event, action, started) {
    if (pending >= 16) return [false, 'hold-capacity'];
    pending += 1;
    const signal = scope.abort.signal;
    let timer;
    let cancel;
    try {
      const deadline = new Promise(resolve => {
        cancel = () => resolve(null);
        timer = setTimeout(cancel, HOLD_MS);
        signal.addEventListener('abort', cancel, { once: true });
      });
      const reply = await Promise.race([
        deadline,
        api.runtime.sendNativeMessage(NATIVE_APP, { ...event, type: 'hold', action }),
      ]);
      if (signal.aborted || active?.port !== port) return [false, 'scope-ended'];
      if (now() - started >= HOLD_MS || reply === null) return [false, 'hold-timeout'];
      if (reply?.id !== event.id || reply?.epoch !== event.epoch) return [false, 'invalid-rule-reply'];
      if (reply.decision === 'allow') return [true, 'rule-allow'];
      if (reply.decision === 'ask-every-time') return [false, 'rule-ask'];
      if (reply.decision === 'session-only') return [false, 'rule-session-only'];
      return [false, 'rule-block'];
    } catch {
      return [false, 'rule-unavailable'];
    } finally {
      pending -= 1;
      clearTimeout(timer);
      signal.removeEventListener('abort', cancel);
    }
  }

  function beforeRequest(details) {
    const connection = active;
    const scope = connection?.scope ?? OFFLINE;
    const url = networkUrl(details.url);
    const started = now();
    const event = {
      epoch: scope.epoch,
      id: String(++sequence),
      method: /^[A-Z]{1,16}$/.test(details.method) ? details.method : null,
      source: (details.tabId === -1 ? 'no-tab' : 'tab'),
      initiator: originOf(details.originUrl),
      destination: originOf(details.url),
    };

    function finish(allow, reason) {
      const message = { ...event, type: 'audit', allow, reason, elapsedMs: Math.floor(now() - started) };
      try {
        if (!connection || connection !== active) throw new Error('Guard port is offline');
        connection.port.postMessage(message);
      } catch {
        if (allow) {
          message.allow = false;
          message.reason = 'audit-unavailable';
        }
        enqueueAudit(message);
      }
      return message.allow ? ALLOW : CANCEL;
    }

    if (!connection) return finish(false, 'guard-offline');
    if (!url || url.username || url.password || !event.method) return finish(false, 'invalid-request');
    // Fragments are never sent, and cannot distinguish a safe endpoint from a guarded one.
    url.hash = '';
    if (scope.mode === 'read-document') {
      if (details.method !== 'GET') return finish(false, 'lookup-method');
      if (gatewayHost(url, [])) return finish(false, 'payment-gateway');
      if (scope.admitted || details.type !== 'main_frame' || typeof details.requestId !== 'string' ||
          url.protocol !== 'https:' || url.href !== scope.document) return finish(false, 'lookup-destination');
      scope.admitted = true;
      documents.set(details.requestId, { scope, finish });
      return finish(true, 'lookup-document');
    }
    if (scope.mode !== 'drive') return finish(false, 'stopped');
    const [decision, value] = decideDrive(details, url, scope);
    if (decision !== 'hold') return finish(decision === 'allow', value);
    return hold(connection.port, scope, event, value, started).then(([allow, reason]) => finish(allow, reason));
  }

  api.webRequest.onBeforeRequest.addListener(beforeRequest, { urls: ['<all_urls>'] }, ['blocking']);
  api.webRequest.onHeadersReceived.addListener(details => {
    const request = documents.get(details.requestId);
    if (!request) return undefined;
    if (request.scope !== active?.scope || details.statusCode < 200 || details.statusCode >= 300) {
      return request.finish(false, 'lookup-response');
    }
    const headers = details.responseHeaders ?? [];
    const isHtml = headers.some(header => header.name.toLowerCase() === 'content-type' &&
      /^text\/html(?:\s*;|$)/i.test(header.value ?? ''));
    if (!isHtml) return request.finish(false, 'lookup-response');
    return { responseHeaders: [
      ...headers.filter(header => header.name.toLowerCase() !== 'refresh'),
      { name: 'Content-Security-Policy', value: DOCUMENT_CSP },
    ] };
  }, { urls: ['https://*/*'], types: ['main_frame'] }, ['blocking', 'responseHeaders']);
  for (const event of [api.webRequest.onCompleted, api.webRequest.onErrorOccurred]) {
    event.addListener(details => documents.delete(details.requestId), { urls: ['https://*/*'] });
  }

  function connect() {
    let port;
    try {
      port = api.runtime.connectNative(NATIVE_APP);
    } catch {
      retry(connect);
      return;
    }
    const connection = { port, scope: { mode: 'stopped', epoch: '0', abort: new AbortController() } };
    active = connection;
    const disconnect = () => {
      if (active !== connection) return;
      connection.scope.abort.abort();
      active = undefined;
      retry(connect);
    };
    port.onDisconnect.addListener(disconnect);
    port.onMessage.addListener(message => {
      if (active !== connection || message?.type !== 'configure' ||
          !/^[1-9][0-9]{0,14}$/.test(message.epoch) ||
          Number(message.epoch) <= Number(connection.scope.epoch)) return;
      connection.scope.abort.abort();
      try {
        connection.scope = { ...normalizePolicy(message), abort: new AbortController() };
        port.postMessage({ type: 'configured', epoch: message.epoch });
      } catch {
        disconnect();
      }
    });
    try {
      port.postMessage({ type: 'listener-registered' });
      while (auditBacklog.length) {
        port.postMessage(auditBacklog[0]);
        auditBacklog.shift();
      }
      if (auditOverflow) {
        port.postMessage({ type: 'audit-overflow', count: auditOverflow });
        auditOverflow = 0;
      }
    } catch {
      disconnect();
    }
  }

  connect();
}

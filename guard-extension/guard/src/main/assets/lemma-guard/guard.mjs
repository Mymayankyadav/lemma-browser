// SPDX-License-Identifier: MPL-2.0
export const NATIVE_APP = 'lemma_guard';
export const HOLD_MS = 600;

const CANCEL = Object.freeze({ cancel: true });
const ALLOW = Object.freeze({ cancel: false });
const OFFLINE = Object.freeze({ mode: 'stopped', epoch: '0' });
const AUDIT_PREFIX = 'pending-audit:';
const LAST_AUDIT_ROUTE = 'last-audit-route';
const validAuditRoute = value => typeof value === 'string' && /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}$/.test(value);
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
  const guarded = normalizeRoutes(message.guarded);
  if (new Set(guarded.map(route => route.method + ' ' + route.url)).size !== guarded.length) {
    throw new Error('Duplicate guarded route');
  }
  return { ...message, safe: normalizeRoutes(message.safe), guarded };
}

function decideDrive(details, url, policy) {
  if (gatewayHost(url, policy.gatewayHosts)) return ['block', 'payment-gateway'];
  if (url.protocol === 'ws:' || url.protocol === 'wss:' || details.type === 'websocket') {
    return ['block', 'websocket'];
  }
  const attributed = fromSite(details, policy.site);
  const matches = policy.guarded.filter(route => matchesGuardedRoute(route, url, details.method));
  if (matches.length > 1) return ['block', 'guarded-overlap'];
  const [guarded] = matches;
  if (guarded) return [attributed ? 'hold' : 'hold-unattributed', guarded.action];
  if (details.method === 'GET') return ['allow', 'get'];
  if (attributed && policy.safe.some(route => matchesRoute(route, url, details.method))) return ['allow', 'safe-list'];
  return [attributed ? 'hold' : 'hold-unattributed', 'form.submit'];
}

export function installGuard(api, {
  now = () => performance.now(),
  retry = reconnect => setTimeout(reconnect, 250),
} = {}) {
  let active;
  let sequence = 0;
  let pending = 0;
  let lastAuditRoute;
  let durableAuditRoute;
  let resolveStartupRoute;
  const startupRoute = new Promise(resolve => { resolveStartupRoute = resolve; });
  let routeWrite = startupRoute;
  const documents = new Map();
  const auditStorage = api.storage.local;
  const auditGeneration = Array.from(crypto.getRandomValues(new Uint8Array(16)),
    byte => byte.toString(16).padStart(2, '0')).join('');
  const auditBacklog = new Map();
  const immediateAudits = new Set();
  let restoredAudits = false;
  let drainingAudits = false;
  let auditRetry;

  async function acknowledgedAudit(message, started) {
    if (!validAuditRoute(message.auditRoute)) return false;
    const remaining = HOLD_MS - (now() - started);
    if (remaining <= 0) return false;
    let timer;
    try {
      const reply = await Promise.race([
        new Promise(resolve => { timer = setTimeout(() => resolve(null), remaining); }),
        api.runtime.sendNativeMessage(NATIVE_APP, {
          ...message, type: message.allow ? 'audit-before-release' : 'audit-denial',
        }),
      ]);
      return now() - started < HOLD_MS && reply?.id === message.id &&
        reply.epoch === message.epoch && reply.auditRoute === message.auditRoute &&
        (message.allow ? reply.audited === true : reply.stored === true);
    } catch {
      return false;
    } finally {
      clearTimeout(timer);
    }
  }

  async function persistDenial(key, event) {
    try {
      await auditStorage.set({ [key]: event });
      return true;
    } catch {
      return false;
    }
  }

  async function drainAudits() {
    if (drainingAudits) return;
    clearTimeout(auditRetry);
    drainingAudits = true;
    try {
      if (!restoredAudits) {
        try {
          const saved = await auditStorage.get(null);
          const original = validAuditRoute(saved[LAST_AUDIT_ROUTE]) ? saved[LAST_AUDIT_ROUTE] : undefined;
          lastAuditRoute = durableAuditRoute = original;
          resolveStartupRoute(original);
          for (const [key, event] of Object.entries(saved)) {
            if (key.startsWith(AUDIT_PREFIX) && validAuditRoute(event?.auditRoute) && !immediateAudits.has(key)) {
              auditBacklog.set(key, { event, saved: true });
            }
          }
          restoredAudits = true;
        } catch {
          // Retry restoring older records even if current decisions can reach the receiver.
        }
      }
      for (const [key, record] of auditBacklog) {
        if (!record.saved) record.saved = await persistDenial(key, record.event);
        if (record.saved && !validAuditRoute(record.event.auditRoute)) auditBacklog.delete(key);
      }
      const connection = active;
      const unavailable = new Set();
      for (const [key, record] of auditBacklog) {
        if (!connection || connection !== active) break;
        if (unavailable.has(record.event.auditRoute)) continue;
        if (!await acknowledgedAudit(record.event, now())) {
          unavailable.add(record.event.auditRoute);
          continue;
        }
        if (record.saved) await auditStorage.remove(key);
        auditBacklog.delete(key);
      }
    } catch {
      // Keep saved records until the receiver acknowledges and the store accepts deletion.
    } finally {
      drainingAudits = false;
      const unsaved = Array.from(auditBacklog.values()).some(record => !record.saved);
      if (!restoredAudits || unsaved || (active && auditBacklog.size)) {
        auditRetry = setTimeout(() => { void drainAudits(); }, 250);
      }
    }
  }

  async function reportDenial(event) {
    // A request arriving during listener startup belongs to the profile snapshot,
    // even if a different caller configures the guard before that read completes.
    if (!event.auditRoute) event.auditRoute = await startupRoute;
    const key = AUDIT_PREFIX + event.auditId;
    immediateAudits.add(key);
    let saved = false;
    try {
      // One-shot messaging can hand the denial to the owner writer even when the
      // configuration port is disconnected or the browser deadline has expired.
      const staging = acknowledgedAudit(event, now());
      const writing = persistDenial(key, event);
      const transferred = await staging;
      saved = await writing;
      if (transferred) {
        if (saved) await auditStorage.remove(key);
        return;
      }
    } catch {
      // Retry deletion along with delivery if the store was unavailable.
    } finally {
      immediateAudits.delete(key);
    }
    if (validAuditRoute(event.auditRoute) || !saved) {
      auditBacklog.set(key, { event, saved });
      void drainAudits();
    }
  }

  async function hold(port, scope, event, action, started) {
    if (pending >= 16) return [false, 'hold-capacity'];
    const remaining = HOLD_MS - (now() - started);
    if (remaining <= 0) return [false, 'hold-timeout'];
    pending += 1;
    const signal = scope.abort.signal;
    let timer;
    let cancel;
    try {
      const deadline = new Promise(resolve => {
        cancel = () => resolve(null);
        timer = setTimeout(cancel, remaining);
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
    const started = now();
    const connection = active;
    const scope = connection?.scope ?? OFFLINE;
    const url = networkUrl(details.url);
    const event = {
      epoch: scope.epoch,
      auditRoute: scope.auditRoute ?? lastAuditRoute,
      id: String(++sequence),
      method: /^[A-Z]{1,16}$/.test(details.method) ? details.method : null,
      source: (details.tabId === -1 ? 'no-tab' : 'tab'),
      initiator: originOf(details.originUrl),
      destination: originOf(details.url),
    };

    async function finish(allow, reason) {
      const message = {
        ...event, auditId: `${auditGeneration}-${event.id}-${allow ? 'a' : 'd'}`,
        type: 'audit', allow, reason, elapsedMs: Math.floor(now() - started),
      };
      if (allow) {
        const acknowledged = await acknowledgedAudit(message, started);
        return acknowledged && scope === active?.scope && !scope.abort.signal.aborted
          ? ALLOW : finish(false, 'audit-unavailable');
      }
      const reporting = reportDenial(message);
      const remaining = HOLD_MS - (now() - started);
      if (remaining > 0) {
        let timer;
        try {
          await Promise.race([reporting, new Promise(resolve => { timer = setTimeout(resolve, remaining); })]);
        } finally {
          clearTimeout(timer);
        }
      }
      return CANCEL;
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
    if (decision === 'allow' || decision === 'block') return finish(decision === 'allow', value);
    const ruleEvent = decision === 'hold' ? event : { ...event, initiator: null };
    return hold(connection.port, scope, ruleEvent, value, started).then(([allow, reason]) =>
      decision === 'hold-unattributed' && reason.startsWith('rule-') && reason !== 'rule-unavailable'
        ? finish(false, 'unattributed') : finish(allow, reason));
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
    const connection = { port, configurationEpoch: 0, scope: { ...OFFLINE, abort: new AbortController() } };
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
          !validAuditRoute(message.auditRoute) ||
          !/^[1-9][0-9]{0,14}$/.test(message.epoch) ||
          Number(message.epoch) <= connection.configurationEpoch) return;
      connection.configurationEpoch = Number(message.epoch);
      connection.scope.abort.abort();
      const parked = {
        mode: 'stopped', epoch: connection.scope.epoch, auditRoute: connection.scope.auditRoute,
        abort: new AbortController(),
      };
      connection.scope = parked;
      let policy;
      try {
        policy = normalizePolicy(message);
      } catch {
        return;
      }
      const isCurrent = () => active === connection && connection.scope === parked;
      // Wait for the startup snapshot, then serialize route writes even across reconnects.
      routeWrite = routeWrite.then(async () => {
        while (isCurrent() && durableAuditRoute !== message.auditRoute) {
          try {
            await auditStorage.set({ [LAST_AUDIT_ROUTE]: message.auditRoute });
            durableAuditRoute = message.auditRoute;
          } catch {
            if (isCurrent()) await new Promise(resolve => setTimeout(resolve, 250));
          }
        }
        if (!isCurrent()) return;
        lastAuditRoute = message.auditRoute;
        connection.scope = { ...policy, abort: new AbortController() };
        try {
          port.postMessage({ type: 'configured', epoch: message.epoch });
          void drainAudits();
        } catch {
          disconnect();
        }
      });
    });
    try {
      port.postMessage({ type: 'listener-registered' });
      void drainAudits();
    } catch {
      disconnect();
    }
  }

  void drainAudits();
  connect();
}

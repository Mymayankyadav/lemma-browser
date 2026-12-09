// SPDX-License-Identifier: MPL-2.0
export const NATIVE_APP = 'lemma_guard';
export const HOLD_MS = 600;

const CANCEL = Object.freeze({ cancel: true });
const ALLOW = Object.freeze({ cancel: false });
const OFFLINE = Object.freeze({ mode: 'stopped', epoch: '0' });
const AUDIT_PREFIX = 'pending-audit:';
const validAuditRoute = value => typeof value === 'string' && /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,95}$/.test(value);
const requestMethod = value => /^[A-Z]{1,16}$/.test(value) ? value : null;
const GATEWAYS = [
  'razorpay.com', 'payu.in', 'payu.com', 'cashfree.com', 'juspay.in', 'juspay.com',
  'billdesk.com', 'ccavenue.com', 'paytm.com', 'phonepe.com', 'stripe.com', 'paypal.com',
];
const CHECKOUT_RESOURCES = new Set(['stylesheet', 'image', 'font', 'script']);
const DOCUMENT_CSP = "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; " +
  "form-action 'none'; base-uri 'none'; frame-ancestors 'none'";
const DOCUMENT_REDIRECTS = new Set([301, 302, 303, 307, 308]);

function documentRedirect(details, request) {
  if (!request.scope.redirectRoute || request.followed || details.url !== request.url ||
      !DOCUMENT_REDIRECTS.has(details.statusCode)) return null;
  const locations = (details.responseHeaders ?? []).filter(header => header.name.toLowerCase() === 'location');
  if (locations.length !== 1) return null;
  const location = locations[0].value;
  if (typeof location !== 'string' || !/^[!-~]{1,6144}$/.test(location) || /[\\#]/.test(location)) return null;
  try {
    const target = new URL(location, request.url);
    if (target.protocol === 'https:' && !target.username && !target.password &&
        target.origin + target.pathname === request.scope.redirectRoute && !gatewayHost(target, [])) return target.href;
  } catch {
    // A malformed Location cannot open another document.
  }
  return null;
}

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

function blockRequests(api, listener) {
  api.webRequest.onBeforeRequest.addListener(listener, { urls: ['<all_urls>'] }, ['blocking']);
}

function normalizePolicy(message) {
  if (message.mode !== 'drive') return message;
  const normalizeRoutes = routes => routes.map(route => ({
    ...route, configuredUrl: route.url, url: new URL(route.url).href,
  }));
  const guarded = normalizeRoutes(message.guarded);
  if (new Set(guarded.map(route => route.method + ' ' + route.url)).size !== guarded.length) {
    throw new Error('Duplicate guarded route');
  }
  return { ...message, safe: normalizeRoutes(message.safe), guarded };
}

function decideDrive(details, url, policy) {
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
  let resolveStartupRoute;
  const startupRoute = new Promise(resolve => { resolveStartupRoute = resolve; });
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
    // Requests during listener startup belong to the last route accepted by native.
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

  async function hold(port, scope, event, action, started, owned) {
    if (pending >= 16) return [false, 'hold-capacity'];
    const limit = owned ? 140_000 : HOLD_MS;
    const remaining = limit - (now() - started);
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
        api.runtime.sendNativeMessage(NATIVE_APP, { ...event, type: owned ? 'hold-owned' : 'hold', action, ...owned }),
      ]);
      if (signal.aborted || active?.port !== port) return [false, 'scope-ended'];
      if (now() - started >= limit || reply === null) return [false, 'hold-timeout'];
      if (reply?.id !== event.id || reply?.epoch !== event.epoch) return [false, 'invalid-rule-reply'];
      if (reply.decision === 'allow') return [true, owned ? 'owned-write' : 'rule-allow'];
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
    // A Drive seat can add the payment boundary around its existing step guard.
    if (connection && (scope.mode === 'payment-idle' ||
        (scope.mode === 'watch-payment' && (!url || !gatewayHost(url, scope.gatewayHosts ?? []))))) return ALLOW;
    const event = {
      epoch: scope.epoch,
      auditRoute: scope.auditRoute ?? lastAuditRoute,
      id: String(++sequence),
      method: requestMethod(details.method),
      source: (details.tabId === -1 ? 'no-tab' : 'tab'),
      initiator: originOf(details.originUrl),
      destination: originOf(details.url),
    };

    async function finish(allow, reason, owner, paymentFrom) {
      const message = {
        ...event, auditId: `${auditGeneration}-${event.id}-${allow ? 'a' : 'd'}`,
        type: 'audit', allow, reason, elapsedMs: Math.floor(now() - started),
      };
      if (owner) {
        message.paymentTabId = owner.tabId;
        message.paymentUrl = url.href;
        if (paymentFrom) message.paymentFrom = paymentFrom;
        message.method = null;
      }
      if (owner || scope.mode === 'watch-payment') {
        message.initiator = null;
        message.destination = null;
      }
      if (allow) {
        // Human consent is the only extended wait. The durable release audit keeps its own B13 budget.
        const acknowledged = await acknowledgedAudit(message, reason === 'owned-write' ? now() : started);
        if (scope !== active?.scope || scope.abort.signal.aborted) return finish(false, 'scope-ended');
        if (owner && (!acknowledged || owner !== connection.paymentOwner)) return denyPayment();
        return acknowledged ? ALLOW : finish(false, 'audit-unavailable');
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

    function denyPayment() {
      const notice = { type: 'payment-request', epoch: scope.epoch, tabId: details.tabId };
      if (details.tabId === -1) notice.origin = event.initiator ?? originOf(details.documentUrl);
      else if (details.type === 'main_frame') notice.topLevel = true;
      try {
        connection.port.postMessage(notice);
      } catch {
        // The request is denied even when the seat is unavailable.
      }
      return finish(false, 'payment-gateway');
    }

    if (!connection) return finish(false, 'guard-offline');
    if (!url || url.username || url.password || !event.method) return finish(false, 'invalid-request');
    // Fragments are never sent, and cannot distinguish a safe endpoint from a guarded one.
    url.hash = '';
    if (scope.mode === 'read-document') {
      if (details.method !== 'GET') return finish(false, 'lookup-method');
      if (gatewayHost(url, [])) return finish(false, 'payment-gateway');
      if (details.type !== 'main_frame' || typeof details.requestId !== 'string' ||
          url.protocol !== 'https:') return finish(false, 'lookup-destination');
      if (scope.admitted) {
        const request = documents.get(details.requestId);
        if (request?.scope !== scope || request.tabId !== details.tabId || request.next !== url.href) {
          return finish(false, 'lookup-destination');
        }
        request.followed = true;
        request.next = null;
        request.url = url.href;
        request.finish = finish;
        return hold(connection.port, scope, { ...event, document: url.href }, 'lookup-redirect', started)
          .then(([allow, reason]) => finish(allow, allow ? 'lookup-redirect' : reason));
      }
      if (url.href !== scope.document) return finish(false, 'lookup-destination');
      scope.admitted = true;
      documents.set(details.requestId, { scope, finish, url: url.href, tabId: details.tabId });
      return finish(true, 'lookup-document');
    }
    const routes = scope.mode === 'drive' ? scope.guarded.filter(route => matchesGuardedRoute(route, url, event.method)) : [];
    const paymentRoute = routes.some(route => route.action === 'payment');
    const gateway = ['drive', 'watch-payment'].includes(scope.mode) && gatewayHost(url, scope.gatewayHosts ?? []);
    if (paymentRoute || gateway) {
      const owner = connection.paymentOwner;
      const checkoutResource = CHECKOUT_RESOURCES.has(details.type) ? originOf(details.documentUrl) : null;
      if (routes.length === 0 && owner && details.tabId === owner.tabId && ['http:', 'https:'].includes(url.protocol) &&
          event.method === 'GET' && (details.type === 'main_frame' || checkoutResource)) {
        return finish(true, 'owner-payment-gateway', owner, checkoutResource);
      }
      return denyPayment();
    }
    if (scope.mode !== 'drive') return finish(false, 'stopped');
    const [decision, value] = decideDrive(details, url, scope);
    if (decision === 'allow' || decision === 'block') return finish(decision === 'allow', value);
    const topLevel = Number.isInteger(details.tabId) && details.tabId >= 0 && details.frameId === 0;
    const signedRoute = topLevel && routes.length === 1 && routes[0].configuredUrl === url.href &&
      (details.documentUrl == null || originOf(details.documentUrl) === scope.site) &&
      (event.method === 'POST' && details.type === 'main_frame' ||
        event.method === 'DELETE' && details.type === 'xmlhttprequest');
    const cooperative = scope.ownedWrites === true && value === 'form.submit' &&
      (['POST', 'PUT', 'PATCH'].includes(event.method) && ['xmlhttprequest', 'beacon'].includes(details.type) ||
        event.method === 'GET' && details.type === 'main_frame' && routes.length === 1 || signedRoute) &&
      (topLevel || details.tabId === -1 && [-1, 0].includes(details.frameId)) &&
      originOf(details.originUrl ?? details.documentUrl) === scope.site && url.origin === scope.site;
    if (cooperative) {
      return hold(connection.port, scope, event, value, started,
        { browserRequestId: details.requestId, tab: details.tabId, url: url.href }).then(([allow, reason]) => finish(allow, reason));
    }
    const ruleEvent = decision === 'hold' ? event : { ...event, initiator: null };
    return hold(connection.port, scope, ruleEvent, value, started).then(([allow, reason]) =>
      decision === 'hold-unattributed' && reason.startsWith('rule-') && reason !== 'rule-unavailable'
        ? finish(false, 'unattributed') : finish(allow, reason));
  }

  blockRequests(api, beforeRequest);
  const documentFilter = { urls: ['https://*/*'], types: ['main_frame'] };
  api.webRequest.onBeforeSendHeaders.addListener(details => {
    if (!documents.get(details.requestId)?.scope.omitCookies) return undefined;
    return { requestHeaders: (details.requestHeaders ?? []).filter(header => header.name.toLowerCase() !== 'cookie') };
  }, documentFilter, ['blocking', 'requestHeaders']);
  api.webRequest.onHeadersReceived.addListener(details => {
    const request = documents.get(details.requestId);
    if (!request) return undefined;
    if (request.scope !== active?.scope) return request.finish(false, 'lookup-response');
    const received = details.responseHeaders ?? [];
    const headers = request.scope.omitCookies
      ? received.filter(header => header.name.toLowerCase() !== 'set-cookie') : received;
    if (details.statusCode < 200 || details.statusCode >= 300) {
      request.next = documentRedirect(details, request);
      if (request.next) return headers.length === received.length ? undefined : { responseHeaders: headers };
      return request.finish(false, 'lookup-response');
    }
    const isHtml = headers.some(header => header.name.toLowerCase() === 'content-type' &&
      /^text\/html(?:\s*;|$)/i.test(header.value ?? ''));
    if (!isHtml) return request.finish(false, 'lookup-response');
    return { responseHeaders: [
      ...headers.filter(header => header.name.toLowerCase() !== 'refresh'),
      { name: 'Content-Security-Policy', value: DOCUMENT_CSP },
    ] };
  }, documentFilter, ['blocking', 'responseHeaders']);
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
    const send = message => {
      try {
        port.postMessage(message);
      } catch {
        disconnect();
      }
    };
    port.onMessage.addListener(message => {
      if (active !== connection || !message) return;
      if (message.type === 'audit-startup' && !connection.registered) {
        connection.registered = true;
        lastAuditRoute = validAuditRoute(message.auditRoute) ? message.auditRoute : undefined;
        resolveStartupRoute?.(lastAuditRoute);
        resolveStartupRoute = undefined;
        return;
      }
      if (!connection.registered) return;
      if (message.type === 'payment-owner') {
        const scope = connection.scope;
        if (message.epoch === scope.epoch && ['drive', 'watch-payment'].includes(scope.mode)) {
          connection.paymentOwner = Number.isSafeInteger(message.tabId) && message.tabId >= 0 ? { tabId: message.tabId } : null;
        }
        return;
      }
      if (message.type === 'activate') {
        const policy = connection.prepared;
        if (!policy || policy.epoch !== message.epoch) return;
        connection.prepared = undefined;
        lastAuditRoute = policy.auditRoute;
        connection.scope = { ...policy, abort: new AbortController() };
        send({ type: 'configured', epoch: policy.epoch });
        void drainAudits();
        return;
      }
      if (message.type !== 'configure' || !validAuditRoute(message.auditRoute) ||
          !/^[1-9][0-9]{0,14}$/.test(message.epoch) ||
          Number(message.epoch) <= connection.configurationEpoch) return;
      connection.configurationEpoch = Number(message.epoch);
      connection.prepared = undefined;
      connection.paymentOwner = null;
      connection.scope.abort.abort();
      connection.scope = {
        mode: 'stopped', epoch: connection.scope.epoch, auditRoute: connection.scope.auditRoute,
        abort: new AbortController(),
      };
      try {
        connection.prepared = normalizePolicy(message);
      } catch {
        return;
      }
      send({ type: 'prepared', epoch: message.epoch });
    });
    send({ type: 'listener-registered' });
    void drainAudits();
  }

  void drainAudits();
  connect();
}

// Watch uses the owner runtime. A view change needs no network access, so its
// lease cancels requests from that tab and requests Gecko cannot assign to a tab.
export function installWatchGuard(api, after = setTimeout) {
  const leases = new Set();
  let sequence = 0;
  blockRequests(api, details => {
    const hasTab = Number.isInteger(details.tabId) && details.tabId >= 0;
    let scope;
    for (const lease of leases) if (!hasTab || lease.tab === details.tabId) scope = lease;
    if (!scope) return undefined;
    const denial = { type: 'audit-denial', epoch: scope.id, id: String(++sequence),
      method: requestMethod(details.method), source: hasTab ? 'tab' : 'no-tab', reason: scope.reason };
    try { void api.runtime.sendNativeMessage('lemma.watch_settings', denial).catch(() => {}); }
    catch { /* The native peer may have exited. The request is still canceled. */ }
    return CANCEL;
  });

  api.runtime.onConnect.addListener(port => {
    const reason = {
      'lemma-watch-view': 'watch-view',
      'lemma-watch-restore': 'watch-restoration',
    }[port.name];
    const sender = port.sender;
    const tab = sender?.tab;
    if (!['watch-view', 'watch-restoration'].includes(reason) || sender?.id !== api.runtime.id ||
        sender.frameId !== 0 || tab?.incognito !== false || !Number.isInteger(tab.id) || tab.id < 0 ||
        !originOf(sender.url)) return;

    const lease = { tab: tab.id, id: String(++sequence), reason };
    leases.add(lease);
    let finishing = false;
    function settle() {
      leases.delete(lease);
      try { port.postMessage('settled'); }
      catch { /* The lease stays through the post-action window after disconnect. */ }
    }
    function finish(used) {
      if (finishing) return;
      finishing = true;
      if (used) after(settle, 3_000);
      else settle();
    }
    port.onMessage.addListener(message => {
      if (message === 'finished') finish(true);
      if (message === 'unused') finish(false);
    });
    port.onDisconnect.addListener(() => finish(true));
    try { port.postMessage('armed'); }
    catch { finish(true); }
  });
}

// SPDX-License-Identifier: MPL-2.0

function installOwnedRequestHold(api) {
  const sessions = new Map();
  const candidates = new Map();
  const cancel = { cancel: true };
  const mask = '••••';
  const methods = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);
  const holdTimeout = 140_000;
  const screenTimeout = 3_000;
  const receiptTimeout = 3_000;

  function freeTab(session) {
    if (sessions.get(session.tab) === session) sessions.delete(session.tab);
  }

  function close(session, disconnect = true) {
    if (session.closed) return;
    session.closed = true;
    freeTab(session);
    clearTimeout(session.timer);
    session.arm(false);
    for (const request of session.pending) reject(request);
    clearScreening(session);
    if (disconnect) session.port.disconnect();
  }

  function clearScreening(session) {
    if (session.screeningCleared) return;
    session.screeningCleared = true;
    try {
      void api.tabs.sendMessage(session.tab, { type: 'lemma-clear-held', token: session.token, page: session.page },
        { frameId: 0 }).catch(() => {});
    } catch { /* The original document may have already gone. */ }
  }

  function post(session, message) {
    if (session.closed) return;
    try {
      // A held preview contains nested field tuples, which GeckoBundle cannot marshal.
      session.port.postMessage(JSON.stringify(message));
    } catch {
      close(session);
    }
  }

  function reject(request) {
    takePendingRelease(request);
    request.session.pending.delete(request);
    request.retired = true;
    request.decide?.(cancel);
    request.followUp?.decide?.(cancel);
  }

  function retire(request) {
    const { session } = request;
    session.retiring = true;
    clearTimeout(session.timer);
    for (const other of session.pending) if (other !== request) reject(other);
    clearScreening(session);
    // A released request can have a browser receipt queued independently of the native port.
    if (!request.released || request.originalDelivered !== undefined) {
      completeRetirement(request, request.originalDelivered === true);
    } else {
      session.timer = setTimeout(() => completeRetirement(request, false), receiptTimeout);
    }
  }

  function completeRetirement(request, sent) {
    const { session } = request;
    clearTimeout(session.timer);
    reject(request);
    // The native owner asks us to close after consuming the acknowledgment.
    post(session, { type: 'retired', requestId: request.id, sent });
  }

  function matchClick(request) {
    const session = request.session;
    if (session.clickTime === undefined) return;
    const beforeClick = request.time < session.clickTime || request.time === session.clickTime && !request.afterClick;
    if (beforeClick || session.request && session.request !== request) {
      reject(request);
    } else if (request.decide && !session.request) {
      session.request = request;
      void preview(request);
    }
  }

  function stillHeld(request) {
    const { session } = request;
    return !session.closed && !request.retired && !request.released && Date.now() < session.expiresAt &&
      sessions.get(session.tab) === session && session.request === request && session.pending.has(request) &&
      candidates.get(request.id) === request;
  }

  async function screen(request, phase) {
    if (!stillHeld(request)) return null;
    const { session } = request;
    const expiresAt = Date.now() + screenTimeout;
    let timer;
    try {
      const screening = await Promise.race([
        api.tabs.sendMessage(session.tab, { type: 'lemma-mask-held', phase, token: session.token,
          page: session.page, requestId: request.id, url: request.url, fields: request.screenFields }, { frameId: 0 }),
        new Promise(resolve => { timer = setTimeout(resolve, screenTimeout); }),
      ]);
      const { requestId, masks, sourceVisible, cropProof } = screening ?? {};
      if (!stillHeld(request) || Date.now() >= expiresAt || requestId !== request.id || screening?.phase !== phase ||
          typeof cropProof !== 'string' || !/^[0-9-]{7,43}$/.test(cropProof) ||
          typeof sourceVisible !== 'boolean' || !Array.isArray(masks) || masks.length !== request.screenFields.length ||
          masks.some(pair => !Array.isArray(pair) || pair.length !== 2 || pair.some(value => typeof value !== 'boolean'))) {
        return null;
      }
      return { masks, sourceVisible, cropProof, expiresAt };
    } finally {
      clearTimeout(timer);
    }
  }

  async function preview(request) {
    const { session } = request;
    try {
      const url = new URL(request.url);
      const query = Array.from(url.searchParams, ([name, value]) => [name, value, 'form']);
      const fields = [...query, ...request.fields];
      if (url.search.length > 32_769 || fields.length > 40 || fields.some(([name, value]) => name.length > 160 || value.length > 512)) {
        close(session);
        return;
      }
      request.screenFields = fields;
      const screening = await screen(request, 'preview');
      if (!screening || !stillHeld(request)) {
        close(session);
        return;
      }
      const { masks, sourceVisible, cropProof } = screening;
      const masked = fields.map(([name, value, type], index) => {
        const [maskName, maskValue] = masks[index];
        return maskName || maskValue ? [maskName ? mask : name, mask, type, true] : [name, value, type];
      });
      request.containsCredentials = masked.some(field => field[3] === true);
      request.sourceVisible = sourceVisible;
      request.cropProof = cropProof;
      const queryFields = masked.slice(0, query.length);
      const queryRedacted = queryFields.some(field => field[3] === true);
      if (queryRedacted) url.search = '';
      post(session, { type: 'held', requestId: request.id, url: queryRedacted ? url.href : request.url,
        method: request.method, fields: masked.slice(query.length), sourceVisible, cropProof, ...(queryRedacted && { queryFields }) });
    } catch {
      close(session);
    }
  }

  async function release(request, confirmRelease) {
    const { session } = request;
    request.releaseChecking = true;
    try {
      const screening = await screen(request, 'release');
      if (session.retiring) return;
      if (!screening || screening.cropProof !== request.cropProof || Date.now() >= screening.expiresAt || !stillHeld(request) ||
          screening.masks.some(([name, value]) => name || value)) {
        close(session);
        return;
      }
      if (confirmRelease) {
        const reportedAt = performance.now();
        const timer = setTimeout(() => close(session), screening.expiresAt - Date.now());
        request.pendingRelease = { expiresAt: screening.expiresAt, reportedAt, timer };
      }
      post(session, { type: 'release-screened', requestId: request.id,
        sourceVisible: request.sourceVisible && screening.sourceVisible, cropProof: screening.cropProof });
      if (!confirmRelease) unblock(request, screening.expiresAt);
    } catch {
      if (!session.retiring) close(session);
    }
  }

  function takePendingRelease(request) {
    const pending = request.pendingRelease;
    if (pending) {
      request.pendingRelease = null;
      clearTimeout(pending.timer);
    }
    return pending;
  }

  function acceptReleaseGrant(request, grant) {
    const pending = takePendingRelease(request);
    if (!pending) return;
    // Counting from the screening report also covers time the grant spent in transit.
    if (grant.allow !== true || !Number.isSafeInteger(grant.expiresAtMs) ||
        !Number.isSafeInteger(grant.remainingMs) || grant.remainingMs <= 0 || grant.remainingMs > 60_000 ||
        performance.now() - pending.reportedAt >= grant.remainingMs) {
      close(request.session);
      return;
    }
    unblock(request, Math.min(pending.expiresAt, grant.expiresAtMs));
  }

  function unblock(request, expiresAt) {
    const { session } = request;
    if (!stillHeld(request) || Date.now() >= expiresAt) {
      close(session);
      return;
    }
    request.released = true;
    request.decide({ cancel: false });
    clearScreening(session);
  }

  async function refreshApproval(request, check) {
    const { session } = request;
    let cropProof;
    try {
      const screening = await screen(request, 'redisplay');
      if (screening && screening.cropProof === request.cropProof && Date.now() < screening.expiresAt &&
          stillHeld(request) && !request.releaseChecking && screening.sourceVisible === request.sourceVisible &&
          !screening.masks.some(([name, value]) => name || value)) cropProof = screening.cropProof;
    } catch { /* A suspended approval needs a fresh preview proof. */ }
    if (!session.retiring && request.approvalCheck === check) {
      post(session, { type: 'approval-refreshed', requestId: request.id, check, ...(cropProof && { cropProof }) });
    }
  }

  api.runtime.onMessage.addListener((message, sender) => {
    const tab = sender.tab?.id;
    if (message?.type === 'lemma-request-click') {
      const session = sessions.get(tab);
      // Gecko stamps webRequest events with integer Date.now(). An event in
      // the same millisecond is eligible only after the verified click arrived.
      const time = Math.floor(message.time);
      if (session && session.dispatchedAt && session.clickTime === undefined &&
          sender.frameId === 0 && sender.url === session.page && message.page === session.page &&
          message.token === session.token && Number.isFinite(time) && time >= session.dispatchedAt - 2 &&
          time <= Date.now() + 2 && Date.now() - time < 5_000) {
        session.clickTime = time;
        for (const request of session.pending) matchClick(request);
      }
      return undefined;
    }
    if (message?.type !== 'lemma-hold-request') return undefined;
    if (!Number.isInteger(tab) || tab < 0 || sender.frameId !== 0 || sessions.has(tab) ||
        !/^[a-f0-9-]{36}$/.test(message.token) || sender.url !== message.page) return Promise.resolve(false);
    const port = api.runtime.connectNative('lemma.request_hold');
    return new Promise(arm => {
      const session = { tab, port, arm, page: sender.url, token: message.token,
        source: new URL(sender.url).origin, request: null, pending: new Set(), expiresAt: Date.now() + holdTimeout };
      sessions.set(tab, session);
      session.timer = setTimeout(() => close(session), holdTimeout);
      port.onDisconnect.addListener(() => close(session, false));
      port.onMessage.addListener(reply => {
        if (reply?.type === 'close-port') {
          close(session);
          return;
        }
        if (session.closed || session.retiring) return;
        if (reply?.type === 'retire' && session.request && reply.requestId === session.request.id) {
          retire(session.request);
        } else if (reply?.type === 'bound' && session.endpoint === undefined) {
          session.endpoint = new URL(reply.endpoint);
          session.method = reply.method;
          session.form = reply.form === true;
          arm(true);
        } else if (reply?.type === 'dispatch' && session.endpoint && !session.dispatchedAt) {
          session.dispatchedAt = Date.now();
          post(session, { type: 'dispatch' });
        } else if (reply?.type === 'approval-refresh' && session.request && session.request.id === reply.requestId) {
          const request = session.request;
          if (!request.cropProof || request.releaseChecking || !stillHeld(request) ||
              !Number.isSafeInteger(reply.check) || reply.check <= (request.approvalCheck ?? 0)) return;
          request.approvalCheck = reply.check;
          void refreshApproval(request, reply.check);
        } else if (reply?.type === 'decision' && session.request?.decide && reply.requestId === session.request.id) {
          const request = session.request;
          if (reply.allow !== true || request.containsCredentials !== false) close(session);
          else if (!request.releaseChecking && !request.released) void release(request, reply.confirmRelease === true);
        } else if (reply?.type === 'release-authorized' && session.request && reply.requestId === session.request.id &&
            reply.token === session.token) {
          acceptReleaseGrant(session.request, reply);
        } else if (reply?.type === 'redirect-decision' && session.request && reply.requestId === session.request.id) {
          const followUp = session.request.followUp;
          if (!followUp || followUp.hop !== reply.hop || followUp.allowed !== undefined) return;
          followUp.allowed = reply.allow === true;
          followUp.decide(followUp.allowed ? { cancel: false } : cancel);
        }
      });
      post(session, { type: 'bind', token: message.token, page: sender.url, tab });
    });
  });

  function bodyFields(body, nativeForm) {
    if (!body || body.error) return null;
    if (body.formData) {
      // Gecko decodes canonical HTML form serialization. Its parsed formData is
      // lossy for a script-supplied raw field value containing a literal '='.
      if (!nativeForm) return null;
      const fields = [];
      for (const [name, values] of Object.entries(body.formData)) {
        if (!Array.isArray(values) || values.some(value => typeof value !== 'string') || fields.length + values.length > 40) return null;
        for (const value of values) fields.push([name, value, 'form']);
      }
      return fields;
    }
    if (!Array.isArray(body.raw) || body.raw.some(part => part.truncated || part.file)) return null;
    if (body.raw.length === 0) return [];
    const buffers = body.raw.map(part => part.bytes);
    const length = buffers.reduce((bytes, part) => bytes + (part?.byteLength ?? 0), 0);
    if (length > 32_768 || buffers.some(part => !(part instanceof ArrayBuffer))) return null;
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const part of buffers) {
      bytes.set(new Uint8Array(part), offset);
      offset += part.byteLength;
    }
    try {
      const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
      if (!text) return [];
      const payload = JSON.parse(text);
      // Canonical flat JSON provides unambiguous fields and excludes duplicate keys.
      if (!payload || Array.isArray(payload) || typeof payload !== 'object' || JSON.stringify(payload) !== text) return null;
      const fields = Object.entries(payload);
      if (fields.length > 40 || fields.some(([, value]) => value !== null && !['string', 'number', 'boolean'].includes(typeof value))) return null;
      return fields.map(([name, value]) => [name, JSON.stringify(value), value === null ? 'null' : typeof value]);
    } catch {
      return null;
    }
  }

  function before(details) {
    const pending = candidates.get(details.requestId);
    if (pending) return beforeFollowUp(pending, details);
    const session = sessions.get(details.tabId);
    if (!session) {
      if (details.tabId >= 0) return undefined;
      const source = details.originUrl ?? details.documentUrl;
      return source && [...sessions.values()].some(active => new URL(source).origin === active.source) ? cancel : undefined;
    }
    if (!session.dispatchedAt || session.request || session.pending.size >= 8 || details.frameId !== 0 ||
        !Number.isFinite(details.timeStamp) || details.timeStamp < session.dispatchedAt ||
        session.clickTime !== undefined && details.timeStamp < session.clickTime ||
        !['main_frame', 'xmlhttprequest'].includes(details.type)) return cancel;
    const url = new URL(details.url);
    const source = details.originUrl ?? details.documentUrl;
    if (!source || new URL(source).origin !== session.source || url.origin !== session.endpoint.origin) return cancel;
    const method = details.method;
    if (method !== session.method || url.pathname !== session.endpoint.pathname ||
        method !== 'GET' && url.search !== session.endpoint.search ||
        (session.form ? details.type !== 'main_frame' : !methods.has(method) || details.type !== 'xmlhttprequest')) return cancel;

    const fields = method === 'GET' ? [] : bodyFields(details.requestBody, session.form);
    if (!fields || fields.some(([name, value]) => name.length > 160 || value.length > 512)) return cancel;
    const encoding = method === 'GET' ? null : details.requestBody.formData
      ? 'application/x-www-form-urlencoded' : 'application/json';
    const request = { id: details.requestId, session, url: details.url, method, fields, encoding,
      time: details.timeStamp, afterClick: session.clickTime !== undefined, released: false };
    session.pending.add(request);
    candidates.set(request.id, request);
    return undefined;
  }

  function isOriginal(request, details) {
    return request.released && !request.followUp && request.url === details.url && request.method === details.method &&
      request.session.tab === details.tabId && details.frameId === 0;
  }

  function hasHttpResponse(details) {
    return !details.fromCache && Number.isInteger(details.statusCode) && details.statusCode >= 200 && details.statusCode < 600;
  }

  function recordDelivery(request) {
    if (request.originalDelivered) return;
    request.originalDelivered = true;
    if (request.session.retiring) {
      completeRetirement(request, true);
      return;
    }
    // A response receipt starts the original guard's post-check. Any redirect
    // retains its own exact request ID and read policy.
    freeTab(request.session);
    post(request.session, { type: 'delivered', requestId: request.id });
  }

  function responseHeaders(details) {
    const request = candidates.get(details.requestId);
    if (request && !request.retired && isOriginal(request, details) && hasHttpResponse(details)) {
      recordDelivery(request);
    }
  }

  function redirected(details) {
    const request = candidates.get(details.requestId);
    if (!request || request.retired || !request.released) return;
    const previous = request.followUp;
    const original = !request.originalRedirected && isOriginal(request, details);
    if (!original && !(previous?.allowed && previous.headersSeen && previous.url === details.url && previous.method === details.method)) return;
    if (!Number.isInteger(details.statusCode) || details.statusCode < 300 || details.statusCode >= 400) return;
    const session = request.session;
    if (original) {
      if (!hasHttpResponse(details)) return;
      request.originalRedirected = true;
      recordDelivery(request);
    } else settleRead(request, true);
    const hop = (previous?.hop ?? 0) + 1;
    if (session.closed || session.retiring || hop > 8) return;
    try {
      const url = new URL(details.redirectUrl);
      url.hash = '';
      if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) return;
      request.expectedHop = { from: details.url, url: url.href, hop };
    } catch { /* The original HTTP response still confirms delivery. */ }
  }

  function beforeFollowUp(request, details) {
    const hop = request.expectedHop;
    if (!hop || request.retired || !request.originalDelivered || details.tabId !== request.session.tab || details.frameId !== 0 ||
        details.url !== hop.url || !['GET', 'HEAD'].includes(details.method)) return cancel;
    request.expectedHop = null;
    return new Promise(decide => {
      request.followUp = { ...hop, method: details.method, decide };
      post(request.session, { type: 'redirect', requestId: request.id, hop: hop.hop, from: hop.from,
        url: hop.url, method: details.method });
    });
  }

  function beforeHeaders(details) {
    const request = candidates.get(details.requestId);
    if (!request) return sessions.has(details.tabId) ? cancel : undefined;
    if (request.retired || request.session.retiring) return cancel;
    const followUp = request.followUp;
    if (followUp) {
      if (!followUp.allowed || followUp.headersSeen || details.url !== followUp.url ||
          details.method !== followUp.method) return cancel;
      followUp.headersSeen = true;
      return undefined;
    }
    if (request.decide || request.url !== details.url || request.method !== details.method) return cancel;
    if (request.encoding) {
      const values = details.requestHeaders?.filter(header => header.name.toLowerCase() === 'content-type') ?? [];
      if (values.length !== 1 || values[0].value?.split(';')[0].trim().toLowerCase() !== request.encoding) return cancel;
    }
    return new Promise(decide => {
      request.decide = decide;
      matchClick(request);
    });
  }

  function settled(details, completed) {
    const request = candidates.get(details.requestId);
    if (!request) return;
    const { session } = request;
    const original = isOriginal(request, details);
    if (session.retiring && !request.retired && !original) return;
    candidates.delete(request.id);
    session.pending.delete(request);
    if (request.retired || session.request !== request) return;
    if (request.pendingRelease) reject(request);
    const sent = completed && original && hasHttpResponse(details);
    if (session.retiring) {
      completeRetirement(request, sent);
      return;
    }
    freeTab(session);
    const read = request.followUp;
    settleRead(request, completed && read?.headersSeen && details.url === read.url);
    const delivered = request.originalDelivered === true;
    if (!delivered) request.originalDelivered = sent;
    post(session, { type: 'settled', requestId: request.id, ...(delivered ? {} : { sent }) });
  }

  function settleRead(request, sent) {
    const read = request.followUp;
    if (!read?.allowed || read.settled) return;
    read.settled = true;
    post(request.session, { type: 'redirect-settled', requestId: request.id, hop: read.hop, sent: Boolean(sent) });
  }

  const filter = { urls: ['http://*/*', 'https://*/*'] };
  api.webRequest.onBeforeRequest.addListener(before, filter, ['blocking', 'requestBody']);
  api.webRequest.onBeforeSendHeaders.addListener(beforeHeaders, filter, ['blocking', 'requestHeaders']);
  api.webRequest.onHeadersReceived.addListener(responseHeaders, filter);
  api.webRequest.onBeforeRedirect.addListener(redirected, filter);
  api.webRequest.onCompleted.addListener(details => settled(details, true), filter);
  api.webRequest.onErrorOccurred.addListener(details => settled(details, false), filter);
}

if (typeof browser !== 'undefined') installOwnedRequestHold(browser);

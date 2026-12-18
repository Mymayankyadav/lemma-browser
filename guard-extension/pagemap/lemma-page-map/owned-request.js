// SPDX-License-Identifier: MPL-2.0

function installOwnedRequestHold(api) {
  const sessions = new Map();
  const candidates = new Map();
  const cancel = { cancel: true };
  const mask = '••••';
  const methods = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);
  const captureMethods = new Set(['POST', 'PUT', 'PATCH']);
  const workerProofs = new Set(['proof-channel', 'proof-channel-context', 'proof-worker-flag', 'proof-document',
    'proof-private-partition', 'proof-principal', 'proof-scope', 'proof-registration', 'proof-controller', 'proof-proved']);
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
      void api.tabs.sendMessage(session.tab, { type: 'lemma-clear-held', token: session.token, page: session.page,
        ...(session.frame !== 0 ? { documentId: session.documentId } : {}) }, { frameId: session.frame }).catch(() => {});
      if (session.frame !== 0) void api.tabs.sendMessage(session.tab, {
        type: 'lemma-clear-held', token: session.token, page: session.hostPage,
      }, { frameId: 0 }).catch(() => {});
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

  function workerTrace(session, phase) {
    if (session.workerProofTrace) post(session, { type: 'worker-proof', phase });
  }

  function reject(request) {
    takePendingRelease(request);
    request.session.pending.delete(request);
    request.retired = true;
    request.networkRelease?.(false);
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
    if (session.clickTime === undefined) {
      if (request.fields) workerTrace(session, 'waiting-for-click');
      return;
    }
    const beforeClick = request.time < session.clickTime || request.time === session.clickTime && !request.afterClick;
    if (beforeClick || session.request && session.request !== request) {
      workerTrace(session, 'click-refused');
      reject(request);
    } else if (request.decide && request.fields && !session.request) {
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
      const evidence = { phase, token: session.token, requestId: request.id, url: request.url, fields: request.screenFields };
      const [screening, parent] = await Promise.race([
        Promise.all([
          api.tabs.sendMessage(session.tab, { type: 'lemma-mask-held', ...evidence, page: session.page,
            ...(session.frame !== 0 ? { documentId: session.documentId } : {}),
            ...(session.cooperative && { cooperative: true }), ...(request.worker && { worker: true }) }, { frameId: session.frame }),
          session.frame !== 0 ? api.tabs.sendMessage(session.tab,
            { type: 'lemma-mask-frame-parent', ...evidence, page: session.hostPage }, { frameId: 0 }) : null,
        ]),
        new Promise(resolve => { timer = setTimeout(resolve, screenTimeout); }),
      ]) ?? [];
      const { requestId, masks, sourceVisible, cropProof } = screening ?? {};
      const validMasks = value => Array.isArray(value) && value.length === request.screenFields.length &&
        value.every(pair => Array.isArray(pair) && pair.length === 2 && pair.every(bit => typeof bit === 'boolean'));
      if (!stillHeld(request) || Date.now() >= expiresAt || requestId !== request.id || screening?.phase !== phase ||
          typeof cropProof !== 'string' || !/^[0-9-]{7,43}$/.test(cropProof) ||
          typeof sourceVisible !== 'boolean' || !validMasks(masks)) {
        return null;
      }
      if (session.frame !== 0) {
        if (parent?.requestId !== requestId || parent?.phase !== phase || parent?.cropProof !== cropProof ||
            typeof parent?.sourceVisible !== 'boolean' || !validMasks(parent.masks)) return null;
        return { masks: masks.map(([a, b], index) => [a || parent.masks[index][0], b || parent.masks[index][1]]),
          sourceVisible: sourceVisible && parent.sourceVisible, cropProof, expiresAt };
      }
      return { masks, sourceVisible, cropProof, expiresAt };
    } finally {
      clearTimeout(timer);
    }
  }

  async function preview(request) {
    const { session } = request;
    workerTrace(session, 'preview-started');
    try {
      const url = new URL(request.url);
      const query = Array.from(url.searchParams, ([name, value]) => [name, value, 'form']);
      const fields = [...query, ...request.fields];
      if (url.search.length > 32_769 || fields.length > 40 || fields.some(([name, value]) => name.length > 160 || value.length > 512)) {
        workerTrace(session, 'preview-refused');
        close(session);
        return;
      }
      request.screenFields = fields;
      const screening = await screen(request, 'preview');
      if (!screening || !stillHeld(request)) {
        workerTrace(session, 'preview-refused');
        close(session);
        return;
      }
      const { masks, sourceVisible, cropProof } = screening;
      const masked = fields.map(([name, value, type], index) => {
        const [maskName, maskValue] = masks[index];
        const valueType = type === 'text' ? 'form' : type;
        return maskName || maskValue ? [maskName ? mask : name, mask, valueType, true] : [name, value, valueType];
      });
      request.containsCredentials = masked.some(field => field[3] === true);
      request.sourceVisible = sourceVisible;
      request.cropProof = cropProof;
      const queryFields = masked.slice(0, query.length);
      const queryRedacted = queryFields.some(field => field[3] === true);
      if (queryRedacted) url.search = '';
      workerTrace(session, 'preview-ready');
      post(session, { type: 'held', requestId: request.id, url: queryRedacted ? url.href : request.url,
        method: request.method, ...(session.cooperative && { tab: request.tab, worker: request.worker }), fields: masked.slice(query.length),
        sourceVisible, cropProof, ...(queryRedacted && { queryFields }) });
    } catch {
      workerTrace(session, 'preview-refused');
      close(session);
    }
  }

  async function checkReleaseScreen(request, phase, sourceVisible) {
    const screening = await screen(request, phase);
    if (!screening || screening.cropProof !== request.cropProof || screening.masks.some(([name, value]) => name || value) ||
        sourceVisible !== undefined && screening.sourceVisible !== sourceVisible ||
        request.worker && !await ownsWorker(request.session, request.id)) return null;
    return stillHeld(request) && Date.now() < screening.expiresAt ? screening : null;
  }

  async function release(request, confirmRelease) {
    const { session } = request;
    request.releaseChecking = true;
    try {
      const screening = await checkReleaseScreen(request, 'release');
      if (session.retiring) return;
      if (!screening) { close(session); return; }
      const sourceVisible = request.sourceVisible && screening.sourceVisible;
      if (!session.form && request.method === 'GET' && !sourceVisible) { close(session); return; }
      const report = { type: 'release-screened', requestId: request.id, sourceVisible, cropProof: screening.cropProof };
      let expiresAt = screening.expiresAt;
      if (session.cooperative) {
        let timer;
        const networkDecision = new Promise(resolve => {
          request.networkRelease = resolve;
          timer = setTimeout(() => resolve(false), expiresAt - Date.now());
        });
        post(session, report);
        const approved = await networkDecision;
        clearTimeout(timer);
        request.networkRelease = null;
        if (session.retiring) return;
        if (approved !== true || !stillHeld(request) || Date.now() >= expiresAt) { close(session); return; }
        // B13 must durably audit the vote before the final document and worker checks.
        const finalScreen = await checkReleaseScreen(request, 'final-release', screening.sourceVisible);
        if (session.retiring) return;
        if (!finalScreen) { close(session); return; }
        expiresAt = Math.min(expiresAt, finalScreen.expiresAt);
      }
      if (!stillHeld(request) || Date.now() >= expiresAt) { close(session); return; }
      if (confirmRelease) {
        const reportedAt = performance.now();
        const timer = setTimeout(() => close(session), expiresAt - Date.now());
        request.pendingRelease = { expiresAt, reportedAt, timer };
        // A cooperative vote alone never requests or spends a passkey grant.
        post(session, session.cooperative ? { ...report, type: 'release-final-screened' } : report);
      } else {
        if (!session.cooperative) post(session, report);
        unblock(request, expiresAt);
      }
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
        !Number.isSafeInteger(grant.remainingMs) || grant.remainingMs <= 0 || grant.remainingMs > 60_000) {
      close(request.session);
      return;
    }
    unblock(request, Math.min(pending.expiresAt, grant.expiresAtMs), pending.reportedAt + grant.remainingMs);
  }

  function unblock(request, expiresAt, monotonicDeadline) {
    const { session } = request;
    if (!stillHeld(request) || Date.now() >= expiresAt ||
        monotonicDeadline !== undefined && performance.now() >= monotonicDeadline) {
      close(session);
      return;
    }
    if (request.early && monotonicDeadline !== undefined) request.releaseDeadline = { expiresAt, monotonicDeadline };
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
          sender.frameId === session.frame && sender.url === session.page && message.page === session.page &&
          (session.frame === 0 || sender.id === api.runtime.id && message.documentId === session.documentId) &&
          message.token === session.token && Number.isFinite(time) && time >= session.dispatchedAt - 2 &&
          time <= Date.now() + 2 && Date.now() - time < 5_000) {
        session.clickTime = time;
        workerTrace(session, 'click-observed');
        for (const request of session.pending) matchClick(request);
      }
      return undefined;
    }
    if (message?.type !== 'lemma-hold-request') return undefined;
    const frame = sender.frameId;
    const child = Number.isInteger(frame) && frame > 0;
    if (child && (sender.id !== api.runtime.id || !/^[0-9a-f-]{36}$/.test(message.documentId) ||
        !originOf(message.hostPage) || !originOf(sender.url))) return Promise.resolve(false);
    if (!Number.isInteger(tab) || tab < 0 || frame !== 0 && !child || sessions.has(tab) ||
        !/^[a-f0-9-]{36}$/.test(message.token) || sender.url !== message.page) return Promise.resolve(false);
    const port = api.runtime.connectNative('lemma.request_hold');
    return new Promise(arm => {
      const session = { tab, port, arm, page: sender.url, hostPage: message.hostPage, token: message.token, frame, documentId: message.documentId,
        source: new URL(sender.url).origin, controller: message.controller, request: null, pending: new Set(),
        expiresAt: Date.now() + holdTimeout };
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
          if (child && (!session.form || !['GET', 'POST'].includes(session.method) ||
              reply.cooperative === true || reply.worker === true || reply.captureLiveWrite === true)) {
            close(session);
            return;
          }
          session.captureLiveWrite = !session.form && reply.captureLiveWrite === true;
          session.cooperative = reply.cooperative === true && (!session.form || session.method === 'POST');
          session.worker = session.captureLiveWrite && reply.worker === true &&
            originOf(session.controller) === session.source;
          session.workerProofTrace = reply.workerProofTrace === true;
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
          const signedRoute = session.cooperative && (session.form || session.method === 'DELETE');
          if (reply.allow !== true || request.containsCredentials !== false || signedRoute && reply.confirmRelease !== true) close(session);
          else if (!request.releaseChecking && !request.released) void release(request, reply.confirmRelease === true);
        } else if (reply?.type === 'network-release' && session.cooperative && session.request?.id === reply.requestId) {
          session.request.networkRelease?.(reply.allow === true);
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
      post(session, { type: 'bind', token: message.token, page: child ? message.hostPage : sender.url, tab,
        ...(child ? { frameId: frame, frameOrigin: session.source, documentId: session.documentId } : {}) });
    });
  });

  function bodyPreview(body, nativeForm, allowText) {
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
      return { 'application/x-www-form-urlencoded': fields };
    }
    if (!Array.isArray(body.raw) || body.raw.some(part => part.truncated || part.file)) return null;
    const buffers = body.raw.map(part => part.bytes);
    const length = buffers.reduce((bytes, part) => bytes + (part?.byteLength ?? 0), 0);
    if (length > 32_768 || buffers.some(part => !(part instanceof ArrayBuffer))) return null;
    const bytes = new Uint8Array(length);
    let offset = 0;
    for (const part of buffers) {
      bytes.set(new Uint8Array(part), offset);
      offset += part.byteLength;
    }
    let text;
    try { text = new TextDecoder('utf-8', { fatal: true }).decode(bytes); } catch { return null; }
    const previews = {};
    if (allowText && text.length <= 512) previews['text/plain'] = [['Request body', text, 'text']];
    if (!text) previews['application/json'] = [];
    else {
      try {
        const payload = JSON.parse(text);
        // Canonical flat JSON provides unambiguous fields and excludes duplicate keys.
        if (payload && !Array.isArray(payload) && typeof payload === 'object' && JSON.stringify(payload) === text) {
          const entries = Object.entries(payload);
          if (entries.length <= 40 && entries.every(([, value]) => value === null || ['string', 'number', 'boolean'].includes(typeof value))) {
            previews['application/json'] = entries.map(([name, value]) => [name, JSON.stringify(value), value === null ? 'null' : typeof value]);
          }
        }
      } catch { /* A supported text body can still be previewed under its declared encoding. */ }
    }
    for (const [encoding, fields] of Object.entries(previews)) {
      if (fields.some(([name, value]) => name.length > 160 || value.length > 512)) delete previews[encoding];
    }
    return Object.keys(previews).length ? previews : null;
  }

  function originOf(address) {
    try { return new URL(address).origin; } catch { return null; }
  }

  async function ownsWorker(session, id) {
    if (!session.worker) return false;
    workerTrace(session, 'proof-started');
    let proof;
    try {
      proof = await api.lemmaWorkerRequest.prove(id, session.tab, session.page, session.controller);
    } catch { /* The experiment may be unavailable for this request. */ }
    workerTrace(session, workerProofs.has(proof) ? proof : 'proof-unavailable');
    return proof === 'proof-proved';
  }

  function before(details) {
    const pending = candidates.get(details.requestId);
    if (pending) return beforeFollowUp(pending, details);
    const session = sessions.get(details.tabId);
    if (session) return capture(session, details, false);
    if (details.tabId !== -1) return undefined;
    const source = originOf(details.originUrl ?? details.documentUrl);
    const possibleOwners = [...sessions.values()].filter(active => active.source === source);
    if (!possibleOwners.length) return undefined;
    const [owner] = possibleOwners;
    if (possibleOwners.length === 1 && captureMethods.has(details.method)) workerTrace(owner, 'candidate-observed');
    if (possibleOwners.length !== 1 || !owner.dispatchedAt || !owner.worker || details.type !== 'xmlhttprequest' ||
        !captureMethods.has(details.method) || ![-1, 0].includes(details.frameId)) {
      if (possibleOwners.length === 1 && captureMethods.has(details.method)) workerTrace(owner, 'candidate-ineligible');
      return cancel;
    }
    const afterClick = owner.clickTime !== undefined;
    return ownsWorker(owner, details.requestId).then(owned => owned ? capture(owner, details, true, afterClick) : cancel);
  }

  function capture(session, details, worker, afterClick = session.clickTime !== undefined) {
    const refuse = phase => {
      workerTrace(session, phase);
      return cancel;
    };
    if (sessions.get(session.tab) !== session || !session.dispatchedAt || session.request || session.pending.size >= 8 ||
        !worker && details.frameId !== session.frame || candidates.has(details.requestId) ||
        !Number.isFinite(details.timeStamp) || details.timeStamp < session.dispatchedAt ||
        session.clickTime !== undefined && (details.timeStamp < session.clickTime ||
          details.timeStamp === session.clickTime && !afterClick)) return refuse('capture-refused');
    const url = new URL(details.url);
    if (originOf(details.originUrl ?? details.documentUrl) !== session.source || url.origin !== session.endpoint.origin ||
        url.username || url.password || url.hash) return refuse('capture-refused');
    const method = details.method;
    if (session.captureLiveWrite) {
      if (!captureMethods.has(method) || !['xmlhttprequest', 'beacon'].includes(details.type)) return cancel;
    } else if (session.form) {
      const documentType = session.frame === 0 ? 'main_frame' : 'sub_frame';
      if (session.frame !== 0 && ![details.originUrl, details.documentUrl].some(address =>
        typeof address === 'string' && address.split('#', 1)[0] === session.page.split('#', 1)[0])) return cancel;
      if (method !== session.method || details.type !== documentType || url.pathname !== session.endpoint.pathname ||
          method !== 'GET' && url.search !== session.endpoint.search) return refuse('capture-refused');
    } else if (method !== session.method || url.href !== session.endpoint.href ||
        (method === 'GET' ? details.type !== 'main_frame' : !methods.has(method) || details.type !== 'xmlhttprequest')) return refuse('capture-refused');

    const allowText = session.captureLiveWrite || session.cooperative && !session.form && method !== 'DELETE';
    const previews = method === 'GET' ? null : bodyPreview(details.requestBody, session.form, allowText);
    if (method !== 'GET' && !previews) return refuse('body-refused');
    const request = { id: details.requestId, session, url: details.url, method, previews, worker,
      tab: details.tabId, frame: details.frameId, time: details.timeStamp, afterClick, released: false };
    session.pending.add(request);
    candidates.set(request.id, request);
    if (session.cooperative) {
      request.early = true;
      return new Promise(decide => {
        request.decide = decide;
        if (method === 'GET') {
          request.fields = [];
          matchClick(request);
          return;
        }
        Promise.resolve().then(() => api.lemmaWorkerRequest.contentType(request.id)).then(encoding => {
          if (session.closed || request.retired) { reject(request); return; }
          if (!Object.hasOwn(previews, encoding)) {
            workerTrace(session, 'mime-refused');
            reject(request);
            return;
          }
          request.encoding = encoding;
          request.fields = previews[encoding];
          workerTrace(session, 'mime-read');
          matchClick(request);
        }).catch(() => {
          workerTrace(session, 'mime-refused');
          reject(request);
        });
      });
    }
    return undefined;
  }

  function isOriginal(request, details) {
    return request.released && !request.followUp && request.url === details.url && request.method === details.method &&
      request.tab === details.tabId && request.frame === details.frameId;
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
    if (!hop || request.retired || !request.originalDelivered || details.tabId !== request.tab || details.frameId !== request.frame ||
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
    if (request.early) {
      if (!isOriginal(request, details) || request.earlyHeadersSeen) return cancel;
      const deadline = request.releaseDeadline;
      // B13 and Gecko may still be finishing earlier callbacks after the grant is consumed.
      if (deadline && (Date.now() >= deadline.expiresAt || performance.now() >= deadline.monotonicDeadline)) {
        close(request.session);
        return cancel;
      }
      if (request.method !== 'GET') {
        const headers = details.requestHeaders?.filter(header => header.name.toLowerCase() === 'content-type') ?? [];
        const encoding = headers.length === 1 ? headers[0].value?.split(';')[0].trim().toLowerCase() : null;
        if (encoding !== request.encoding) return cancel;
      }
      request.earlyHeadersSeen = true;
      return undefined;
    }
    if (request.decide || request.url !== details.url || request.method !== details.method ||
        request.tab !== details.tabId || request.frame !== details.frameId) return cancel;
    if (request.previews) {
      const values = details.requestHeaders?.filter(header => header.name.toLowerCase() === 'content-type') ?? [];
      const encoding = values.length === 1 ? values[0].value?.split(';')[0].trim().toLowerCase() : null;
      if (!Object.hasOwn(request.previews, encoding)) return cancel;
      request.fields = request.previews[encoding];
    } else request.fields = [];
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
    if (!request.released) reject(request);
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

// SPDX-License-Identifier: MPL-2.0

let lemmaNativePort = null;
let shown = true;
let canRetry = true;
let requestHold = null;
const requestHoldTimeout = 140_000;

function forgetRequestHold(hold = requestHold) {
  if (!hold || hold !== requestHold) return;
  clearTimeout(hold.timer);
  requestHold = null;
}

function ownsRequestHold(hold) {
  return shown && requestHold === hold && hold.page === location.href && Date.now() < hold.expiresAt &&
    hold.document === document && hold.root === document.documentElement && document.lemmaInputBoundary?.captures() === true;
}

function reportOrigin(port, visible) {
  if (port && shown && lemmaNativePort === port) {
    port.postMessage({ event: 'origin-visibility', visible, document: location.href });
  }
}

function collectRequestSecrets(hold) {
  try {
    const secrets = pagePrivacy.canInspectShadows() && lemmaPageMap.redactionSecrets();
    if (secrets) {
      for (const value of secrets) hold.secrets.add(value);
      reportOrigin(lemmaNativePort, Boolean(pagePrivacy.safeUrl(location.origin, null, hold.secrets)));
      return true;
    }
  } catch { /* The request and its origin require redaction evidence. */ }
  reportOrigin(lemmaNativePort, false);
  return false;
}

browser.runtime.onMessage.addListener((message, sender) => {
  if (sender.id !== browser.runtime.id || sender.tab) return undefined;
  const hold = requestHold;
  if (!hold || hold.token !== message?.token || hold.page !== message.page) return undefined;
  if (message.type === 'lemma-clear-held') {
    forgetRequestHold(hold);
    return undefined;
  }
  if (message.type !== 'lemma-mask-held' || !hold.clicked || !ownsRequestHold(hold)) return undefined;
  const { phase, requestId, url, fields } = message;
  if (typeof requestId !== 'string' || requestId.length < 1 || requestId.length > 128 || typeof url !== 'string' ||
      url.length > 65_536 || !Array.isArray(fields) || fields.length > 40 || fields.some(field => !Array.isArray(field) ||
      field.length !== 3 || typeof field[0] !== 'string' || field[0].length > 160 ||
      typeof field[1] !== 'string' || field[1].length > 512 || typeof field[2] !== 'string' || field[2].length > 7)) {
    return undefined;
  }
  try {
    const address = new URL(url);
    if (address.origin.length + address.pathname.length > 8_192) return undefined;
    const binding = JSON.stringify([requestId, url, fields]);
    if (phase === 'preview' && !hold.binding) hold.binding = binding;
    else if (phase === 'release' && hold.binding === binding && !hold.releaseChecked) hold.releaseChecked = true;
    else return undefined;
    // Merge live values with those seen at arm, click and preview. Only the
    // masks and source visibility can cross the content-script boundary.
    if (!collectRequestSecrets(hold) || !pagePrivacy.safeUrl(url, null, hold.secrets) || !ownsRequestHold(hold)) return undefined;
    const matchesSecret = value => pagePrivacy.containsCredential(value, hold.secrets);
    const masks = fields.map(([name, value, type]) => [
      matchesSecret(name), matchesSecret(value) || type === 'string' && matchesSecret(JSON.parse(value)),
    ]);
    const sourceVisible = Boolean(pagePrivacy.safeUrl(location.origin, null, hold.secrets));
    return Promise.resolve({ requestId, phase, masks, sourceVisible });
  } catch { return undefined; }
});

function connectLemmaPage() {
  if (!shown || lemmaNativePort) return;
  const port = browser.runtime.connectNative('lemma.page_map');
  lemmaNativePort = port;
  const refreshOrigin = () => {
    if (!shown || lemmaNativePort !== port) return;
    try {
      const secrets = lemmaPageMap.redactionSecrets();
      reportOrigin(port, Boolean(secrets && pagePrivacy.safeUrl(location.origin, null, secrets)));
    } catch { reportOrigin(port, false); }
  };
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', refreshOrigin, { once: true });
  } else refreshOrigin();
  document.addEventListener('input', refreshOrigin, true);
  port.onMessage.addListener(async message => {
    if (!shown || lemmaNativePort !== port || !Number.isSafeInteger(message?.request) || message.request < 1) return;
    const { request, operation, options } = message;
    try {
      let data;
      if (operation === 'read') data = await lemmaPageMap.read(options);
      else if (operation === 'read-validate') data = lemmaPageMap.validateRead(options.snapshot);
      else if (operation === 'screenshot-mask') data = lemmaPageMap.screenshotMask();
      else if (operation === 'capture-begin') data = await lemmaPageCapture.begin(options.crop, options.readSnapshot);
      else if (operation === 'capture-end') data = lemmaPageCapture.end(options.id);
      else if (operation === 'hold-request') {
        const hold = { token: options.token, page: location.href, document, root: document.documentElement,
          secrets: new Set(), clicked: false, expiresAt: Date.now() + requestHoldTimeout };
        forgetRequestHold();
        requestHold = hold;
        data = ownsRequestHold(hold) && collectRequestSecrets(hold);
        if (data) {
          hold.timer = setTimeout(() => forgetRequestHold(hold), requestHoldTimeout);
          data = await browser.runtime.sendMessage({ type: 'lemma-hold-request', token: hold.token, page: hold.page });
          data = data === true && ownsRequestHold(hold);
        }
        if (!data) forgetRequestHold(hold);
      } else if (operation.startsWith('input-')) {
        const hold = requestHold;
        if (operation === 'input-prove' && !await lemmaPageInput.bindNativeEditor(options.ticket)) {
          data = 'sensitive';
        } else data = lemmaPageInput.handle(operation, options, event => {
          if (!shown || lemmaNativePort !== port) return;
          if (event.event === 'request-click') {
            if (!hold || hold.clicked || !ownsRequestHold(hold) || !collectRequestSecrets(hold)) return;
            hold.clicked = true;
            void browser.runtime.sendMessage({ type: 'lemma-request-click', token: hold.token, page: hold.page, time: event.time })
              .catch(() => {});
          } else port.postMessage({ ...event, document: location.href });
        });
        if (operation === 'input-validate' && data && !data.already) {
          // Give Gecko a paint after the embedded hit-test surfaces were disabled.
          await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
          data = await lemmaPageInput.fenceEmbeddedInput(options.ticket) ? lemmaPageInput.handle('input-hit', options) : null;
        }
        if (operation === 'input-origins') reportOrigin(port, data?.source === true);
        else if (operation === 'input-prepare' || operation === 'input-hit' || operation === 'input-validate') {
          reportOrigin(port, Boolean(data?.displaySource));
        } else if (operation === 'input-effect' || operation === 'input-commit') {
          refreshOrigin();
        }
      }
      else return;
      if (shown && lemmaNativePort === port) port.postMessage({ request, ok: true, data, document: location.href });
    } catch {
      if (shown && lemmaNativePort === port) port.postMessage({ request, ok: false, document: location.href });
    }
  });
  port.onDisconnect.addListener(() => {
    document.removeEventListener('input', refreshOrigin, true);
    if (lemmaNativePort !== port) return;
    lemmaPageCapture.clear();
    lemmaPageInput.retire();
    // Gecko detaches the mapper at navigation start. The verified document can
    // still screen its assembled form request until it actually leaves.
    if (!requestHold?.clicked) forgetRequestHold();
    lemmaNativePort = null;
    if (shown && canRetry) {
      canRetry = false;
      setTimeout(connectLemmaPage, 75);
    }
  });
}

window.addEventListener('pagehide', event => {
  if (!event.isTrusted) return;
  shown = false;
  lemmaPageMap.retire();
  lemmaPageCapture.clear();
  lemmaPageInput.retire();
  forgetRequestHold();
  const port = lemmaNativePort;
  lemmaNativePort = null;
  port?.disconnect();
});

window.addEventListener('pageshow', event => {
  if (!event.isTrusted || !event.persisted) return;
  shown = true;
  canRetry = true;
  connectLemmaPage();
});

connectLemmaPage();

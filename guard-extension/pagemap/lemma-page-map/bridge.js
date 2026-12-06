// SPDX-License-Identifier: MPL-2.0

let lemmaNativePort = null;
let shown = true;
let canRetry = true;
let requestHold = null;

function forgetRequestHold() {
  clearTimeout(requestHold?.timer);
  requestHold = null;
}

function collectRequestSecrets(hold) {
  const secrets = pagePrivacy.canInspectShadows() && lemmaPageMap.redactionSecrets();
  if (!secrets) return false;
  for (const value of secrets) hold.secrets.add(value);
  return true;
}

browser.runtime.onMessage.addListener((message, sender) => {
  if (message?.type !== 'lemma-mask-held' || sender.id !== browser.runtime.id || sender.tab) return undefined;
  const hold = requestHold;
  if (!shown || !hold?.clicked || hold.token !== message.token || hold.page !== location.href) return undefined;
  forgetRequestHold();
  // Compare here so discovered credential values never have to leave the content script.
  if (!collectRequestSecrets(hold) || !pagePrivacy.safeUrl(message.url, null, hold.secrets)) return undefined;
  const matchesSecret = value => pagePrivacy.containsCredential(value, hold.secrets);
  return Promise.resolve(message.fields.map(([name, value, type]) => [
    matchesSecret(name), matchesSecret(value) || type === 'string' && matchesSecret(JSON.parse(value)),
  ]));
});

function connectLemmaPage() {
  if (!shown || lemmaNativePort) return;
  const port = browser.runtime.connectNative('lemma.page_map');
  lemmaNativePort = port;
  function reportOrigin(visible) {
    if (shown && lemmaNativePort === port) {
      port.postMessage({ event: 'origin-visibility', visible, document: location.href });
    }
  }
  const refreshOrigin = () => {
    if (!shown || lemmaNativePort !== port) return;
    try {
      const secrets = lemmaPageMap.redactionSecrets();
      reportOrigin(Boolean(secrets && pagePrivacy.safeUrl(location.origin, null, secrets)));
    } catch { reportOrigin(false); }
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
      else if (operation === 'screenshot-mask') data = lemmaPageMap.screenshotMask();
      else if (operation === 'capture-begin') data = await lemmaPageCapture.begin(options.crop);
      else if (operation === 'capture-end') data = lemmaPageCapture.end(options.id);
      else if (operation === 'hold-request') {
        const hold = { token: options.token, page: location.href, secrets: new Set(), clicked: false };
        forgetRequestHold();
        requestHold = collectRequestSecrets(hold) ? hold : null;
        if (requestHold) hold.timer = setTimeout(forgetRequestHold, 140_000);
        data = requestHold !== null && await browser.runtime.sendMessage({ type: 'lemma-hold-request', token: hold.token, page: hold.page });
        if (!data && requestHold === hold) forgetRequestHold();
      } else if (operation.startsWith('input-')) {
        const hold = requestHold;
        data = lemmaPageInput.handle(operation, options, event => {
          if (!shown || lemmaNativePort !== port) return;
          if (event.event === 'request-click') {
            if (!hold || requestHold !== hold || hold.page !== location.href || hold.clicked || !collectRequestSecrets(hold)) return;
            hold.clicked = true;
            void browser.runtime.sendMessage({ type: 'lemma-request-click', token: hold.token, page: hold.page, time: event.time })
              .catch(() => {});
          } else port.postMessage({ ...event, document: location.href });
        });
        if (operation === 'input-origins' || operation === 'input-tab-label') reportOrigin(data?.source === true);
        else if (operation === 'input-prepare' || operation === 'input-hit' || operation === 'input-validate') {
          reportOrigin(Boolean(data?.displaySource));
        } else if (operation === 'input-effect' && data?.effective) refreshOrigin();
        if (operation === 'input-validate' && data && !data.already) {
          // Give Gecko a paint after the embedded hit-test surfaces were disabled.
          await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
          data = await lemmaPageInput.fenceEmbeddedInput(options.ticket) ? lemmaPageInput.handle('input-hit', options) : null;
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

// SPDX-License-Identifier: MPL-2.0

// Dedicated keyboard fence installed before page listeners. Actual characters arrive through Gecko.
(() => {
  const inTop = window === window.top;
  const relay = 'lemmaFilterSecureKey';
  let active;
  let blocked = false;
  let leased = false;
  const eventPath = Event.prototype.composedPath;
  const eventTarget = Object.getOwnPropertyDescriptor(Event.prototype, 'currentTarget').get;

  function stop(event) {
    Event.prototype.preventDefault.call(event);
    Event.prototype.stopImmediatePropagation.call(event);
  }

  function filter(event) {
    if (!active || !event.isTrusted) return;
    try {
      if (active(event, eventPath.call(event), eventTarget.call(event)?.document)) return;
    } catch { /* Deny when a live editor cannot be proved. */ }
    stop(event);
  }

  function intercept(event) {
    if (!event.isTrusted) return;
    if (blocked) return stop(event);
    if (inTop) return filter(event);
    try {
      const top = window.top.document;
      if (typeof exportFunction === 'function') top.wrappedJSObject[relay]?.(event.wrappedJSObject);
      else top.lemmaSecureKeyBoundary?.filter(event);
    } catch { /* An opaque document cannot join the secure keyboard lease. */ }
  }

  for (const type of ['keydown', 'keypress', 'keyup', 'beforeinput', 'input']) {
    window.addEventListener(type, intercept, { capture: true, passive: false });
  }

  if (inTop) {
    if (typeof exportFunction === 'function') {
      Object.defineProperty(document.wrappedJSObject, relay, { value: exportFunction(filter, window) });
    }
    Object.defineProperty(document, 'lemmaSecureKeyBoundary', { value: Object.freeze({
      filter,
      arm(check) {
        active = check;
        return () => { if (active === check) active = null; };
      },
    }) });
  }
  if (typeof browser !== 'undefined') {
    let port;
    function register() {
      let local = false;
      try { local = inTop || typeof window.top.document.wrappedJSObject?.[relay] === 'function'; } catch { /* Opaque frame. */ }
      const connection = browser.runtime.connect({ name: 'lemma-secure-keys' });
      port = connection;
      connection.onMessage.addListener(message => {
        if (port !== connection) return;
        leased = message.leased === true;
        blocked = message.blocked === true;
        if (message.token) port.postMessage({ token: message.token });
      });
      connection.onDisconnect.addListener(() => { if (port === connection && leased) blocked = true; });
      connection.postMessage({ local });
    }
    window.addEventListener('pagehide', event => {
      if (!event.isTrusted) return;
      blocked = leased;
      port?.disconnect();
    });
    window.addEventListener('pageshow', event => {
      if (event.isTrusted && event.persisted) register();
    });
    register();
  }
})();

// SPDX-License-Identifier: MPL-2.0

// Install before page listeners. The top extension context can arm input. Since B48 Part E a cross-origin frame can
// arm its own boundary too, when its parent routes a gesture into it: the proof of an event is made in the frame that
// receives it. A frame that is not armed behaves as before (locked while another document is armed).
(() => {
  let active;
  const types = ['pointerdown', 'pointermove', 'pointerup', 'touchstart', 'touchmove', 'touchend',
    'mousedown', 'mouseup', 'click', 'auxclick', 'dblclick', 'contextmenu'];
  const editTypes = ['beforeinput', 'textInput', 'input', 'focusout'];
  const probeType = 'lemma-input-boundary-check';
  // B48 Part C: key events are vetted only while a key step is armed. Owner typing is never affected.
  const keyTypes = ['keydown', 'keypress', 'keyup'];
  let activeKeys;
  let probe;
  const relayName = 'lemmaFilterNativeInput';
  const attachedDocument = document;
  const inTop = window === window.top;
  let blocked = !inTop && typeof browser !== 'undefined';
  let keysBlocked = false;
  const eventPath = Event.prototype.composedPath;
  const currentTarget = Object.getOwnPropertyDescriptor(Event.prototype, 'currentTarget').get;

  function filter(event) {
    if (!active) return;
    let path, owner;
    try {
      path = eventPath.call(event);
      if (!event.isTrusted || !path.length || !types.includes(event.type) && !editTypes.includes(event.type)) return;
      owner = currentTarget.call(event)?.document;
    } catch { return; }
    let allowed = false;
    try {
      if (editTypes.includes(event.type)) {
        if (!active.checkEdit) return;
        allowed = active.checkEdit(event, path, owner);
      } else {
        allowed = event.type !== 'contextmenu' && active.check(path, owner, event.type, event);
      }
    } catch { /* Deny when the live hit cannot be verified. */ }
    if (allowed) return;
    Event.prototype.preventDefault.call(event);
    Event.prototype.stopImmediatePropagation.call(event);
    active.reject();
  }

  function filterKey(event) {
    if (!event.isTrusted || !activeKeys && !keysBlocked) return;
    let allowed = false;
    try { allowed = !keysBlocked && activeKeys.check(event, eventPath.call(event)); } catch { /* Deny when the recipient cannot be verified. */ }
    if (allowed) return;
    Event.prototype.preventDefault.call(event);
    Event.prototype.stopImmediatePropagation.call(event);
    activeKeys?.reject();
  }

  function intercept(event) {
    if (event.type === probeType) {
      // Only this world's installed Window listener can attest its presence.
      if (probe?.event === event && eventPath.call(event)[0] === probe.target) {
        probe.seen = true;
        Event.prototype.stopImmediatePropagation.call(event);
      }
      return;
    }
    if (!event.isTrusted) return;
    if (blocked) {
      if (editTypes.includes(event.type)) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      return;
    }
    // An armed frame judges its own events. Its parent cannot see them, and a frame never judges for another.
    if (inTop || active) {
      filter(event);
      return;
    }
    try {
      const topDoc = window.top.document;
      if (typeof exportFunction === 'function') topDoc.wrappedJSObject[relayName]?.(event.wrappedJSObject);
      else topDoc.lemmaInputBoundary?.filter(event);
    } catch { /* Opaque frames are made inert before a gesture is dispatched. */ }
  }

  function captures(target = window) {
    if (probe) return false;
    probe = { event: new Event(probeType, { composed: true }), target, seen: false };
    try {
      EventTarget.prototype.dispatchEvent.call(target, probe.event);
      return probe.seen;
    } finally {
      probe = null;
    }
  }

  for (const type of [...types, ...editTypes, probeType]) window.addEventListener(type, intercept, { capture: true, passive: false });
  for (const type of keyTypes) window.addEventListener(type, filterKey, { capture: true, passive: false });
  // The browser-owned input gates use the isolated sandbox of each document.
  // A surviving document or node does not attest that its listeners survived.
  Object.defineProperty(globalThis, 'lemmaAttestInputCapture', { value(node, nonce, windowOnly) {
    return typeof nonce === 'string' && window.document === attachedDocument && node.ownerDocument === attachedDocument &&
      node.getRootNode({ composed: true }) === attachedDocument && captures(windowOnly ? window : node) ? nonce : null;
  } });
  {
    // Gecko keeps Xray expandos private to one frame's sandbox. This immutable
    // relay can only reject a genuine event in dispatch. It exposes no gesture state.
    // Only the top document relays for same-origin frames; a cross-origin frame has no relay.
    let canRelay = false;
    try {
      if (inTop && typeof exportFunction === 'function') {
        Object.defineProperty(document.wrappedJSObject, relayName, { value: exportFunction(filter, window) });
        canRelay = true;
      }
    } catch { /* The top document can still fence its own input. */ }
    Object.defineProperty(document, 'lemmaInputBoundary', { value: Object.freeze({
      filter,
      canRelay,
      captures,
      armKeys(check, reject) {
        const stamp = { check, reject };
        activeKeys = stamp;
        // A delivery is a few hundred milliseconds. An abandoned arm must not outlive it.
        const timer = setTimeout(() => { if (activeKeys === stamp) activeKeys = null; }, 3_000);
        return () => {
          clearTimeout(timer);
          if (activeKeys === stamp) activeKeys = null;
        };
      },
      arm(check, reject, checkEdit) {
        const stamp = { check, reject, checkEdit };
        active = stamp;
        return () => {
          if (active === stamp) active = null;
        };
      },
    }) });
  }
  if (!inTop && typeof browser !== 'undefined') {
    let registration;
    function register() {
      let relay = false;
      try {
        relay = typeof window.top.document.wrappedJSObject?.[relayName] === 'function';
      } catch { /* Opaque contexts can receive the lock but cannot relay input. */ }
      const port = browser.runtime.connect({ name: 'lemma-input-boundary' });
      registration = port;
      port.onMessage.addListener(message => {
        if (registration !== port || typeof message?.blocked !== 'boolean') return;
        keysBlocked = message.blockKeys === true;
        if (typeof message.token === 'string' && !captures()) {
          blocked = true;
          return;
        }
        blocked = message.blocked;
        if (typeof message.token === 'string') port.postMessage({ type: 'locked', token: message.token });
      });
      port.onDisconnect.addListener(() => { if (registration === port) blocked = true; });
      port.postMessage({ type: 'ready', relay });
    }
    window.addEventListener('pagehide', event => {
      if (!event.isTrusted) return;
      blocked = true;
      registration?.disconnect();
    });
    window.addEventListener('pageshow', event => {
      if (event.isTrusted && event.persisted) register();
    });
    register();
  }
})();

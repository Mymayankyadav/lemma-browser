// SPDX-License-Identifier: MPL-2.0

// The Gecko virtual field receives the Android value. Observe its native edit before page listeners.
(() => {
  const relay = 'lemmaFilterSecureAutofill';
  const inTop = window === window.top;
  const eventPath = Event.prototype.composedPath;
  const currentTarget = Object.getOwnPropertyDescriptor(Event.prototype, 'currentTarget').get;
  let active;

  function filter(event) {
    if (!active || !event.isTrusted) return;
    try {
      if (active(event, eventPath.call(event), currentTarget.call(event)?.document)) return;
    } catch { /* Avoid applying to an unproved editor. */ }
    Event.prototype.preventDefault.call(event);
    Event.prototype.stopImmediatePropagation.call(event);
  }

  function intercept(event) {
    if (!event.isTrusted) return;
    if (inTop) return filter(event);
    try {
      const top = window.top.document;
      if (typeof exportFunction === 'function') top.wrappedJSObject[relay]?.(event.wrappedJSObject);
      else top.lemmaSecureAutofill?.filter(event);
    } catch { /* Only a same-origin frame can own the target. */ }
  }

  for (const type of ['beforeinput', 'input']) {
    window.addEventListener(type, intercept, { capture: true, passive: false });
  }
  if (inTop) {
    if (typeof exportFunction === 'function') {
      Object.defineProperty(document.wrappedJSObject, relay, { value: exportFunction(filter, window) });
    }
    Object.defineProperty(document, 'lemmaSecureAutofill', { value: Object.freeze({
      filter,
      arm(check) {
        active = check;
        return () => { if (active === check) active = null; };
      },
    }) });
  }
})();

// SPDX-License-Identifier: MPL-2.0

// Register at document_start. The isolated expando is accessible to the add-on,
// including from an owned same-origin frame, and invisible to page scripts.
(() => {
  let active;
  const types = ['pointerdown', 'pointermove', 'pointerup', 'touchstart', 'touchmove', 'touchend',
    'mousedown', 'mouseup', 'click', 'auxclick', 'dblclick', 'contextmenu'];
  function intercept(event) {
    if (!active || !event.isTrusted) return;
    let allowed = false;
    try { allowed = active.check(event); } catch { /* Deny when the live hit cannot be verified. */ }
    if (allowed) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    active.reject();
  }
  for (const type of types) window.addEventListener(type, intercept, { capture: true, passive: false });
  Object.defineProperty(document, 'lemmaInputBoundary', { value: Object.freeze({
    arm(check, reject) {
      const stamp = { check, reject };
      active = stamp;
      const clear = () => {
        clearTimeout(timer);
        if (active === stamp) active = null;
      };
      const timer = setTimeout(clear, 3_000);
      return clear;
    },
  }) });
})();

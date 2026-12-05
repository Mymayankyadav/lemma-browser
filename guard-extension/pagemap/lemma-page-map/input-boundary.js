// SPDX-License-Identifier: MPL-2.0

// Register at document_start. Every same-origin frame consults the top document's
// isolated gate, including a sibling frame that moves into the hit after validation.
(() => {
  let active;
  const types = ['pointerdown', 'pointermove', 'pointerup', 'touchstart', 'touchmove', 'touchend',
    'mousedown', 'mouseup', 'click', 'auxclick', 'dblclick', 'contextmenu'];
  function intercept(event) {
    if (!event.isTrusted) return;
    let boundary;
    try { boundary = window.top.document.lemmaInputBoundary; } catch { return; }
    boundary?.filter(event, document);
  }
  for (const type of types) window.addEventListener(type, intercept, { capture: true, passive: false });
  Object.defineProperty(document, 'lemmaInputBoundary', { value: Object.freeze({
    filter(event, owner) {
      if (!active) return;
      let allowed = false;
      try { allowed = active.check(event, owner); } catch { /* Deny when the live hit cannot be verified. */ }
      if (allowed) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      active.reject();
    },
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

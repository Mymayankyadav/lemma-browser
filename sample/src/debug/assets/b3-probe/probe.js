// SPDX-License-Identifier: MPL-2.0

const port = browser.runtime.connectNative('lemma.b3_probe');
const eventTypes = { tap: 'click', physical: 'click', type: 'input', scroll: 'scroll', dropdown: 'change' };
const sampleText = 'sample green';
const editorSettleMs = 400;
const credentialAutocomplete = new Set(['username', 'email', 'current-password', 'new-password', 'one-time-code', 'webauthn']);
const credentialLabel = /\b(user[\s_-]*name|password|passwd|passphrase|passcode|otp|pin|cvv|cvc|one[\s_-]+time[\s_-]+code|verification[\s_-]+code|security[\s_-]+code|credit[\s_-]+card|card[\s_-]+number)\b/i;
let measurement = null;

function identifiesCredential(input) {
  // Gecko can omit declared tokens from the autocomplete property when form autofill is disabled.
  const autocomplete = input.getAttribute('autocomplete') ?? '';
  if (input.type === 'password' || autocomplete.toLowerCase().split(/\s+/)
    .some(token => credentialAutocomplete.has(token) || token.startsWith('cc-'))) return true;
  const labels = ['id', 'name', 'aria-label', 'placeholder'].map(attribute => input.getAttribute(attribute) ?? '');
  for (const label of input.labels ?? []) labels.push(label.textContent);
  for (const id of (input.getAttribute('aria-labelledby') ?? '').split(/\s+/)) {
    labels.push(document.getElementById(id)?.textContent ?? '');
  }
  return labels.some(label => credentialLabel.test(label.replace(/([a-z\d])([A-Z])/g, '$1 $2').replaceAll('_', ' ')));
}

function plainEditor(target) {
  return target instanceof HTMLInputElement && ['search', 'text'].includes(target.type) &&
    ['', 'text', 'search'].includes(target.inputMode) && !target.matches(':disabled,[readonly]') &&
    !identifiesCredential(target) && !Array.from(target.form?.elements ?? [])
      .some(control => control instanceof HTMLInputElement && identifiesCredential(control));
}

function supports(target, action) {
  if (action === 'type') {
    return plainEditor(target) && target.value === '';
  }
  if (action === 'dropdown') {
    return target instanceof HTMLSelectElement && !target.multiple && target.size <= 1 && !target.matches(':disabled');
  }
  return target instanceof Element && !target.matches(':disabled');
}

function geometry(target, scroller) {
  const viewport = window.visualViewport;
  const {offsetLeft: x, offsetTop: y, width, height, pageLeft, pageTop} = viewport;
  const bounds = target.getBoundingClientRect();
  let rect = [bounds.left - x, bounds.top - y, bounds.right - x, bounds.bottom - y];
  if (scroller === document.scrollingElement) rect = [0, 0, width, height];
  else if (scroller) {
    rect = [Math.max(0, rect[0]), Math.max(0, rect[1]), Math.min(width, rect[2]), Math.min(height, rect[3])];
  }
  const [left, top, right, bottom] = rect;
  if (left < 0 || top < 0 || right > width || bottom > height || left >= right || top >= bottom) return null;
  const startY = top + (bottom - top) * (scroller ? 0.8 : 0.5);
  const hit = document.elementFromPoint((left + right) / 2 + x, startY + y);
  if (!target.contains(hit)) return null;
  return {rect, width, height, pageLeft, pageTop};
}

function stopMeasurement() {
  measurement?.observer?.close();
  measurement = null;
}

let retired = false;
function retire() {
  retired = true;
  stopMeasurement();
}

port.onMessage.addListener(({request, action, selector, option}) => {
  if (retired) return;
  if (action === 'close-port') {
    retire();
    port.disconnect();
    return;
  }
  const send = (kind, data = {}) => port.postMessage({request, kind, ...data});
  if (action === 'stop' || action === 'validate' || action === 'authorize-editor' || action === 'finalize') {
    if (measurement?.request !== request) return;
    switch (action) {
      case 'stop': stopMeasurement(); break;
      case 'validate': measurement.validate(); break;
      case 'authorize-editor': send('editor-checked', {state: measurement.observer?.authorizeEditor() ?? 'refused'}); break;
      case 'finalize': {
        if (measurement.observer) send('result', measurement.observer.result());
        else send('invalidated');
        break;
      }
    }
    return;
  }
  stopMeasurement();
  const type = eventTypes[action];
  let target;
  try {
    target = document.querySelector(selector);
  } catch {
    send('refused', {reason: 'invalid CSS selector'});
    return;
  }
  if (!type || !target || !supports(target, action)) {
    send('refused', {reason: 'the selector did not match a supported control'});
    return;
  }
  let scroller = null;
  if (action === 'scroll') {
    scroller = target === document.body ? document.scrollingElement : target;
    if (scroller.scrollHeight - scroller.clientHeight - scroller.scrollTop < 1) {
      send('refused', {reason: 'the selected container cannot scroll down'});
      return;
    }
  }
  const snapshot = geometry(target, scroller);
  if (!snapshot) {
    send('refused', {reason: 'the selected control is outside the viewport or covered'});
    return;
  }
  const isSelected = () => target.isConnected && document.querySelector(selector) === target;
  measurement = {
    request,
    observer: null,
    validate() {
      const fresh = isSelected() && supports(target, action) ? geometry(target, scroller) : null;
      if (this.observer || !fresh || JSON.stringify(fresh) !== JSON.stringify(snapshot)) {
        send('invalidated');
        return;
      }
      this.observer = observeAction(send, action, type, target, scroller, option, isSelected);
      send('validated', fresh);
    }
  };
  send('ready', snapshot);
});

function observeAction(send, action, type, target, scroller, option, isSelected) {
  let originalOption;
  let originalScroll;
  let pointerStarted = false;
  let trusted = 0;
  let untrusted = 0;
  let editorAllowed = false;
  let editorCheckAfter;
  const isFocusedEditor = () => pointerStarted && document.activeElement === target;
  const isEligibleEditor = () => isSelected() && supports(target, 'type');
  const revokeEditor = () => {
    if (!editorAllowed) return;
    editorAllowed = false;
    send('editor-invalidated');
  };
  const editorChanges = new MutationObserver(() => {
    if (editorAllowed && (!isFocusedEditor() || !isEligibleEditor())) revokeEditor();
  });
  const editorActivity = event => {
    if (!event.isTrusted || editorCheckAfter === undefined) return;
    revokeEditor();
    editorCheckAfter = performance.now() + editorSettleMs;
  };
  const pointerDown = event => {
    if (pointerStarted || !event.isTrusted || !event.composedPath().includes(target)) return;
    pointerStarted = true;
    if (action === 'dropdown') originalOption = target.selectedOptions[0];
    originalScroll = scroller?.scrollTop;
  };
  const observe = event => {
    if (!pointerStarted) return;
    const matches = scroller ? event.target === (scroller === document.scrollingElement ? document : scroller)
      : event.target === target || event.composedPath().includes(target);
    if (!matches) return;
    if (event.isTrusted) trusted++;
    else untrusted++;
    send('observed');
  };
  const eventTarget = action === 'type' ? target : document;
  document.addEventListener('pointerdown', pointerDown, true);
  eventTarget.addEventListener(type, observe, true);
  if (action === 'type') {
    target.addEventListener('focus', editorActivity, true);
    target.addEventListener('click', editorActivity, true);
    target.addEventListener('blur', revokeEditor);
  }
  return {
    authorizeEditor() {
      if (action !== 'type' || !isEligibleEditor()) return 'refused';
      if (!isFocusedEditor()) return 'pending';
      // Kotlin requests authorization after native touch-up. A focused editor can receive that gesture without a click.
      editorCheckAfter ??= performance.now() + editorSettleMs;
      if (performance.now() < editorCheckAfter) return 'pending';
      editorAllowed = true;
      editorChanges.observe(document, {subtree: true, childList: true, attributes: true, characterData: true});
      return 'allowed';
    },
    result() {
      let effect = false;
      if (trusted + untrusted > 0 && isSelected()) {
        if (scroller) effect = scroller.scrollTop !== originalScroll;
        else if (action === 'dropdown') {
          const selected = target.selectedOptions[0];
          effect = selected !== originalOption && selected?.label === option;
        } else if (action === 'type') effect = plainEditor(target) && target.value === sampleText;
        else effect = true;
      }
      return {trusted, untrusted, effect};
    },
    close() {
      document.removeEventListener('pointerdown', pointerDown, true);
      eventTarget.removeEventListener(type, observe, true);
      if (action === 'type') {
        target.removeEventListener('focus', editorActivity, true);
        target.removeEventListener('click', editorActivity, true);
        target.removeEventListener('blur', revokeEditor);
      }
      editorChanges.disconnect();
    }
  };
}

port.onDisconnect.addListener(retire);

// SPDX-License-Identifier: MPL-2.0

const port = browser.runtime.connectNative('lemma.b3_probe');
const eventTypes = { tap: 'click', physical: 'click', type: 'input', scroll: 'scroll', dropdown: 'change' };
const sampleText = 'sample green';
let removeListeners = () => {};
let validateTarget = null;

function supports(target, action) {
  if (action === 'type') {
    return target instanceof HTMLInputElement && ['search', 'text'].includes(target.type) &&
      !target.matches(':disabled,[readonly]') && !target.form?.querySelector('input[type="password"]') &&
      !/\b(username|email|webauthn|one-time-code|cc-[\w-]+)\b/i.test(target.autocomplete);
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

port.onMessage.addListener(({request, action, selector}) => {
  const send = (kind, data = {}) => port.postMessage({request, kind, ...data});
  if (action === 'validate') {
    const validate = validateTarget;
    validateTarget = null;
    if (validate) validate(send);
    else send('invalidated');
    return;
  }
  removeListeners();
  validateTarget = null;
  if (action === 'stop') return;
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
  validateTarget = reply => {
    const fresh = target.isConnected && document.querySelector(selector) === target && supports(target, action)
      ? geometry(target, scroller) : null;
    if (!fresh || JSON.stringify(fresh) !== JSON.stringify(snapshot)) {
      reply('invalidated');
      return;
    }
    observeAction(reply, action, type, target, scroller);
    reply('validated', {...fresh, focused: document.activeElement === target});
  };
  send('ready', snapshot);
});

function observeAction(send, action, type, target, scroller) {
  let originalIndex;
  let originalScroll;
  let pointerStarted = false;
  let trusted = 0;
  let untrusted = 0;
  const pointerDown = event => {
    if (pointerStarted || !event.isTrusted || !event.composedPath().includes(target)) return;
    pointerStarted = true;
    if (action === 'dropdown') originalIndex = target.selectedIndex;
    originalScroll = scroller?.scrollTop;
    if (action === 'type') send('pointer-started');
  };
  const observe = event => {
    if (!pointerStarted) return;
    const matches = scroller ? event.target === (scroller === document.scrollingElement ? document : scroller)
      : event.target === target || event.composedPath().includes(target);
    if (!matches) return;
    if (event.isTrusted) trusted++;
    else untrusted++;
    let effect = true;
    if (scroller) effect = scroller.scrollTop !== originalScroll;
    if (action === 'dropdown') effect = target.selectedIndex !== originalIndex;
    if (action === 'type') effect = target.value.includes(sampleText);
    send('observed', {trusted, untrusted, effect});
  };
  const focus = () => send('focus', {focused: document.activeElement === target && target.isConnected});
  const eventTarget = action === 'type' ? target : document;
  document.addEventListener('pointerdown', pointerDown, true);
  eventTarget.addEventListener(type, observe, true);
  if (action === 'type') {
    document.addEventListener('focusin', focus, true);
    document.addEventListener('focusout', focus, true);
  }
  removeListeners = () => {
    document.removeEventListener('pointerdown', pointerDown, true);
    eventTarget.removeEventListener(type, observe, true);
    document.removeEventListener('focusin', focus, true);
    document.removeEventListener('focusout', focus, true);
    removeListeners = () => {};
  };
}

port.onDisconnect.addListener(() => removeListeners());

// SPDX-License-Identifier: MPL-2.0
// The trusted Gecko autofill event and engine's :autofill mark must agree.
// Only a count and the sheet revision leave this document. No field contents,
// descriptions, names, form identity or selector are sent to the host.
function linePhoneFields(native) {
  const marked = new Map();
  const events = new Map();
  let ticket, address, colour, frame, revision = 0, closed = false;
  const sensitive = /card|cc-?|cv[cv]|csc|iban|debit|credit|account.?number|payment|routing|bank|password|passwd|passcode|secret|secure|security|one.?time|authenticat|otp|token|verification|pin(?:$|[^a-z])|tax.?id|social.?security/i;
  const allowed = new Set(('name honorific-prefix given-name additional-name family-name honorific-suffix ' +
    'organization-title organization street-address address-line1 address-line2 address-line3 ' +
    'address-level1 address-level2 address-level3 address-level4 country country-name postal-code ' +
    'email tel tel-country-code tel-national tel-area-code tel-local tel-extension').split(' '));
  function active() {
    return !closed && ticket && window === window.top && !document.hidden && location.href === address;
  }
  function ordinary(input) {
    if (!(input instanceof HTMLInputElement) || !input.isConnected || input.ownerDocument !== document ||
        input.disabled || input.readOnly || !['text', 'tel', 'email'].includes(input.type)) return false;
    const purpose = (input.getAttribute('autocomplete') || '').toLowerCase().trim().split(/\s+/).pop();
    if (purpose && purpose !== 'on' && !allowed.has(purpose)) return false;
    const labels = [input.name, input.id, input.placeholder, input.getAttribute('aria-label'), input.title];
    for (const label of input.labels || []) labels.push(label.textContent);
    if (sensitive.test(labels.join(' '))) return false;
    return !!(allowed.has(purpose) || input.type === 'email' ||
      /(?:^|[^a-z])(name|address|city|street|department|room|company|town|country|province|email|phone|mobile|postal|zip)(?:$|[^a-z])/i.test(labels.join(' ')));
  }
  function filled(input) {
    return ordinary(input) && input.matches(':autofill');
  }
  function remove(input) {
    const old = marked.get(input);
    if (!old) return;
    marked.delete(input);
    if (input.style.getPropertyValue('outline') === old.applied) {
      if (old.outline) input.style.setProperty('outline', old.outline, old.priority);
      else input.style.removeProperty('outline');
    }
  }
  function retain() {
    for (const [node, old] of marked) if (!filled(node) || node.form !== old.form) remove(node);
  }
  function report(state) {
    if (active()) native.postMessage({type: 'phoneBoxes', id: ticket, revision: ++revision, count: marked.size, state});
  }
  function collect() {
    frame = 0;
    if (!active()) { events.clear(); return; }
    retain();
    let added = false;
    for (const [node, form] of events) {
      if (marked.size === 100 || node.form !== form || !filled(node) || marked.has(node)) continue;
      const style = node.style;
      const outline = style.getPropertyValue('outline');
      const priority = style.getPropertyPriority('outline');
      style.setProperty('outline', '3px solid ' + colour, 'important');
      marked.set(node, {form, outline, priority, applied: style.getPropertyValue('outline')});
      added = true;
    }
    events.clear();
    if (added) report('filled');
  }
  function input(e) {
    const node = e.target;
    if (marked.has(node)) { remove(node); report('changed'); }
    events.delete(node);
    if (!e.isTrusted || !active() || !ordinary(node) || events.size === 100) return;
    // Gecko adds its mark after dispatching input. Ordinary typing removes it.
    events.set(node, node.form);
    if (!frame) frame = requestAnimationFrame(collect);
  }
  function submit(e) {
    const before = marked.size;
    for (const [node, old] of marked) if (old.form === e.target) remove(node);
    for (const [node, form] of events) if (form === e.target) events.delete(node);
    if (marked.size !== before) report('changed');
  }
  function close() {
    closed = true;
    if (frame) cancelAnimationFrame(frame);
    frame = 0;
    events.clear();
    for (const node of marked.keys()) remove(node);
    document.removeEventListener('input', input, true);
    document.removeEventListener('submit', submit, true);
    document.removeEventListener('reset', submit, true);
    window.removeEventListener('pagehide', close);
  }
  function receive(message) {
    if (closed || !message.id || window !== window.top) return;
    if (!ticket && message.command === 'observe' && message.url === location.href &&
        /^#[0-9a-f]{6}$/i.test(message.colour)) {
      ticket = message.id;
      address = message.url;
      colour = message.colour;
      document.addEventListener('input', input, true);
      document.addEventListener('submit', submit, true);
      document.addEventListener('reset', submit, true);
      window.addEventListener('pagehide', close);
      return;
    }
    if (!active() || ticket !== message.id || message.revision !== revision ||
        message.url !== address || !marked.size || events.size) return;
    const before = marked.size;
    retain();
    if (before !== marked.size) return report('changed');
    const matches = [...marked.keys()];
    if (message.command === 'clear') {
      for (const node of matches) {
        if (!active() || !marked.has(node) || !filled(node) || marked.get(node).form !== node.form) continue;
        remove(node);
        node.value = '';
        node.dispatchEvent(new Event('input', {bubbles: true}));
      }
      report('changed');
    } else if (message.command === 'another') {
      matches[0].focus();
      if (active() && document.activeElement === matches[0] && filled(matches[0])) report('request');
    } else if (message.command === 'next') {
      const form = matches[0].form;
      const nodes = [...document.querySelectorAll('input')].filter(node =>
        ordinary(node) && node.form === form && node.getClientRects().length &&
        getComputedStyle(node).visibility === 'visible');
      const index = nodes.findIndex(node => node === matches[matches.length - 1]);
      const ordered = [...nodes.slice(index + 1), ...nodes.slice(0, index + 1)];
      ordered.find(node => !marked.has(node) && node.value.length === 0)?.focus();
    }
  }
  return {receive, close};
}

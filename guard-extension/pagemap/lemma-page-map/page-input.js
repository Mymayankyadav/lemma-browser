// SPDX-License-Identifier: MPL-2.0

// The isolated ticket binds GeckoView input to the verified live DOM node.
const lemmaPageInput = (() => {
  const map = lemmaPageMap;
  const EDITOR_SETTLE_MS = 400;
  const EMBEDDED_SURFACE = 'iframe,frame,object,embed';
  let preparation;
  let serial = 0;

  function clear() {
    preparation?.disarm?.();
    preparation?.events?.abort();
    preparation?.editorObserver?.disconnect();
    preparation = null;
  }

  function isolateEmbeddedInput(frames, docs, reject) {
    const route = new Map(frames.map((frame, index) => [frame, docs[index + 1]]));
    const inert = new Set();
    const observed = new WeakSet();
    const listeners = new AbortController();
    const options = { subtree: true, childList: true, attributes: true, attributeFilter: ['inert', 'src', 'srcdoc', 'sandbox'] };

    function quarantine(element) {
      if (route.has(element)) {
        if (element.contentDocument === route.get(element)) return;
        route.delete(element);
        reject();
      }
      if (!element.inert) {
        inert.add(element);
        element.inert = true;
      }
    }

    function scan(root) {
      const inspect = element => {
        if (element.matches(EMBEDDED_SURFACE)) quarantine(element);
        const shadow = pagePrivacy.shadowTree(element);
        if (shadow && !observed.has(shadow)) scan(shadow);
      };
      if (root.nodeType === Node.ELEMENT_NODE) inspect(root);
      else {
        observer.observe(root, options);
        observed.add(root);
      }
      for (const element of root.querySelectorAll('*')) inspect(element);
    }

    const observer = new MutationObserver(records => {
      for (const record of records) {
        if (record.type === 'attributes' && record.target.matches(EMBEDDED_SURFACE)) {
          if (record.attributeName !== 'inert' && route.delete(record.target)) reject();
          quarantine(record.target);
        }
        for (const node of record.addedNodes) if (node.nodeType === Node.ELEMENT_NODE && node.isConnected) scan(node);
      }
    });
    const restore = () => {
      observer.disconnect();
      listeners.abort();
      for (const element of inert) element.inert = false;
      inert.clear();
    };
    try {
      for (const doc of docs) scan(doc);
      for (const [frame, doc] of route) {
        doc.defaultView.addEventListener('pagehide', event => {
          if (!event.isTrusted) return;
          route.delete(frame);
          reject();
          quarantine(frame);
        }, { signal: listeners.signal });
      }
    } catch (error) {
      restore();
      throw error;
    }
    return restore;
  }

  function cancelOnEditorFocusOut(active, path) {
    if (active.effect || !path.includes(active.item.node) && !active.item.frames.some(frame => path.includes(frame))) return;
    active.beforeInput?.preventDefault();
    active.editorRevoked = true;
  }

  function fence(active, proof) {
    const owner = pagePrivacy.ownerDocument(active.item.node);
    const docs = [document];
    for (const frame of active.item.frames) docs.push(frame.contentDocument);
    if (!document.lemmaInputBoundary || docs.some(doc => !doc)) return false;
    const reject = () => { active.gestureRevoked = true; };
    // Embedded documents get their own event path. Only the verified route may
    // receive input while the gesture is armed, including during frame creation.
    const restoreFrames = isolateEmbeddedInput(active.item.frames, docs, reject);
    const clearBoundary = document.lemmaInputBoundary.arm((path, doc) => {
      if (active.gestureRevoked || doc !== owner) return false;
      const item = map.currentTarget(active.options.ref, active.options.snapshot);
      if (item?.node !== active.item.node) return false;
      const view = map.viewport();
      const rect = map.viewportRect(item.node, item.frames, view);
      if (!rect || rect.some((value, index) => value !== proof.rect[index]) || !validHit(item, rect, view)) return false;
      for (const member of path) {
        if (member === item.node) return true;
        if (member.nodeType === Node.ELEMENT_NODE && member.matches(
          'a[href],button,input,select,textarea,summary,[contenteditable],[role="button"],[role="link"],' +
          '[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="menuitem"]')) return false;
      }
      return false;
    }, reject, active.options.action === 'type' ? (event, path, doc) => {
      if (!active.commitText) return true;
      if (event.type === 'input') {
        if (doc === owner && path[0] === active.item.node && event.inputType === 'insertText' && event.data === active.commitText) {
          if (!plainEditor(active.item.node)) active.editorRevoked = true;
          active.effect = !active.editorRevoked;
        }
        return true;
      }
      if (event.type === 'focusout') {
        // A page can move focus inside beforeinput, even from a listener which
        // stops propagation. Cancel that very edit before Gecko mutates anything.
        cancelOnEditorFocusOut(active, path);
        return true;
      }
      if (active.beforeInput || path[0] !== active.item.node || doc !== owner ||
          event.inputType !== 'insertText' || event.data !== active.commitText || !event.cancelable || !editorUnchanged(active)) return false;
      active.beforeInput = event;
      return true;
    } : null);
    const deadline = setTimeout(() => {
      reject();
      active.disarm();
    }, 3_000);
    active.disarm = () => {
      clearTimeout(deadline);
      clearBoundary();
      restoreFrames();
      if (active.lease) {
        void browser.runtime.sendMessage({ type: 'lemma-input-release', token: active.lease }).catch(() => {});
        active.lease = null;
      }
    };
    return true;
  }

  function fenceEmbeddedInput(ticket) {
    const active = preparation;
    if (!active || active.ticket !== ticket || active.gestureRevoked) return false;
    if (active.item.frames.length && !document.lemmaInputBoundary.canRelay) return false;
    const frames = active.item.frames.map(frame => browser.runtime.getFrameId(frame));
    active.lease = `${active.item.snapshotId}/${ticket}`;
    return browser.runtime.sendMessage({ type: 'lemma-input-fence', token: active.lease, frames });
  }

  function formControls(node) {
    return node.form ? pagePrivacy.formProperty(node.form, 'elements') : [];
  }

  function plainEditor(node) {
    return (node.localName === 'textarea' || node.localName === 'input' && ['text', 'search'].includes(node.type)) &&
      ['', 'text', 'search'].includes(node.inputMode) && !node.matches('[readonly],:disabled') &&
      !pagePrivacy.sensitive(node) && !Array.from(formControls(node)).some(pagePrivacy.sensitive);
  }

  function endpoint(value, base) {
    try {
      const url = new URL(value, base);
      return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password &&
        url.href.length <= 4096 ? url.href : null;
    } catch {
      return null;
    }
  }

  function validHit(item, rect, view) {
    let x = (rect[0] + rect[2]) / 2 + view.left;
    let y = (rect[1] + rect[3]) / 2 + view.top;
    let root = document;
    for (const frame of item.frames) {
      let hit = root.elementFromPoint(x, y);
      while (hit?.shadowRoot?.elementFromPoint(x, y) && hit.shadowRoot.elementFromPoint(x, y) !== hit) {
        hit = hit.shadowRoot.elementFromPoint(x, y);
      }
      if (hit !== frame || !frame.contentDocument) return false;
      const bounds = frame.getBoundingClientRect();
      x = (x - bounds.left) * frame.offsetWidth / bounds.width - frame.clientLeft;
      y = (y - bounds.top) * frame.offsetHeight / bounds.height - frame.clientTop;
      root = frame.contentDocument;
    }
    let hit = root.elementFromPoint(x, y);
    while (hit?.shadowRoot?.elementFromPoint(x, y) && hit.shadowRoot.elementFromPoint(x, y) !== hit) {
      hit = hit.shadowRoot.elementFromPoint(x, y);
    }
    for (let node = hit; node; node = map.parentOf(node)) {
      if (node === item.node) return true;
    }
    return false;
  }

  function submission(node, secrets) {
    const form = node.form;
    if (!form || !['submit', 'image'].includes(node.type) || !node.matches('button,input')) return null;
    const { action, method, encoding } = pagePrivacy.formDetails(form, node);
    const uri = endpoint(action, node.baseURI);
    const fields = [];
    const exact = [];
    let complete = Boolean(uri) && ['get', 'post'].includes(method) && node.type !== 'image';
    let sensitive = false;
    for (const field of formControls(node)) {
      if (!field.name || field.matches(':disabled')) continue;
      if (['button', 'reset', 'submit'].includes(field.type) && field !== node) continue;
      if (['checkbox', 'radio'].includes(field.type) && !field.checked) continue;
      if (!field.matches('input, button, textarea, select') || field.type === 'file' ||
          field.hasAttribute('dirname') || field.name === '_charset_') {
        complete = false;
        continue;
      }
      const privateName = pagePrivacy.containsCredential(field.name, secrets);
      const name = privateName ? pagePrivacy.MASK : pagePrivacy.clean(field.name, secrets, 160);
      if (!name) complete = false;
      const isSensitive = privateName || pagePrivacy.sensitive(field);
      sensitive ||= isSensitive;
      const masked = isSensitive || field.type === 'hidden' && pagePrivacy.sensitiveMarker(field);
      const values = field.localName === 'select'
        ? Array.from(field.selectedOptions).filter(option => !option.matches(':disabled')).map(option => option.value)
        : [field.value];
      for (const value of values) {
        if (fields.length >= 40 || field.name.length > 160 || value.length > 4096) {
          complete = false;
          break;
        }
        const privateValue = !masked && pagePrivacy.containsCredential(value, secrets);
        sensitive ||= privateValue;
        const maskValue = masked || privateValue;
        const clean = maskValue ? pagePrivacy.MASK : pagePrivacy.clean(value, secrets, 512);
        if (!maskValue && (clean !== value || name !== field.name)) complete = false;
        fields.push({ name, value: clean, masked: maskValue });
        exact.push([field.name, value]);
      }
    }
    return {
      preview: { uri, method, fields, complete, sensitive },
      proof: [exact, encoding],
    };
  }

  function choiceId(select, option) {
    // Match the pinned GeckoView prompt's IDs, including visible groups and separators.
    const win = pagePrivacy.ownerDocument(select).defaultView;
    let index = 0;
    let id = null;
    function visit(parent) {
      for (const child of parent.children) {
        if (win.getComputedStyle(child).display === 'none') continue;
        if (child.localName === 'optgroup') visit(child);
        else if (!['option', 'hr'].includes(child.localName)) continue;
        if (child === option) id = String(index);
        index++;
      }
    }
    visit(select);
    return id;
  }

  function inspect(item, options) {
    if (!item) return null;
    const { node, frames } = item;
    if (node.matches(':disabled,[aria-disabled="true"]')) return null;
    const view = map.viewport();
    const rect = map.viewportRect(node, frames, view);
    if (!rect || rect[2] - rect[0] < 2 || rect[3] - rect[1] < 2 || !validHit(item, rect, view)) return null;
    const initial = pagePrivacy.sensitive(node);
    const type = node.matches('input,button') ? node.type : node.localName;
    const role = map.roleOf(node);
    const secrets = map.redactionSecrets();
    if (!secrets) return null;
    const nameOf = map.liveNames(secrets);
    const submit = submission(node, secrets);
    const form = submit?.preview ?? null;
    let eligible = false;
    let choice = null;
    let selectedId = null;
    let choiceProof = null;
    let already = false;
    const downloadTarget = node.matches('a[href][download]');
    switch (options.action) {
      case 'click':
        eligible = ['button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab', 'menuitem'].includes(role) ||
          pagePrivacy.editable(node);
        break;
      case 'type':
        eligible = plainEditor(node);
        break;
      case 'select': {
        const option = map.currentTarget(options.option, options.snapshot)?.node;
        if (node.localName !== 'select' || option?.closest('select') !== node ||
            option.matches(':disabled')) break;
        const label = option.label || option.text;
        selectedId = choiceId(node, option);
        if (selectedId === null || !label || label.length > 160 || pagePrivacy.clean(label, secrets) !== label) break;
        choice = label;
        choiceProof = [option.index, option.value, Array.from(node.selectedOptions, selected => [selected.index, selected.value])];
        eligible = true;
        already = option.selected;
        break;
      }
      case 'check':
        eligible = typeof options.checked === 'boolean' && node.localName === 'input' &&
          (type === 'checkbox' || type === 'radio' && options.checked);
        already = eligible && node.checked === options.checked;
        break;
      case 'download':
        eligible = downloadTarget && Boolean(endpoint(node.href, node.baseURI));
        break;
      default:
        return null;
    }
    const destination = node.matches('a[href]') ? endpoint(node.href, node.baseURI) : null;
    if (node.matches('a[href]') && !destination || form && (!form.complete || !form.uri)) eligible = false;
    const sensitive = initial || Boolean(form?.sensitive) ||
      options.action === 'type' && Array.from(formControls(node)).some(pagePrivacy.sensitive);
    const displayAddress = pagePrivacy.safeUrl(destination ?? form?.uri ?? location.href, node.baseURI, secrets);
    const description = {
      role, name: nameOf(node, role, initial), type, sensitive, eligible: eligible && !sensitive,
      destination, displayAddress, displaySource: pagePrivacy.safeUrl(location.origin, null, secrets),
      form, rect, view, choice, choiceId: selectedId, already, downloadTarget,
    };
    // These values are compared in the isolated world. The text typed by the owner is never sent.
    const proof = JSON.stringify([
      description, submit?.proof, choiceProof, node.getAttribute('target'), node.getAttribute('formtarget'),
      node.getAttribute('autocomplete'), node.getAttribute('inputmode'), node.getAttribute('readonly'),
      type === 'checkbox' || type === 'radio' ? node.checked : null,
    ]);
    return { description, proof };
  }

  function observe(active, node, requestClick, notify) {
    const signals = new AbortController();
    active.events = signals;
    active.pointer = null;
    active.releasedAt = null;
    active.initialEditor = null;
    active.beforeInput = null;
    active.effect = false;
    const root = pagePrivacy.ownerDocument(node);
    const listen = { capture: true, signal: signals.signal };
    root.addEventListener('pointerdown', event => {
      if (event.isTrusted && event.composedPath().includes(node)) active.pointer = event.pointerId;
    }, listen);
    root.addEventListener('pointerup', event => {
      if (event.isTrusted && active.pointer === event.pointerId && event.composedPath().includes(node)) {
        active.releasedAt = performance.now();
      }
    }, listen);
    root.addEventListener('pointercancel', event => {
      if (event.isTrusted && active.pointer === event.pointerId) {
        active.pointer = null;
        active.releasedAt = null;
      }
    }, listen);
    const eventType = { click: 'click', download: 'click', select: 'change', check: 'change' }[active.options.action];
    if (active.options.action !== 'type') root.addEventListener(eventType, event => {
      if (active.pointer === null || !event.isTrusted || !event.composedPath().includes(node)) return;
      if (requestClick && eventType === 'click' && !active.effect && active.releasedAt !== null) {
        notify?.({ event: 'request-click', time: root.defaultView.performance.timeOrigin + event.timeStamp });
      }
      active.effect = true;
    }, listen);
    root.addEventListener('click', event => {
      if (active.options.action !== 'type' && event.isTrusted && event.composedPath().includes(node)) {
        queueMicrotask(() => active.disarm?.());
      }
    }, listen);
  }

  function hasComposedFocus(element) {
    for (let node = element; node;) {
      const root = node.getRootNode();
      if (root.activeElement !== node) return false;
      node = root.host;
    }
    return true;
  }

  function editorFocused(active) {
    const { node, frames } = active.item;
    const doc = pagePrivacy.ownerDocument(node);
    return doc.hasFocus() && doc.designMode !== 'on' && map.currentTarget(active.options.ref, active.options.snapshot)?.node === node &&
      plainEditor(node) && hasComposedFocus(node) && frames.every(hasComposedFocus) &&
      node.selectionStart !== null && node.selectionEnd !== null;
  }

  function editorUnchanged(active) {
    const { node } = active.item;
    const initial = active.initialEditor;
    return Boolean(initial && !active.editorRevoked && !active.gestureRevoked && editorFocused(active) &&
      node.value === initial.value && node.selectionStart === initial.start && node.selectionEnd === initial.end);
  }

  function watchEditor(active, notify) {
    if (active.editorObserver) return;
    const invalidate = () => {
      if (preparation !== active || active.editorRevoked || active.effect || editorFocused(active)) return;
      active.beforeInput?.preventDefault();
      active.editorRevoked = true;
      active.editorObserver.disconnect();
      notify?.({ event: 'editor-invalidated', ticket: active.ticket });
    };
    const observeFocus = root => {
      active.editorObserver.observe(root, { subtree: true, attributes: true, childList: true, characterData: true });
      const listen = { capture: true, signal: active.events.signal };
      root.addEventListener('focusin', invalidate, listen);
      root.addEventListener('focusout', event => {
        // Focus transfers within one shadow root can be invisible to the window boundary.
        if (active.beforeInput && event.isTrusted) cancelOnEditorFocusOut(active, event.composedPath());
        queueMicrotask(invalidate);
      }, listen);
    };
    active.editorObserver = new MutationObserver(invalidate);
    for (const target of [active.item.node, ...active.item.frames]) {
      for (let root = target.getRootNode(); root; root = root.host?.getRootNode()) observeFocus(root);
    }
  }

  function handle(operation, options, notify) {
    if (operation === 'input-origins' || operation === 'input-tab-label') {
      const secrets = map.redactionSecrets();
      if (!secrets) return null;
      const source = Boolean(pagePrivacy.safeUrl(location.origin, null, secrets));
      if (operation === 'input-tab-label') return { source, title: options.includeTitle ? pagePrivacy.clean(document.title, secrets) : '' };
      return { source, destination: Boolean(options.destination && pagePrivacy.safeUrl(options.destination, null, secrets)) };
    }
    if (operation === 'input-locate') {
      const item = map.currentTarget(options.ref, options.snapshot);
      if (!item) return null;
      const view = map.viewport();
      const rect = map.viewportRect(item.node, item.frames, view);
      if (!options.describe) return rect ? { view, rect } : null;
      const secrets = map.redactionSecrets();
      if (!secrets) return null;
      const role = map.roleOf(item.node) ?? 'region';
      const name = map.liveNames(secrets)(item.node, role, pagePrivacy.sensitive(item.node));
      return { view, rect, role, name, snapshot: item.snapshotId };
    }
    if (operation === 'input-prepare') {
      clear();
      const item = map.currentTarget(options.ref, options.snapshot);
      const result = inspect(item, options);
      if (!result) return null;
      preparation = { ticket: ++serial, item, options, proof: result.proof };
      return { ticket: preparation.ticket, ...result.description };
    }
    const active = preparation;
    if (!active || active.ticket !== options.ticket) return null;
    const { node } = active.item;
    const current = map.currentTarget(active.options.ref, active.options.snapshot);
    if (operation === 'input-clear') {
      clear();
      return null;
    }
    if (current?.node !== node) return null;
    if (operation === 'input-validate' || operation === 'input-hit') {
      const fresh = inspect(current, active.options);
      if (active.committed || active.gestureRevoked || !fresh?.description.eligible || fresh.proof !== active.proof) return null;
      if (operation === 'input-validate' && !fresh.description.already) {
        active.disarm?.();
        if (!fence(active, fresh.description)) return null;
        observe(active, node, options.requestClick === true, notify);
      }
      return fresh.description;
    }
    if (operation === 'input-confirm-choice') {
      if (active.gestureRevoked || active.options.action !== 'select' || active.pointer === null) return null;
      const fresh = inspect(current, active.options);
      return fresh?.description.eligible && fresh.proof === active.proof ? fresh.description : null;
    }
    if (operation === 'input-editor') {
      if (active.options.action !== 'type' || active.committed || !Number.isFinite(active.releasedAt) ||
          active.gestureRevoked || performance.now() - active.releasedAt < EDITOR_SETTLE_MS ||
          active.editorRevoked || !editorFocused(active)) return null;
      watchEditor(active, notify);
      active.initialEditor ??= { value: node.value, start: node.selectionStart, end: node.selectionEnd };
      return { focused: true };
    }
    if (operation === 'input-commit') {
      if (active.options.action !== 'type' || active.committed) return false;
      active.committed = true;
      if (!editorUnchanged(active) || typeof options.text !== 'string' || !options.text.length ||
          options.text.length > 300 || /[\x00-\x1f\x7f-\x9f]/.test(options.text)) return false;
      const doc = pagePrivacy.ownerDocument(node);
      const win = doc.defaultView;
      const checkAfterPage = event => {
        if (event === active.beforeInput && !editorUnchanged(active)) event.preventDefault();
      };
      win.addEventListener('beforeinput', checkAfterPage);
      active.commitText = options.text;
      try {
        // Gecko resolves and retains this document's editor before calling its native
        // insert-text action. Text never travels on an asynchronous, focus-routed key.
        return Document.prototype.execCommand.call(doc, 'insertText', false, options.text) && active.effect;
      } finally {
        active.commitText = null;
        active.beforeInput = null;
        win.removeEventListener('beforeinput', checkAfterPage);
      }
    }
    if (operation === 'input-effect') {
      const { action, checked, option, snapshot } = active.options;
      let effective = !active.gestureRevoked && Boolean(active.effect);
      if (action === 'type') {
        const initial = active.initialEditor;
        effective &&= Boolean(initial && !active.editorRevoked && typeof options.text === 'string' && plainEditor(node) &&
          node.value === initial.value.slice(0, initial.start) + options.text + initial.value.slice(initial.end));
      }
      if (action === 'check') effective &&= node.checked === checked;
      if (action === 'select') effective &&= map.currentTarget(option, snapshot)?.node.selected === true;
      return { effective };
    }
    return null;
  }
  return { handle, retire: clear, fenceEmbeddedInput };
})();

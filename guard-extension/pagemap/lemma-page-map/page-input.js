// SPDX-License-Identifier: MPL-2.0

// The isolated ticket binds GeckoView input to the verified live DOM node.
const lemmaPageInput = (() => {
  const map = lemmaPageMap;
  const EDITOR_SETTLE_MS = 400;
  const EDITOR_PROOF_MS = 1_500;
  const EDITOR_NONCE = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
  const EMBEDDED_SURFACE = 'iframe,frame,object,embed';
  const RELEASE_EVENTS = ['pointerup', 'touchend', 'mouseup', 'click', 'auxclick', 'dblclick'];
  const lifecycleElements = new WeakMap();
  const disconnectActions = new WeakMap();
  let preparation;
  let serial = 0;

  function cancelNativeEdit(active) {
    if (!active || active.effect) return;
    active.beforeInput?.preventDefault();
    active.textInput?.preventDefault();
  }

  function revokeGesture(active, stage = 'revoked') {
    cancelNativeEdit(active);
    active.gestureRevoked = true;
    // The deadline must not overwrite an earlier rejected event.
    active.revocationStage ??= stage;
  }

  function clear() {
    cancelNativeEdit(preparation);
    preparation?.disarmKeys?.();
    preparation?.disarm?.();
    preparation?.stopWatchingDocuments?.();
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
    cancelNativeEdit(active);
    active.editorRevoked = true;
  }

  function rejectEditor(active) {
    try {
      active.sensitivityRefused ||= !plainEditor(active.item.node);
    } catch {
      active.sensitivityRefused = true;
    }
    active.editorRevoked = true;
    return false;
  }

  function restoreEditor(active) {
    const { value, start, end, direction } = active.initialEditor;
    const { node } = active.item;
    const editor = node.localName === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(editor, 'value').set.call(node, value);
    if (node.selectionStart !== null) editor.setSelectionRange.call(node, start, end, direction);
  }

  function watchDocument(doc, disconnect) {
    const win = doc.defaultView;
    const root = doc.documentElement;
    if (!win || !root) throw new Error('No live document root');
    let name = lifecycleElements.get(doc);
    if (!name) {
      const suffix = Array.from(crypto.getRandomValues(new Uint32Array(4)), part => part.toString(16)).join('-');
      name = 'lemma-editor-lifecycle-' + suffix;
      win.customElements.define(name, class extends win.HTMLElement {
        disconnectedCallback() { disconnectActions.get(this)?.(); }
      });
      lifecycleElements.set(doc, name);
    }
    const guard = doc.createElement(name);
    guard.style.setProperty('display', 'none', 'important');
    const remove = () => {
      disconnectActions.delete(guard);
      try { guard.remove(); } catch { /* A discarded frame has no live guard. */ }
    };
    disconnectActions.set(guard, disconnect);
    try {
      root.prepend(guard);
      if (!guard.isConnected || guard.parentNode !== doc.documentElement) throw new Error('Document changed');
      return remove;
    } catch (error) {
      remove();
      throw error;
    }
  }

  function captureAvailable(item) {
    const boundary = document.lemmaInputBoundary;
    if (!boundary) return false;
    try {
      // An initial blank or srcdoc frame can run its parent's code before
      // document-start. Child listeners attest for themselves via the port.
      return boundary.captures() && [item.node, ...item.frames].every(node => {
        const doc = pagePrivacy.ownerDocument(node);
        return /^https?:$/.test(doc.location.protocol);
      });
    } catch {
      return false;
    }
  }

  function embeddedCaptureReady(active) {
    return !active.item.frames.length || typeof browser === 'undefined' || active.embeddedReady;
  }

  function protectPendingEditor(active, doc) {
    if (!active.editListeners) return;
    if ([active.beforeInput, active.textInput].some(event => event?.eventPhase && event.defaultPrevented)) return;
    const win = doc.defaultView;
    // Gecko exposes the current dispatch while a page's legacy listener is
    // running, even when its event cannot leave an open shadow root.
    const pending = win?.event;
    if (pending?.isTrusted && pending.type === 'textInput' && pending.cancelable &&
        pending.data === active.commitText && pending.composedPath()[0] === active.item.node) {
      pending.preventDefault();
      if (pending.defaultPrevented) return;
    }
    // A passive or nested handler can prevent cancellation. Hold the native
    // editor read-only until Gecko returns. The control retains the attribute
    // across reinsertion, even if another open clears the Window listeners.
    const { node } = active.item;
    if (!active.releaseEditorLock) {
      const marker = `${lifecycleElements.get(doc)}/${active.ticket}`;
      const previous = node.getAttribute('readonly');
      active.releaseEditorLock = () => {
        if (node.getAttribute('readonly') !== marker) return;
        if (previous === null) node.removeAttribute('readonly');
        else node.setAttribute('readonly', previous);
      };
      node.setAttribute('readonly', marker);
    }
    win?.addEventListener('input', event => {
      if (!event.isTrusted || event.inputType !== 'insertText' || event.composedPath()[0] !== active.item.node) return;
      event.stopImmediatePropagation();
      restoreEditor(active);
    }, { capture: true, signal: active.editListeners.signal });
  }

  function checkEdit(active, event, path, owner, doc) {
    if (!active.commitText) return true;
    if (event.type === 'focusout') {
      cancelOnEditorFocusOut(active, path);
      return true;
    }
    const verified = doc === owner && path[0] === active.item.node;
    if (event.type === 'input') {
      if (!verified || event.inputType !== 'insertText') return true;
      // A legacy textInput listener may change the editor too. Roll back here,
      // in document-start capture, before any page input listener can run.
      if (active.editorRevoked || active.gestureRevoked || !editorFocused(active)) {
        rejectEditor(active);
        restoreEditor(active);
        return false;
      }
      active.effect = event.data === active.commitText;
      return true;
    }
    if (event.type === 'textInput') {
      // Gecko dispatches this separate cancelable event after beforeinput and
      // before touching the editor, even when beforeinput propagation stopped.
      if (verified && event.data === active.commitText && event.cancelable && editorUnchanged(active)) {
        active.textInput = event;
        return true;
      }
      return rejectEditor(active);
    }
    if (active.beforeInput || !verified || event.inputType !== 'insertText' ||
        event.data !== active.commitText || !event.cancelable || !editorUnchanged(active)) return rejectEditor(active);
    active.beforeInput = event;
    return true;
  }

  function fence(active, proof) {
    const owner = pagePrivacy.ownerDocument(active.item.node);
    const docs = [document];
    for (const frame of active.item.frames) docs.push(frame.contentDocument);
    if (!document.lemmaInputBoundary || docs.some(doc => !doc)) return false;
    const reject = () => revokeGesture(active, 'boundary');
    // Embedded documents get their own event path. Only the verified route may
    // receive input while the gesture is armed, including during frame creation.
    const removeGuards = [];
    const stopWatchingDocuments = () => {
      for (const remove of removeGuards.splice(0)) remove();
    };
    let restoreFrames;
    try {
      if (typeof exportFunction === 'function') {
        // Gecko's document.open() removes listeners before it disconnects the
        // tree. Custom-element reactions run synchronously during that removal.
        for (const doc of docs) removeGuards.push(watchDocument(doc, () => {
          if (active.effect) return;
          if (active.options.action === 'type') active.sensitivityRefused = true;
          reject();
          if (doc === owner) protectPendingEditor(active, doc);
        }));
      }
      restoreFrames = isolateEmbeddedInput(active.item.frames, docs, reject);
    } catch {
      stopWatchingDocuments();
      return false;
    }
    active.documents = docs;
    active.stopWatchingDocuments = stopWatchingDocuments;
    const clearBoundary = document.lemmaInputBoundary.arm((path, doc, eventType, event) => {
      if (active.gestureRevoked || doc !== owner) return false;
      const item = inputItem(active.options);
      if (item?.node !== active.item.node) return false;
      const view = map.viewport();
      const rect = map.viewportRect(item.node, item.frames, view);
      // A scroll gesture moves the page under the finger, so its target's rectangle legitimately changes. Every
      // other gesture requires the exact rectangle that was proved (B48: a drag of a moving element is refused).
      if (!active.options.scrollGesture &&
          (!rect || rect.some((value, index) => value !== proof.rect[index]) || !validHit(item, rect, view))) return false;
      if (['pointerup', 'touchend', 'mouseup'].includes(eventType)) {
        // Recheck after page DOWN handlers, in trusted capture before release
        // reaches any page listener. Do this before checkbox/radio pre-activation
        // at click, which intentionally changes the checked-state fingerprint.
        // A native select picker can already cover its underlying caption at
        // release. Reuse the private, picker-aware fingerprint used by the
        // native choice confirmation; public maps still reject that backdrop.
        if (active.options.scrollGesture) {
          // The page moved under the finger. Only the capture and the node's privacy are rechecked.
          if (!embeddedCaptureReady(active) || pagePrivacy.sensitive(item.node)) return false;
        } else {
          const fresh = inspect(item, active.options, { confirmChoice: active.options.action === 'select',
            confirmEditor: active.options.action === 'type' && editorFocused(active) && Boolean(proof.name) });
          if (!embeddedCaptureReady(active) || !fresh?.description.eligible || fresh.proof !== active.proof) return false;
        }
      }
      // A closed root hides even a trusted event's original node from
      // composedPath() at Window. Only the native actor can attest that the
      // exact prepared button received this event. A host hit is insufficient.
      const root = item.node.getRootNode();
      if (root.mode === 'closed' && path[0] === root.host && !path.includes(item.node)) {
        return event?.isTrusted === true && active.closedEvent === event && item.node.localName === 'button';
      }
      for (const member of path) {
        if (member === item.node) return true;
        // B48: a drag may end on the node its release was proved against (the drop target), never on another.
        if (active.dropNode && member === active.dropNode && ['pointerup', 'touchend', 'mouseup', 'pointermove', 'touchmove'].includes(eventType)) return true;
        if (member.nodeType === Node.ELEMENT_NODE && item.role === 'clickable' &&
            (map.roleOf(member, true, false) === 'clickable' || pagePrivacy.sensitive(member) ||
              member.matches('label,form,[role="slider"],[role="option"]'))) return false;
        if (member.nodeType === Node.ELEMENT_NODE && member.matches(
          'a[href],button,input,select,textarea,summary,[contenteditable],[role="button"],[role="link"],' +
          '[role="checkbox"],[role="radio"],[role="switch"],[role="tab"],[role="menuitem"]')) return false;
      }
      return false;
    }, reject, active.options.action === 'type' ? (event, path, doc) => checkEdit(active, event, path, owner, doc) : null);
    const deadline = setTimeout(() => {
      revokeGesture(active, 'deadline');
      // An Android release can already be queued. Keep the chrome fence
      // rejecting it until the host clears this ticket or the actor retires.
      if (!active.releaseNativeFence) active.disarm();
    }, 3_000);
    active.disarm = () => {
      clearTimeout(deadline);
      try { active.releaseNativeFence?.(); } catch { /* The chrome window may have retired. */ }
      active.releaseNativeFence = null;
      active.closedEvent = null;
      clearBoundary();
      restoreFrames();
      if (active.lease) {
        void browser.runtime.sendMessage({ type: 'lemma-input-release', token: active.lease }).catch(() => {});
        active.lease = null;
      }
    };
    return true;
  }

  function armNativeInput(active) {
    const arm = Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeInputFence')?.value;
    if (typeof arm !== 'function' || !active.documents) return false;
    active.releaseNativeFence?.();
    active.releaseNativeFence = arm([...active.item.frames, active.item.node], active.documents, (eventType, exactEvent) => {
      active.closedEvent = exactEvent;
      return preparation === active && !active.gestureRevoked && embeddedCaptureReady(active) &&
        (!RELEASE_EVENTS.includes(eventType) || active.pointer !== null);
    }, () => revokeGesture(active, 'capture'));
    return typeof active.releaseNativeFence === 'function';
  }

  async function fenceEmbeddedInput(ticket) {
    const active = preparation;
    if (!active || active.ticket !== ticket || active.gestureRevoked) return false;
    if (active.item.frames.length && !document.lemmaInputBoundary.canRelay) return false;
    const frames = active.item.frames.map(frame => browser.runtime.getFrameId(frame));
    active.lease = `${active.item.snapshotId}/${ticket}`;
    const locked = await browser.runtime.sendMessage({ type: 'lemma-input-fence', token: active.lease, frames });
    active.embeddedReady = locked === true;
    return active.embeddedReady && preparation === active && !active.gestureRevoked;
  }

  async function bindNativeEditor(ticket) {
    const active = preparation;
    if (!active || active.ticket !== ticket || active.options.action !== 'type' || active.gestureRevoked) return false;
    if (nativeEditor()) return true;
    try {
      return await browser.runtime.sendMessage({ type: 'lemma-bind-native-editor' }) === true &&
        preparation === active && Boolean(nativeEditor());
    } catch {
      return false;
    }
  }

  function nativeEditor() {
    const gate = Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeEditor')?.value;
    return typeof gate === 'function' ? gate : null;
  }

  function formControls(node) {
    return node.form ? pagePrivacy.formProperty(node.form, 'elements') : [];
  }

  function plainEditor(node) {
    return (node.localName === 'textarea' || node.localName === 'input' && ['text', 'search'].includes(node.type)) &&
      ['', 'text', 'search'].includes(node.inputMode) && !node.matches('[readonly],:disabled,[aria-disabled="true"]') &&
      !pagePrivacy.sensitive(node) && !Array.from(formControls(node)).some(pagePrivacy.sensitive);
  }

  function typingSecrets() {
    try {
      return pagePrivacy.canInspectShadows() ? map.redactionSecrets() : null;
    } catch {
      return null;
    }
  }

  function validTypeText(text) {
    return typeof text === 'string' && text.length > 0 && text.length <= 300 && !/[\x00-\x1f\x7f-\x9f]/.test(text);
  }

  function privateTypeText(text, secrets) {
    return !validTypeText(text) || !secrets || pagePrivacy.containsCredential(text, secrets);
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

  function deepestHit(root, x, y) {
    let node = root.elementFromPoint(x, y);
    for (let depth = 0; node && depth < 64; depth++) {
      const shadow = pagePrivacy.shadowTree?.(node) ?? node.shadowRoot;
      if (!shadow) return node;
      if (typeof shadow.elementFromPoint !== 'function') return null;
      const next = shadow.elementFromPoint(x, y);
      if (next === node) return node;
      node = next;
    }
    return null;
  }

  function validHit(item, rect, view) {
    let x = (rect[0] + rect[2]) / 2 + view.left;
    let y = (rect[1] + rect[3]) / 2 + view.top;
    let root = document;
    for (const frame of item.frames) {
      const hit = deepestHit(root, x, y);
      if (hit !== frame || !frame.contentDocument) return false;
      const bounds = frame.getBoundingClientRect();
      x = (x - bounds.left) * frame.offsetWidth / bounds.width - frame.clientLeft;
      y = (y - bounds.top) * frame.offsetHeight / bounds.height - frame.clientTop;
      root = frame.contentDocument;
    }
    const hit = deepestHit(root, x, y);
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

  // A label can activate a different node; a custom form control may submit
  // without the native submitter metadata. Until those paths have equivalent
  // proofs, do not authorize them as ordinary custom buttons.
  function safeCustomClick(node) {
    if (node.localName === 'label' || !pagePrivacy.canInspectShadows() || pagePrivacy.shadowTree(node)) return false;
    const interactive = candidate => candidate.matches('form,label,a[href],button,input,select,textarea,summary,[contenteditable]') ||
      pagePrivacy.editable(candidate) || pagePrivacy.sensitive(candidate) ||
      ['button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab', 'menuitem', 'slider', 'option', 'clickable']
        .includes(map.roleOf(candidate, true, false));
    for (let ancestor = map.parentOf(node); ancestor; ancestor = map.parentOf(ancestor)) {
      if (interactive(ancestor)) return false;
    }
    let inspected = 0;
    for (const child of node.querySelectorAll('*')) {
      if (++inspected > 128 || interactive(child) || pagePrivacy.shadowTree(child)) return false;
    }
    return true;
  }

  // A mapped label names its associated input. Send the ordinary click to
  // that input, so both classification and the native fence see its action.
  function inputItem(options) {
    const item = map.currentTarget(options.ref, options.snapshot);
    if (options.action !== 'click' || options.point || item?.role !== 'clickable' || item.node.localName !== 'label') return item;
    const label = item.node;
    const control = label.control;
    const root = label.getRootNode();
    if (!control?.matches('input:not([type="file" i]):not([type="hidden" i])') || control.getRootNode() !== root ||
        pagePrivacy.sensitive(label) || pagePrivacy.sensitive(control) ||
        label.matches(':disabled,[aria-disabled="true"]') ||
        [...label.querySelectorAll('a[href],label,button,input,select,textarea,[contenteditable]')].some(node => node !== control)) return item;
    const explicit = label.htmlFor;
    if (label.hasAttribute('for') && (!explicit || root.querySelectorAll('#' + CSS.escape(explicit)).length !== 1)) return item;
    const view = map.viewport();
    const rect = map.viewportRect(label, item.frames, view);
    if (!rect || !validHit(item, rect, view)) return item;
    const role = map.roleOf(control);
    return role ? { ...item, node: control, role, label } : item;
  }

  function inspect(item, options, { screenTypeText = false, currentSecrets, confirmChoice = false, confirmEditor = false } = {}) {
    if (!item) return null;
    // The dialog exception proves a focused key recipient only. Never use
    // that proof to prepare an ordinary gesture or an editor transaction.
    if (item.dialog && !options.key) return null;
    const { node, frames } = item;
    if (node.matches(':disabled,[aria-disabled="true"]')) return null;
    const view = map.viewport();
    const rect = map.viewportRect(node, frames, view);
    if (!rect || rect[2] - rect[0] < 2 || rect[3] - rect[1] < 2 || !validHit(item, rect, view)) return null;
    const point = options.point === true;
    const secrets = currentSecrets ?? (screenTypeText ? typingSecrets() : map.redactionSecrets());
    if (!secrets && !screenTypeText) return null;
    let screened = null;
    const names = (...entry) => secrets && (screened ??= map.liveNames(secrets, options.key && options.snapshot))(...entry);
    // B48: a point target may have no role at all (a canvas, a video, a plain container). It is a region.
    let liveRole = map.roleOf(node) ?? (point ? 'region' : null);
    if (liveRole === 'clickable') liveRole = map.clickableRole(item, names);
    if ((item.role === 'clickable') !== (liveRole === 'clickable')) return null;
    const custom = liveRole === 'clickable';
    const initial = pagePrivacy.sensitive(node) ||
      Boolean(custom && node.localName === 'label' && node.control && pagePrivacy.sensitive(node.control));
    const type = custom ? 'button' : node.matches('input,button') ? node.type : node.localName;
    // Both live preparation and semantic review feed the existing classifier
    // button metadata, not an unknown role that could skip a hand-off.
    const role = custom ? 'button' : liveRole;
    let name = confirmChoice ? map.confirmedChoiceName(node, liveRole, initial, secrets) :
      secrets ? names(node, liveRole, initial) : 'Sensitive field';
    if (confirmEditor && name === '' && !initial && secrets) name = map.confirmedEditorName(node, liveRole, secrets);
    if (item.label && secrets) {
      const labelName = map.liveNames(secrets)(item.label, 'clickable', false);
      if (!labelName || !name || labelName.includes(pagePrivacy.MASK) || name.includes(pagePrivacy.MASK)) return null;
      if (name !== labelName) name = `${labelName}, ${name}`;
      if (name.length > 160) return null;
    }
    // A covered caption can hide a human check even before the first
    // ticket. A modal key needs a proved name for the existing classifier.
    if (name === null || (item.dialog && !name)) return null;
    // Implicit Enter submissions belong in the same fingerprint as a submit
    // button. A change of action, method or fields invalidates the key proof.
    const submit = secrets ? submission(node, secrets) ??
      (options.key === 'Enter' ? implicitSubmission(node, secrets) : null) : null;
    const form = submit?.preview ?? null;
    const reached = !secrets ? null : options.drop ? dropControl(options.drop, names) :
      ['Enter', 'Space'].includes(options.key) ? pressedControl(node, liveRole, name, submit?.submitter, names, secrets) : null;
    let eligible = false;
    let choice = null;
    let selectedId = null;
    let choiceProof = null;
    let already = false;
    const downloadTarget = node.matches('a[href][download]');
    switch (options.action) {
      case 'click':
        // A point step may land on anything the Owner could tap. What it cannot be is an element the page map
        // cannot screen, a label (it activates another control) or an embedded surface (a frame is routed).
        eligible = point ? !node.matches(EMBEDDED_SURFACE) && node.localName !== 'label' &&
            !(name?.includes(pagePrivacy.MASK)) :
          custom ? Boolean(name && !name.includes(pagePrivacy.MASK) && safeCustomClick(node)) :
          ['button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab', 'menuitem'].includes(role) ||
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
    if (node.matches('a[href]') && !destination || form && (!form.complete || !form.uri) ||
        reached && (reached.name === null || reached.name.includes(pagePrivacy.MASK))) eligible = false;
    const sensitive = initial || Boolean(form?.sensitive) ||
      options.action === 'type' && Array.from(formControls(node)).some(pagePrivacy.sensitive) ||
      screenTypeText && privateTypeText(options.text, secrets);
    const displayAddress = secrets && pagePrivacy.safeUrl(destination ?? form?.uri ?? location.href, node.baseURI, secrets);
    const description = {
      role, name, type, sensitive, eligible: eligible && !sensitive,
      destination, displayAddress, displaySource: secrets && pagePrivacy.safeUrl(location.origin, null, secrets),
      form, rect, view, choice, choiceId: selectedId, already, downloadTarget, ...(reached && { reached }),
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
    const doc = pagePrivacy.ownerDocument(node);
    // Observe inside closed roots so composedPath() proves the real target.
    const pointerRoot = node.getRootNode().mode === 'closed' ? node.getRootNode() : doc;
    const listen = { capture: true, signal: signals.signal };
    pointerRoot.addEventListener('pointerdown', event => {
      if (event.isTrusted && event.composedPath().includes(node)) active.pointer = event.pointerId;
    }, listen);
    pointerRoot.addEventListener('pointerup', event => {
      if (event.isTrusted && active.pointer === event.pointerId && event.composedPath().includes(node)) {
        active.releasedAt = performance.now();
      }
    }, listen);
    pointerRoot.addEventListener('pointercancel', event => {
      if (event.isTrusted && active.pointer === event.pointerId) {
        active.pointer = null;
        active.releasedAt = null;
      }
    }, listen);
    const eventType = { click: 'click', download: 'click', select: 'change', check: 'change' }[active.options.action];
    // Native change bubbles inside a shadow tree without crossing its root.
    const effectRoot = eventType === 'change' ? node.getRootNode() : pointerRoot;
    if (eventType) effectRoot.addEventListener(eventType, event => {
      if (active.pointer === null || !event.isTrusted) return;
      const path = event.composedPath();
      if (eventType === 'change' ? path[0] !== node || node.getRootNode() !== effectRoot : !path.includes(node)) return;
      if (requestClick && eventType === 'click' && !active.effect && active.releasedAt !== null) {
        notify?.({ event: 'request-click', time: doc.defaultView.performance.timeOrigin + event.timeStamp,
          ref: active.options.ref, snapshot: active.options.snapshot });
      }
      active.effect = true;
    }, listen);
    pointerRoot.addEventListener('click', event => {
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
    try {
      const { node, frames } = active.item;
      const doc = pagePrivacy.ownerDocument(node);
      return doc.hasFocus() && doc.designMode !== 'on' && map.currentTarget(active.options.ref, active.options.snapshot)?.node === node &&
        plainEditor(node) && hasComposedFocus(node) && frames.every(hasComposedFocus) &&
        node.selectionStart !== null && node.selectionEnd !== null;
    } catch {
      return false;
    }
  }

  function editorUnchanged(active) {
    const { node } = active.item;
    const initial = active.initialEditor;
    return Boolean(initial && !active.editorRevoked && !active.gestureRevoked && editorFocused(active) &&
      node.value === initial.value && node.selectionStart === initial.start && node.selectionEnd === initial.end &&
      node.selectionDirection === initial.direction);
  }

  function editorSelection(node) {
    return { value: node.value, start: node.selectionStart, end: node.selectionEnd, direction: node.selectionDirection };
  }

  function editorRoute(active) {
    if (preparation !== active || !active.documents || active.sensitivityRefused ||
        active.gestureRevoked || !embeddedCaptureReady(active)) return null;
    return [...active.item.frames, active.item.node];
  }

  function liveEditorStatus(active) {
    if (!editorRoute(active)) return 'sensitive';
    if (editorUnchanged(active)) return true;
    rejectEditor(active);
    return active.sensitivityRefused ? 'sensitive' : false;
  }

  function watchEditor(active, notify) {
    if (active.editorObserver) return;
    const invalidate = () => {
      if (preparation !== active || active.editorRevoked || active.effect || editorFocused(active)) return;
      cancelNativeEdit(active);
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
        if ((active.beforeInput || Number.isFinite(active.focusedAt)) && event.isTrusted) {
          cancelOnEditorFocusOut(active, event.composedPath());
        }
        queueMicrotask(invalidate);
      }, listen);
    };
    active.editorObserver = new MutationObserver(invalidate);
    for (const target of [active.item.node, ...active.item.frames]) {
      for (let root = target.getRootNode(); root; root = root.host?.getRootNode()) observeFocus(root);
    }
  }

  // B48 point hit is descriptive only. It neither arms nor replaces the existing
  // input-hit ticket check. A caller must establish a separate native release fence.
  function pointHit(options) {
    const view = map.viewport();
    if (!Number.isFinite(options.x) || !Number.isFinite(options.y) ||
        options.x < 0 || options.y < 0 || options.x >= view.width || options.y >= view.height) return null;
    const secrets = map.redactionSecrets('map');
    if (!secrets) return null;
    let x = options.x + view.left;
    let y = options.y + view.top;
    let root = document;
    const frames = [];
    const unresolved = (frameOrigin = null, frameAddress = null) =>
      ({ resolved: false, eligible: false, frameOrigin, frameAddress });
    for (let depth = 0; depth < 64; depth++) {
      let node = root.elementFromPoint(x, y);
      if (!node) return unresolved();
      // Use the privileged privacy helper rather than Element.shadowRoot alone.
      for (let shadowDepth = 0; shadowDepth < 64; shadowDepth++) {
        const shadow = pagePrivacy.shadowTree(node);
        if (!shadow) break;
        if (typeof shadow.elementFromPoint !== 'function') return unresolved();
        const next = shadow.elementFromPoint(x, y);
        if (!next || next === node) break;
        node = next;
        if (shadowDepth === 63) return unresolved();
      }
      if (node.matches(EMBEDDED_SURFACE)) {
        if (!node.matches('iframe,frame')) return unresolved();
        let child = null;
        try { child = node.contentDocument; } catch { /* Cross-origin. */ }
        if (!child) {
          // src is a declaration, not proof of the live frame's origin after
          // redirects. Return a screened hint for handoff, never authorization.
          const declared = node.getAttribute('src');
          const address = declared ? pagePrivacy.safeUrl(declared, node.baseURI, secrets) : null;
          return unresolved(address ? new URL(address).origin : null, address);
        }
        const bounds = node.getBoundingClientRect();
        if (bounds.width <= 0 || bounds.height <= 0) return unresolved();
        x = (x - bounds.left) * node.offsetWidth / bounds.width - node.clientLeft;
        y = (y - bounds.top) * node.offsetHeight / bounds.height - node.clientTop;
        frames.push(node);
        root = child;
        continue;
      }
      // Match a nested span/icon to the actual control which would get the click.
      let target = node;
      for (let ancestor = node; ancestor; ancestor = map.parentOf(ancestor)) {
        const role = map.roleOf(ancestor);
        if (['button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab', 'menuitem'].includes(role) ||
            pagePrivacy.editable(ancestor) || ancestor.matches('label,input,select,textarea,button,a[href]')) {
          target = ancestor;
          break;
        }
      }
      const role = map.roleOf(target) ?? 'region';
      const type = target.matches('input,button') ? target.type : target.localName;
      const initial = pagePrivacy.sensitive(target) ||
        Boolean(target.matches('label') && target.control && pagePrivacy.sensitive(target.control));
      const name = map.liveNames(secrets)(target, role, initial);
      if (name === null) return unresolved();
      const form = submission(target, secrets)?.preview ?? null;
      const destination = target.matches('a[href]') ? endpoint(target.href, target.baseURI) : null;
      const rect = map.viewportRect(target, frames, view);
      if (!rect) return unresolved();
      const sensitive = initial || Boolean(form?.sensitive);
      const frameAddress = frames.length ? pagePrivacy.safeUrl(root.location.href, null, secrets) : null;
      if (frames.length && !frameAddress) return unresolved();
      return {
        resolved: true, eligible: false, role, name, type, sensitive,
        editable: pagePrivacy.editable(target), form, destination, rect, view,
        frameOrigin: frameAddress ? new URL(frameAddress).origin : null, frameAddress,
        displayAddress: pagePrivacy.safeUrl(destination ?? form?.uri ?? root.location.href, target.baseURI, secrets),
        displaySource: pagePrivacy.safeUrl(root.location.origin, null, secrets),
        downloadTarget: target.matches('a[href][download]'),
      };
    }
    return unresolved();
  }

  // Read-only focus evidence. This operation never installs a ticket or delivers input.
  // In particular a declared iframe URL is not proof of its current origin after redirects.
  function focused(options) {
    try {
      if (!document.hasFocus() || !pagePrivacy.canInspectShadows()) return { code: 'not_focused' };
      const secrets = map.redactionSecrets('map');
      if (!secrets) return null;
      let root = document;
      const frames = [];
      const visited = new Set();
      let node;
      while (root) {
        node = root.activeElement;
        if (!node || visited.has(node) || !node.isConnected) return { code: 'not_focused' };
        visited.add(node);
        const shadow = pagePrivacy.shadowTree(node);
        if (shadow?.activeElement) {
          root = shadow;
          continue;
        }
        if (node.matches('iframe,frame')) {
          const child = node.contentDocument;
          if (!child) {
            const src = node.getAttribute('src');
            const declared = src && endpoint(src, node.baseURI);
            const origin = declared && pagePrivacy.safeUrl(new URL(declared).origin, null, secrets);
            return { code: 'unreadable_frame', declaredFrameOrigin: origin || null };
          }
          frames.push(node);
          root = child;
          continue;
        }
        break;
      }
      if (!node || node === node.ownerDocument.body || node === node.ownerDocument.documentElement ||
          !hasComposedFocus(node) || !frames.every(hasComposedFocus)) return { code: 'not_focused' };
      // The same privacy check used for ordinary ref typing also covers other
      // sensitive fields in a form. Never publish a focused value.
      const sensitive = pagePrivacy.sensitive(node) || Array.from(formControls(node)).some(pagePrivacy.sensitive);
      if (sensitive) return { code: 'secure_field', sensitive: true };
      const action = options.action === 'type' ? 'type' : 'click';
      const result = inspect({ node, frames }, { action, text: options.text },
        { screenTypeText: action === 'type', currentSecrets: secrets });
      if (!result || result.description.sensitive) {
        return result?.description.sensitive ? { code: 'secure_field', sensitive: true } : null;
      }
      const frameOrigin = frames.length ? pagePrivacy.safeUrl(pagePrivacy.ownerDocument(node).location.origin, null, secrets) : null;
      if (frames.length && !frameOrigin) return null;
      // A requested ref can be compared without creating or replacing a snapshot.
      const item = options.ref && options.snapshot ? map.currentTarget(options.ref, options.snapshot) : null;
      const matchingRef = item?.node === node && item.frames.length === frames.length &&
        item.frames.every((frame, index) => frame === frames[index]);
      return {
        ...result.description,
        editable: pagePrivacy.editable(node),
        plainEditor: plainEditor(node),
        frameOrigin,
        ref: matchingRef ? options.ref : null,
        snapshot: matchingRef ? item.snapshotId : null,
      };
    } catch {
      return null;
    }
  }

  const POINT_ANCESTOR_ROLES = ['button', 'link', 'checkbox', 'radio', 'summary', 'switch', 'tab', 'menuitem',
    'clickable', 'slider', 'option'];

  // B48 Part B · the element a native tap at (x, y) would reach, walking open and closed shadow roots and
  // same-origin frames. A cross-origin frame is returned as [frameNode]: the bridge, not this script, can say
  // which origin the browser itself placed there.
  function resolvePointTarget(x, y, view) {
    let px = x + view.left;
    let py = y + view.top;
    let root = document;
    const frames = [];
    for (let depth = 0; depth < 64; depth++) {
      let node = root.elementFromPoint(px, py);
      if (!node) return { unresolved: true };
      for (let shadowDepth = 0; shadowDepth < 64; shadowDepth++) {
        const shadow = pagePrivacy.shadowTree(node);
        if (!shadow) break;
        if (typeof shadow.elementFromPoint !== 'function') return { unresolved: true };
        const next = shadow.elementFromPoint(px, py);
        if (!next || next === node) break;
        node = next;
        if (shadowDepth === 63) return { unresolved: true };
      }
      if (node.matches(EMBEDDED_SURFACE)) {
        if (!node.matches('iframe,frame')) return { unresolved: true };
        let child = null;
        try { child = node.contentDocument; } catch { /* Cross-origin. */ }
        if (!child || map.routedFrame(node)) return { unresolved: true, frameNode: node };
        const bounds = node.getBoundingClientRect();
        if (bounds.width <= 0 || bounds.height <= 0) return { unresolved: true };
        px = (px - bounds.left) * node.offsetWidth / bounds.width - node.clientLeft;
        py = (py - bounds.top) * node.offsetHeight / bounds.height - node.clientTop;
        frames.push(node);
        root = child;
        continue;
      }
      // A span or icon inside a control is that control's tap. A canvas or video is itself the target.
      let target = null, result = null;
      for (let ancestor = node; ancestor; ancestor = map.parentOf(ancestor)) {
        if (POINT_ANCESTOR_ROLES.includes(map.roleOf(ancestor, true, false)) || pagePrivacy.editable(ancestor) ||
            ancestor.matches('label,input,select,textarea,button,a[href],canvas,video')) {
          target = ancestor;
          break;
        }
        // A heading or a result with its own action is the target only when no control holds it.
        if (map.roleOf(ancestor) === 'clickable') result ??= ancestor;
      }
      return { node: target ?? result ?? node, frames };
    }
    return { unresolved: true };
  }

  // B48 Part B · prepare a point step. The element under the point joins a private one-target snapshot and then
  // takes the ordinary `input-prepare` path, so its description, ticket, fences and release proof are the ones a
  // ref step on that element would get. `kind` is tap, drag or scroll; a drag also names where it ends.
  function pointPrepare(options) {
    const view = map.viewport();
    if (options.expectedWidth !== undefined || options.expectedHeight !== undefined) {
      if (!(Math.abs(view.width - options.expectedWidth) <= 1 && Math.abs(view.height - options.expectedHeight) <= 1 &&
          Math.abs(view.left) <= 0.5 && Math.abs(view.top) <= 0.5)) return null;
    }
    const inside = value => Number.isFinite(value) && value >= 0 && value <= 1;
    if (!inside(options.fx) || !inside(options.fy) || !['tap', 'drag', 'scroll'].includes(options.kind)) return null;
    if (!map.redactionSecrets('map')) return null;
    const hit = resolvePointTarget(options.fx * view.width, options.fy * view.height, view);
    if (hit.unresolved) return hit.frameNode ? { unresolved: true, frameNode: hit.frameNode } : { unresolved: true };
    let drop = null;
    if (options.kind === 'drag') {
      if (!inside(options.toFx) || !inside(options.toFy)) return null;
      drop = resolvePointTarget(options.toFx * view.width, options.toFy * view.height, view);
      // A drop never crosses into another document and never lands on something private.
      if (drop.unresolved || drop.frames.length !== hit.frames.length ||
          drop.frames.some((frame, index) => frame !== hit.frames[index]) ||
          pagePrivacy.sensitive(drop.node) || drop.node.matches('input[type="file" i]')) return null;
    }
    const registered = map.registerPointTarget(hit.node, hit.frames);
    if (!registered) return null;
    const result = handle('input-prepare', { action: 'click', snapshot: registered.snapshot, ref: registered.ref,
      point: true, scrollGesture: options.kind === 'scroll', drop: drop && drop.node !== hit.node ? drop.node : null });
    if (!result || !preparation) return null;
    preparation.dropNode = drop?.node ?? null;
    return { ...result, snapshot: registered.snapshot, ref: registered.ref, editable: pagePrivacy.editable(hit.node),
      frameOrigin: null };
  }

  // The control a drag ends on, by the role and the name a tap on it would have.
  function dropControl(node, names) {
    const role = map.roleOf(node);
    return POINT_ANCESTOR_ROLES.includes(role) ? { role, name: names(node, role, pagePrivacy.sensitive(node)) } : null;
  }

  // The focused element, through shadow roots and same-origin frames. [code] refuses; a cross-origin frame has no
  // answer here (the bridge reports its browser-identified origin).
  function findFocused() {
    if (!document.hasFocus() || !pagePrivacy.canInspectShadows()) return { code: 'not_focused' };
    let root = document;
    const frames = [];
    const visited = new Set();
    let node;
    while (root) {
      node = root.activeElement;
      if (!node || visited.has(node) || !node.isConnected) return { code: 'not_focused' };
      visited.add(node);
      const shadow = pagePrivacy.shadowTree(node);
      if (shadow?.activeElement) {
        root = shadow;
        continue;
      }
      if (node.matches('iframe,frame')) {
        let child = null;
        try { child = node.contentDocument; } catch { /* Cross-origin. */ }
        if (!child || map.routedFrame(node)) return { code: 'unreadable_frame', frameNode: node };
        frames.push(node);
        root = child;
        continue;
      }
      break;
    }
    if (!node || node === node.ownerDocument.body || node === node.ownerDocument.documentElement ||
        !hasComposedFocus(node) || !frames.every(hasComposedFocus)) return { code: 'not_focused' };
    return { node, frames };
  }

  // B48 Part C · pressing Enter in a form control submits that form as the browser would: it clicks the form's
  // default submit button, or, with no submit button, submits a form that has a single text-like field. The
  // preview is the one a tap on that submit control would show, so Enter classifies, approves and request-gates as
  // the submit itself (specs/B48.md Safety 4). A form that Enter would not submit has no preview here.
  const TEXTUAL = ['text', 'search', 'url', 'tel', 'email', 'password', 'number', 'date', 'month', 'week', 'time',
    'datetime-local'];
  // Gecko leaves these out when it counts the fields of a form that has no submit button.
  const UNCOUNTED = ['number', 'date', 'time', 'datetime-local'];

  // The first submit button in tree order, wherever it is. A form does not list its image buttons.
  function defaultSubmitter(node) {
    const images = node.getRootNode().querySelectorAll('input[type="image" i]');
    return [...formControls(node), ...images].filter(control => control.form === node.form &&
      control.matches('button,input') && ['submit', 'image'].includes(control.type) && !control.matches(':disabled'))
      .sort((a, b) => a.compareDocumentPosition(b) & Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1)[0];
  }

  // What the key presses besides the focused field: the submit button of its form, by the name a tap on it would have.
  // A button that is not shown is pressed all the same, and a focus ring can hide the caption of a focused control.
  // Its own text names it then.
  function pressedControl(node, role, name, submitter, names, secrets) {
    const text = control => pagePrivacy.clean(control.localName === 'input' ? control.value : control.textContent, secrets);
    if (submitter) {
      const shown = names(submitter, 'button', false);
      return { role: 'button', name: shown === '' ? text(submitter) : shown };
    }
    const own = name === '' && ['button', 'link', 'tab', 'menuitem', 'clickable'].includes(role) ? text(node) : '';
    return own ? { role, name: own } : null;
  }

  function implicitSubmission(node, secrets) {
    const form = node.form;
    if (!form || !node.matches('input,select,textarea,button')) return null;
    const controls = Array.from(formControls(node));
    const found = defaultSubmitter(node);
    // A focused button that submits nothing itself is pressed itself.
    const submitter = node.matches('button,input[type="button" i],input[type="reset" i]') ? null : found;
    if (found?.type === 'submit') return { ...submission(found, secrets), submitter };
    const textual = controls.filter(control => control.localName === 'input' && TEXTUAL.includes(control.type));
    const counted = textual.filter(control => !UNCOUNTED.includes(control.type));
    if (!found && (node.localName !== 'input' || ![...TEXTUAL, 'checkbox', 'radio'].includes(node.type) ||
        textual.length !== 1 && counted.length !== 1)) return null;
    const { action, method, encoding } = pagePrivacy.formDetails(form, found);
    const uri = endpoint(action, node.baseURI);
    const fields = [];
    const exact = [];
    let complete = Boolean(uri) && ['get', 'post'].includes(method);
    let sensitive = false;
    for (const field of controls) {
      if (!field.name || field.matches(':disabled') || ['button', 'reset', 'submit'].includes(field.type)) continue;
      if (['checkbox', 'radio'].includes(field.type) && !field.checked) continue;
      if (!field.matches('input, textarea, select') || field.type === 'file' ||
          field.hasAttribute('dirname') || field.name === '_charset_') {
        complete = false;
        continue;
      }
      const privateName = pagePrivacy.containsCredential(field.name, secrets);
      const name = privateName ? pagePrivacy.MASK : pagePrivacy.clean(field.name, secrets, 160);
      if (!name) complete = false;
      const isSensitive = pagePrivacy.sensitive(field) || privateName;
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
    return { preview: { uri, method, fields, complete, sensitive }, proof: [exact, encoding], submitter };
  }

  // B48 Part C · prepare a key press or focused typing. The focused element joins a private one-target snapshot and
  // takes the ordinary prepare path (typing as a `type` on it, a key as a tap-like action on it). A password,
  // one-time-code, card or other sensitive recipient is refused here, before any key exists.
  function keyPrepare(options) {
    const found = findFocused();
    if (found.code) return found.frameNode ? { code: found.code, frameNode: found.frameNode } : { code: found.code };
    const { node, frames } = found;
    if (pagePrivacy.sensitive(node) || Array.from(formControls(node)).some(pagePrivacy.sensitive) ||
        frames.some(frame => pagePrivacy.sensitive(frame))) return { code: 'secure_field', sensitive: true };
    const typing = typeof options.text === 'string';
    const registered = map.registerPointTarget(node, frames, !typing && typeof options.key === 'string');
    if (!registered) return null;
    const prepared = handle('input-prepare', typing
      ? { action: 'type', snapshot: registered.snapshot, ref: registered.ref, text: options.text }
      : { action: 'click', snapshot: registered.snapshot, ref: registered.ref, point: true, key: String(options.key) });
    if (!prepared || !preparation) return null;
    preparation.keyPrepared = !typing;
    const result = { ...prepared, snapshot: registered.snapshot, ref: registered.ref, editable: pagePrivacy.editable(node),
      plainEditor: plainEditor(node), frameOrigin: null };
    return result;
  }

  // The recipient at the moment of delivery. [first] also demands the prepared description unchanged; later
  // presses of a repeat only need the same node, still focused, still public and enabled.
  function keyVerify(options) {
    const active = preparation;
    if (!active?.keyPrepared || active.ticket !== options.ticket || active.gestureRevoked) return false;
    const found = findFocused();
    if (found.code || found.node !== active.item.node || found.frames.length !== active.item.frames.length ||
        found.frames.some((frame, index) => frame !== active.item.frames[index])) return false;
    const node = found.node;
    if (node.matches(':disabled,[aria-disabled="true"]') || pagePrivacy.sensitive(node) ||
        Array.from(formControls(node)).some(pagePrivacy.sensitive)) return false;
    if (options.first === true || active.options.key === 'Enter' || active.options.key === 'Space' || active.item.dialog) {
      const current = map.currentTarget(active.options.ref, active.options.snapshot);
      const secrets = map.redactionSecrets('map', active.options.snapshot);
      const fresh = secrets && current && inspect(current, active.options, { currentSecrets: secrets });
      return fresh?.description.eligible === true && fresh.proof === active.proof;
    }
    return true;
  }

  // Arm the document-start boundary around a key delivery: only the proved key, from the proved recipient, passes.
  function keyArm(options, notify) {
    const active = preparation;
    if (!active?.keyPrepared || active.ticket !== options.ticket || !document.lemmaInputBoundary?.armKeys) return false;
    const expected = String(active.options.key);
    const wire = { Enter: 'Enter', Escape: 'Escape', Tab: 'Tab', 'Shift+Tab': 'Tab', Backspace: 'Backspace', Delete: 'Delete',
      ArrowUp: 'ArrowUp', ArrowDown: 'ArrowDown', ArrowLeft: 'ArrowLeft', ArrowRight: 'ArrowRight', Home: 'Home',
      End: 'End', PageUp: 'PageUp', PageDown: 'PageDown', Space: ' ' };
    const wanted = wire[expected];
    if (!wanted) return false;
    active.disarmKeys?.();
    active.disarmKeys = document.lemmaInputBoundary.armKeys((event, path) => {
      if (!event.isTrusted || preparation !== active || active.gestureRevoked) return false;
      const key = event.key === 'Spacebar' ? ' ' : event.key;
      if (key !== wanted && key !== 'Shift') return false;
      if (!path.includes(active.item.node)) return false;
      // A held submit starts when the activating event reaches the page: Enter on key down, Space on key up.
      if (options.requestClick === true && key === wanted && !active.requestSent &&
          event.type === (expected === 'Space' ? 'keyup' : 'keydown') && ['Enter', 'Space'].includes(expected)) {
        active.requestSent = true;
        notify?.({ event: 'request-click', time: performance.timeOrigin + event.timeStamp,
          ref: active.options.ref, snapshot: active.options.snapshot });
      }
      return true;
    }, () => revokeGesture(active));
    return true;
  }

  // Describe, without a ticket, a target a frame's own script located. The frame script owns the node; the top
  // script only relays this to it. No input is ever armed by this.
  function frameDescribe(options) {
    const item = map.currentTarget(options.ref, options.snapshot);
    const secrets = map.redactionSecrets('map');
    if (!item || !secrets) return null;
    const result = inspect(item, { action: 'click', point: true }, { currentSecrets: secrets });
    return result ? { ...result.description, eligible: false, snapshot: options.snapshot, ref: options.ref } : null;
  }

  function handle(operation, options, notify) {
    if (operation === 'input-hold-check') {
      const active = preparation;
      if (!active || active.ticket !== options.ticket || active.gestureRevoked ||
          active.options.ref !== options.ref || active.options.snapshot !== options.snapshot) return false;
      const item = inputItem(active.options);
      const form = item?.node.form;
      if (!item || !form || item.node !== active.item.node || item.frames.length) return false;
      const baseTarget = pagePrivacy.ownerDocument(form).querySelector('base[target]')?.getAttribute('target');
      const formTarget = form.getAttribute('target') ?? baseTarget;
      const overrides = active.keyPrepared ? Array.from(form.elements).filter(node =>
        ['submit', 'image'].includes(node.type) && node.hasAttribute('formtarget')) :
        item.node.hasAttribute('formtarget') ? [item.node] : [];
      const sameFrame = target => !target || target.toLowerCase() === '_self';
      return sameFrame(formTarget) && overrides.every(node => sameFrame(node.getAttribute('formtarget')));
    }
    if (operation === 'input-point-prepare') return pointPrepare(options);
    if (operation === 'input-key-prepare') return keyPrepare(options);
    if (operation === 'input-key-verify') return keyVerify(options);
    if (operation === 'input-key-arm') return keyArm(options, notify);
    if (operation === 'input-frame-describe') return frameDescribe(options);
    if (operation === 'input-point-hit') return pointHit(options);
    if (operation === 'input-focused') return focused(options);
    if (operation === 'input-origins') {
      const secrets = map.redactionSecrets();
      if (!secrets) return null;
      const source = Boolean(pagePrivacy.safeUrl(location.origin, null, secrets));
      return { source, destination: Boolean(options.destination && pagePrivacy.safeUrl(options.destination, null, secrets)) };
    }
    if (operation === 'input-locate') {
      if (options.describe && document.lemmaInputBoundary?.captures() !== true) return null;
      const item = map.currentTarget(options.ref, options.snapshot);
      if (!item) return null;
      const view = map.viewport();
      const rect = map.viewportRect(item.node, item.frames, view);
      if (!options.describe) return rect ? { view, rect } : null;
      const secrets = map.redactionSecrets('map');
      if (!secrets) return null;
      const names = map.liveNames(secrets);
      let role = map.roleOf(item.node) ?? 'region';
      if (role === 'clickable') role = map.clickableRole(item, names);
      if ((item.role === 'clickable') !== (role === 'clickable')) return null;
      const sensitive = pagePrivacy.sensitive(item.node) ||
        Boolean(role === 'clickable' && item.node.localName === 'label' && item.node.control && pagePrivacy.sensitive(item.node.control));
      const name = names(item.node, role, sensitive);
      return { view, rect, role: role === 'clickable' ? 'button' : role, name, snapshot: item.snapshotId };
    }
    if (operation === 'input-prepare') {
      clear();
      const item = inputItem(options);
      const result = inspect(item, options, { screenTypeText: options.action === 'type' });
      if (!result) return null;
      preparation = { ticket: ++serial, item, options, proof: result.proof };
      return { ticket: preparation.ticket, ...result.description };
    }
    const active = preparation;
    if (!active || active.ticket !== options.ticket) {
      if (operation === 'input-screen') return false;
      return operation === 'input-prove' || operation === 'input-commit' ? 'sensitive' : null;
    }
    const { node } = active.item;
    const current = inputItem(active.options);
    if (operation === 'input-clear') {
      clear();
      return null;
    }
    if (operation === 'input-screen') {
      if (current?.node !== node || active.committed || active.gestureRevoked || !captureAvailable(current)) return false;
      const secrets = map.redactionSecrets('map', active.keyPrepared && active.options.snapshot);
      const fresh = secrets && inspect(current, active.options, {
        screenTypeText: active.options.action === 'type', currentSecrets: secrets,
      });
      return fresh?.description.eligible === true && fresh.proof === active.proof;
    }
    // An ordinary click may dismiss its own dialog synchronously. Only the
    // ticket's already observed trusted release and click can prove delivery
    // after removal. No new input or authorization uses a disconnected node.
    if (operation === 'input-effect' && active.options.action === 'click' && !node.isConnected) {
      return { effective: !active.gestureRevoked && active.effect === true && Number.isFinite(active.releasedAt) };
    }
    if (current?.node !== node && !['input-prove', 'input-commit'].includes(operation)) {
      return operation === 'input-editor' && active.sensitivityRefused ? 'sensitive' : null;
    }
    if (operation === 'input-validate' || operation === 'input-hit') {
      // B48 Part E: in a frame that is the route of a gesture, the top document takes the one-frame lease from the
      // browser's registry before it asks for the hit. A top document never takes this path.
      if (operation === 'input-hit' && options.leased === true && window.top && window !== window.top &&
          !active.item.frames.length) active.embeddedReady = true;
      const fresh = inspect(current, active.options);
      if (active.committed || active.gestureRevoked || !fresh?.description.eligible || fresh.proof !== active.proof) return null;
      if (!fresh.description.already && (!captureAvailable(current) || operation === 'input-hit' && !embeddedCaptureReady(active))) {
        active.gestureRevoked = true;
        return null;
      }
      if (operation === 'input-validate' && !fresh.description.already) {
        active.disarm?.();
        active.stopWatchingDocuments?.();
        active.events?.abort();
        active.embeddedReady = false;
        if (!fence(active, fresh.description)) return null;
        observe(active, node, options.requestClick === true, notify);
        // A second Android tap can land on the focused editor's native caret handle.
        // Keep this exact focus under observation while the embedded fence is confirmed.
        if (active.options.action === 'type' && editorFocused(active)) {
          active.focusedAt = performance.now();
          active.initialEditor = editorSelection(node);
          watchEditor(active, notify);
        }
      }
      if (operation === 'input-hit' && !fresh.description.already && typeof exportFunction === 'function') {
        if (!armNativeInput(active)) {
          revokeGesture(active);
          return null;
        }
        fresh.description.durableCapture = true;
      }
      if (Number.isFinite(active.focusedAt)) {
        if (active.editorRevoked || !editorFocused(active)) return null;
        return { ...fresh.description, focusedEditor: true };
      }
      const previous = node.getRootNode().activeElement;
      if (active.options.action === 'type' && previous !== node && previous?.matches('input,textarea')) {
        return { ...fresh.description, switchingEditor: true };
      }
      return fresh.description;
    }
    if (operation === 'input-confirm-choice') {
      if (active.gestureRevoked || active.options.action !== 'select' || active.pointer === null ||
          !captureAvailable(current) || !embeddedCaptureReady(active)) return null;
      const fresh = inspect(current, active.options, { confirmChoice: true });
      return fresh?.description.eligible && fresh.proof === active.proof ? { choiceId: fresh.description.choiceId } : null;
    }
    if (operation === 'input-editor') {
      if (active.sensitivityRefused) return 'sensitive';
      const settledFrom = active.releasedAt ?? active.focusedAt;
      if (active.options.action !== 'type' || active.committed) return null;
      const pending = waiting => options.traceEditor ? { focused: false, waiting } : null;
      if (active.gestureRevoked || active.editorRevoked) return pending(active.revocationStage ?? 'revoked');
      if (!Number.isFinite(settledFrom)) return pending(active.pointer === null ? 'pointer' : 'release');
      if (performance.now() - settledFrom < EDITOR_SETTLE_MS) return pending('settling');
      if (!editorFocused(active)) return pending('focus');
      watchEditor(active, notify);
      active.initialEditor ??= editorSelection(node);
      return { focused: true };
    }
    if (operation === 'input-prove') {
      const nonce = options.nonce;
      const route = editorRoute(active);
      if (active.options.action !== 'type' || active.committed || active.editorProof || !route ||
          current?.node !== node || typeof nonce !== 'string' || !EDITOR_NONCE.test(nonce) ||
          nativeEditor()?.(route, active.documents, nonce) !== nonce) return 'sensitive';
      const ready = liveEditorStatus(active);
      if (ready !== true) return ready;
      active.editorProof = { nonce, documents: active.documents, expires: performance.now() + EDITOR_PROOF_MS };
      return { ticket: active.ticket, nonce };
    }
    if (operation === 'input-commit') {
      if (active.options.action !== 'type' || active.committed) return false;
      active.committed = true;
      if (!validTypeText(options.text)) return false;
      const proof = active.editorProof;
      active.editorProof = null;
      const route = editorRoute(active);
      const gate = nativeEditor();
      if (!route || current?.node !== node || !proof || proof.nonce !== options.nonce || proof.documents !== active.documents ||
          !gate || options.text !== active.options.text || performance.now() >= proof.expires) return 'sensitive';
      // Gecko calls this before dispatch and again after the page's pre-edit handlers.
      const canEdit = () => performance.now() >= proof.expires || privateTypeText(options.text, typingSecrets()) ?
        'sensitive' : liveEditorStatus(active);
      const ready = liveEditorStatus(active);
      if (ready !== true) return ready;
      const doc = pagePrivacy.ownerDocument(node);
      const root = node.getRootNode();
      const checkShadowEdit = event => {
        // Gecko's textInput stays inside its shadow root. The later composed
        // input still reaches the document-start boundary if this check is stopped.
        if (!event.isTrusted || event.composed || checkEdit(active, event, event.composedPath(), doc, doc)) return;
        event.preventDefault();
        event.stopImmediatePropagation();
      };
      const editListeners = new AbortController();
      active.editListeners = editListeners;
      try {
        if (root.host) root.addEventListener('textInput', checkShadowEdit, { capture: true, signal: editListeners.signal });
        active.commitText = options.text;
        const result = gate(route, active.documents, proof.nonce, options.text, canEdit);
        const applied = result === true && active.effect;
        // A canceled edit may have no later native event on which to recheck.
        if (!applied && active.beforeInput && !editorFocused(active)) rejectEditor(active);
        return active.sensitivityRefused || result === 'sensitive' ? 'sensitive' : applied;
      } finally {
        active.commitText = null;
        active.beforeInput = null;
        active.textInput = null;
        active.editListeners = null;
        editListeners.abort();
        active.releaseEditorLock?.();
        active.releaseEditorLock = null;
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
  // This separate operation is invoked only by the authenticated Owner-device channel. File controls
  // stay sensitive in every generic page read and input path.
  const fileAnchors = new WeakMap();
  // A witness does not keep the page's File alive. Native forgets its random ticket when the binding ends.
  const assignedFiles = new WeakMap();
  let transfer = null;

  function retireFile(ticket = transfer?.ticket) {
    if (!transfer || transfer.ticket !== ticket) return;
    clearTimeout(transfer.timer);
    transfer.bytes?.fill(0);
    transfer = null;
  }

  function acceptsFile(node, options) {
    const rules = node.accept.toLowerCase().split(',').map(rule => rule.trim()).filter(Boolean);
    const type = options.mimeType;
    if (rules.length && !rules.some(rule => rule.startsWith('.') ? options.name.toLowerCase().endsWith(rule) :
      rule === type || rule.endsWith('/*') && rule.slice(0, -1) === type.split('/')[0] + '/')) return false;
    for (const key of ['data-max-size', 'data-max-bytes', 'max']) {
      const cap = node.getAttribute(key);
      if (cap !== null && (!/^\d+$/.test(cap) || Number(cap) < options.size)) return false;
    }
    return true;
  }

  // Recount in the live document too. A duplicate inserted since the guarded map, including a
  // hidden field, makes the approved name ambiguous even though it has no mapped reference.
  function uniqueFileField(expected, field) {
    let found = false, remaining = 20_000;
    const doc = pagePrivacy.ownerDocument(expected);
    const roots = [doc];
    while (roots.length) {
      const tree = doc.createTreeWalker(roots.pop(), NodeFilter.SHOW_ELEMENT);
      for (let node = tree.nextNode(); node; node = tree.nextNode()) {
        if (--remaining < 0) return false;
        if (node.localName === 'input') {
          if (node.type === 'file' && (node.name || node.id) === field) {
            if (found || node !== expected) return false;
            found = true;
          }
        } else {
          const shadow = pagePrivacy.shadowTree(node);
          if (shadow) roots.push(shadow);
        }
      }
    }
    return found;
  }

  // The hub authenticates the port. In the same turn as the setter, also
  // require the live frame tree to contain just this child at the named origin.
  // This includes a new empty or hidden sibling that has not connected yet.
  function soleFileWindow(expected, origin) {
    const windows = [window.top];
    let found = false;
    for (const parent of windows) {
      if (parent.length > 16 - (windows.length - 1)) return false;
      for (let i = 0; i < parent.length; i++) {
        const child = parent[i];
        windows.push(child);
        try {
          if (child.location.origin !== origin) continue;
        } catch {
          // Other origins are opaque. The extension checks their browser-reported origins.
          if (child === expected) return false;
          continue;
        }
        if (found || child !== expected) return false;
        found = true;
      }
    }
    return found;
  }

  function fileEmbedding(item, plan) {
    const child = item.frames.at(-1);
    const doc = pagePrivacy.ownerDocument(item.node);
    if (plan.frame === 'top') return window === window.top && !child ? { id: 0 } : null;
    if (doc.location.protocol !== 'https:' || doc.location.origin !== plan.frame ||
        !soleFileWindow(doc.defaultView, plan.frame)) return null;
    if (window !== window.top) return !child ? { id: 0 } : null;
    if (!child || child.contentDocument !== doc || plan.origin !== plan.frame) return null;
    let id;
    try { id = browser.runtime.getFrameId(child); } catch { return null; }
    return Number.isSafeInteger(id) && id > 0 ? { id, child } : null;
  }

  async function localFileRoute(route, plan) {
    try {
      return await browser.runtime.sendMessage({ type: 'lemma-frame-file-local',
        frameId: route.id, origin: plan.frame }) === true;
    } catch { return false; }
  }

  function inspectFile(options, snapshot, verifying = false) {
    if (document.visibilityState !== 'visible' || Date.now() >= options.expires ||
        location.protocol !== 'https:' || location.origin !== (options.frame === 'top' ? options.origin : options.frame)) return null;
    const localChild = window === window.top && options.frame !== 'top';
    const targets = map.fileTargets(snapshot)?.local.filter(({ item }) =>
      Boolean(item.frames.length) === localChild && (item.node.name || item.node.id) === options.field);
    if (targets?.length !== 1) return null;
    const { item, ref } = targets[0];
    const { node } = item;
    const route = fileEmbedding(item, options);
    if (!route || !verifying && !options.refs.includes(ref) || node.type !== 'file' || !uniqueFileField(node, options.field) ||
        node.matches(':disabled,[aria-disabled="true"],[readonly],[webkitdirectory]') ||
        !verifying && node.files?.length !== 0 || !acceptsFile(node, options)) return null;
    const view = map.viewport();
    const rect = map.viewportRect(node, item.frames, view);
    if (!rect || !validHit(item, rect, view) || pagePrivacy.masksText(getComputedStyle(node))) return null;
    const secrets = map.redactionSecrets();
    const labels = ['id', 'name', 'aria-label', 'placeholder', 'title'].map(key => node.getAttribute(key) ?? '');
    for (const label of [...(node.labels ?? []), ...pagePrivacy.referencedLabels(node)]) labels.push(label.textContent);
    if (!secrets || labels.some(text => pagePrivacy.credentialLabel(text) || pagePrivacy.containsCredential(text, secrets)) ||
        pagePrivacy.declaredAutocomplete(node).some(value => value !== 'on' && value !== 'off') ||
        Array.from(formControls(node)).some(field => field.type !== 'file' && pagePrivacy.sensitive(field))) return null;
    const form = node.form;
    const details = form && pagePrivacy.formDetails(form);
    const action = details && pagePrivacy.safeUrl(details.action, node.baseURI, secrets);
    if (form && (!action || !action.startsWith('https://') ||
        new URL(details.action, node.baseURI).origin !== new URL(action).origin)) return null;
    // Keep the complete action (including its query) inside the isolated world, never in evidence.
    const proof = JSON.stringify([location.href, pagePrivacy.ownerDocument(node).location.href, route.id,
      labels, details, node.accept, node.multiple, node.getAttribute('form')]);
    let anchor = fileAnchors.get(node);
    if (!anchor || anchor.form !== form || anchor.proof !== proof) {
      anchor = { form, proof, key: crypto.randomUUID() };
      fileAnchors.set(node, anchor);
    }
    return { ref, node, action, anchor, rect, route, frames: item.frames };
  }

  function fileStatus({ node, frames }) {
    const secrets = map.redactionSecrets();
    if (!secrets) return null;
    const labels = (node.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean);
    for (const id of labels) {
      const status = pagePrivacy.ownerDocument(node).getElementById(id);
      if (!status?.matches('[role="status"],[aria-live="polite"],[aria-live="assertive"]') ||
          map.hiddenAncestry(status) || !map.viewportRect(status, frames, map.viewport())) continue;
      const text = status.innerText?.trim();
      if (text && text.length <= 160 && pagePrivacy.clean(text, secrets, 160) === text) return text;
    }
    return null;
  }

  async function approvedFile(operation, options, consume) {
    const ticket = options?.ticket;
    if (!EDITOR_NONCE.test(ticket)) return null;
    if (operation === 'retire') { retireFile(ticket); return { ticket }; }
    if (operation === 'probe') {
      if (transfer || !Number.isSafeInteger(options.expires) || !Number.isSafeInteger(options.size) ||
          options.size < 0 || options.size > 20 * 1024 * 1024 || !/^[0-9a-f]{64}$/.test(options.sha256)) return null;
      const reconciling = options.witness != null;
      let seen = inspectFile(options, options.snapshot, reconciling);
      if (!seen || !options.refs.includes(seen.ref)) return null;
      if (seen.route.id) {
        if (!await localFileRoute(seen.route, options) || transfer) return null;
        const current = inspectFile(options, options.snapshot, reconciling);
        if (!current || current.node !== seen.node || current.anchor !== seen.anchor ||
            current.route.child !== seen.route.child) return null;
        seen = current;
      }
      let file, before;
      if (reconciling) {
        const files = seen.node.files;
        file = files?.length === 1 ? files[0] : null;
        const evidence = assignedFiles.get(file);
        if (!evidence || evidence.ticket !== options.witness || evidence.anchor !== seen.anchor.key ||
            evidence.expires !== options.expires || file.name !== options.name || file.size !== options.size) return null;
        before = evidence.before;
      }
      // A witness opens a read-only ticket. Both chunk and commit refuse a ticket with a File.
      transfer = { ticket, options, node: seen.node, anchor: seen.anchor, rect: seen.rect, route: seen.route,
        file, before, offset: 0, bytes: null,
        timer: setTimeout(() => retireFile(ticket), 30_000) };
      return { ticket, type: 'file', origin: options.origin, frame: options.frame, field: options.field,
        ref: seen.ref, rect: seen.rect, action: seen.action, anchor: seen.anchor.key };
    }
    const active = transfer;
    if (!active || active.ticket !== ticket) return null;
    const plan = active.options;
    if (operation === 'chunk') {
      if (active.file || active.digest || Date.now() >= plan.expires || options.offset !== active.offset ||
          typeof options.bytes !== 'string' || options.bytes.length > 256 * 1024) return null;
      const chunk = atob(options.bytes);
      if (chunk.length + active.offset > plan.size || !chunk.length && plan.size !== 0) return null;
      active.bytes ??= new Uint8Array(plan.size);
      for (let i = 0; i < chunk.length; i++) active.bytes[active.offset++] = chunk.charCodeAt(i);
      if (active.offset === plan.size) {
        const digest = await crypto.subtle.digest('SHA-256', active.bytes);
        if (transfer !== active) return null;
        active.digest = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, '0')).join('');
        if (active.digest !== plan.sha256) { retireFile(ticket); return null; }
      }
      return { ticket, accepted: true };
    }
    if (operation === 'commit') {
      if (active.file || active.committing) return null;
      active.committing = true;
      if (plan.frame !== 'top') {
        const current = active.route.id ? await localFileRoute(active.route, plan) : await consume?.(ticket);
        if (current !== true || transfer !== active) return { ticket, assigned: false };
      }
      const found = inspectFile(plan, plan.snapshot);
      if (!found || found.node !== active.node || found.anchor !== active.anchor ||
          found.route.child !== active.route.child ||
          found.rect.some((value, i) => Math.abs(value - active.rect[i]) > 0.5) ||
          !active.bytes || active.digest !== plan.sha256) return { ticket, assigned: false };
      const node = found.node;
      const file = new File([active.bytes], plan.name, { type: plan.mimeType });
      active.bytes.fill(0);
      active.bytes = null;
      const contents = new DataTransfer();
      contents.items.add(file);
      if (contents.files.length !== 1 || Date.now() >= plan.expires) return { ticket, assigned: false };
      active.before = fileStatus(found);
      const route = fileEmbedding(found, plan);
      if (Date.now() >= plan.expires || route?.id !== active.route.id ||
          route.child !== active.route.child) return { ticket, assigned: false };
      active.file = file;
      assignedFiles.set(file, { ticket, anchor: active.anchor.key, before: active.before, expires: plan.expires });
      node.files = contents.files;
      // Once the setter has run, a lost or unprovable effect is uncertain, never a pre-effect refusal.
      node.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
      if (node.isConnected && node.type === 'file' && node.files?.[0] === file)
        node.dispatchEvent(new Event('change', { bubbles: true }));
      return { ticket, assigned: true };
    }
    if (operation !== 'verify' || !active.file || options.snapshot === plan.snapshot) return null;
    if (active.route.id && (!await localFileRoute(active.route, plan) || transfer !== active)) return null;
    const found = inspectFile(plan, options.snapshot, true);
    const files = found?.node.files;
    if (found?.node !== active.node || found.anchor !== active.anchor || files?.length !== 1 ||
        files[0] !== active.file || files[0].name !== plan.name || files[0].size !== plan.size) return null;
    const status = fileStatus(found);
    return { ticket, count: 1, name: files[0].name, size: files[0].size, rect: found.rect,
      acknowledgement: status !== active.before ? status : null };
  }

  function pointFrame(x, y) {
    return resolvePointTarget(x, y, map.viewport()).frameNode ?? null;
  }

  const focusedFrameNode = () => findFocused().frameNode ?? null;

  // The secure-fill build adds its own descriptor to the ordinary input bindings.
  function inputBindings() {
    return { handle, retire: clear, fenceEmbeddedInput, bindNativeEditor };
  }
  return { ...inputBindings(), approvedFile, retireFile, pointFrame, focusedFrameNode };
})();

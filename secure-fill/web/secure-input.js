// SPDX-License-Identifier: MPL-2.0

(() => {
  const map = lemmaPageMap;
  const originalRead = map.read;
  const originalValidate = map.validateRead;
  const originalHeldSecrets = map.heldRedactionSecrets;
  const originalSecrets = map.redactionSecrets;
  const originalMask = map.screenshotMask;
  const originalInput = lemmaPageInput.handle;
  const originalRetire = lemmaPageInput.retire;
  let sequence = 0x40000000;
  let active;
  let draining = false;

  map.read = options => {
    if (!lemmaFillFields.hasProof()) throw new Error('secure-field-redaction-unavailable');
    if (options?.secureFill === true) lemmaFillFields.enableDetection();
    const result = originalRead(options);
    if (options?.secureFill !== true) return result;
    for (const entry of result.elements) {
      if (entry.value !== pagePrivacy.MASK) continue;
      const item = map.currentTarget(entry.ref, result.id);
      const field = item && lemmaFillFields.find(item.node);
      if (field) entry.name = field.kind === 'code' ? 'One-time code' : 'Password field';
    }
    return result;
  };
  map.validateRead = snapshot => lemmaFillFields.hasProof() ? originalValidate(snapshot) : null;
  map.heldRedactionSecrets = snapshot => lemmaFillFields.hasProof() ? originalHeldSecrets(snapshot) : null;
  map.redactionSecrets = paint => lemmaFillFields.hasProof() ? originalSecrets(paint) : null;
  map.screenshotMask = (crop, snapshot) => lemmaFillFields.hasProof() ? originalMask(crop, snapshot) : null;

  function ancestors(node) {
    const chain = [];
    for (let item = node; item; item = map.parentOf(item)) chain.push(item);
    return chain;
  }

  function inspect(ref, snapshot, kind) {
    const item = map.currentTarget(ref, snapshot);
    const field = item && lemmaFillFields.find(item.node);
    if (!field || field.kind !== kind || item.snapshotId !== snapshot ||
        !item.frames.every(frame => frame.contentDocument?.location.origin === location.origin) ||
        pagePrivacy.ownerDocument(item.node).location.origin !== location.origin
    ) return null;
    const view = map.viewport();
    const owner = pagePrivacy.ownerDocument(item.node);
    const fields = [];
    for (const node of field.nodes) {
      const editing = active?.fields.find(field => field.node === node);
      if (node.matches(':disabled,[readonly],[aria-readonly="true"],[aria-disabled="true"],[inert]') ||
          node.value.length && !(editing?.count > 0 || active?.passwordDispatched)
      ) return null;
      const rect = map.viewportRect(node, item.frames, view);
      if (!rect || rect[2] - rect[0] < 2 || rect[3] - rect[1] < 2) return null;
      const form = node.form;
      const formDetails = form && pagePrivacy.formDetails(form);
      if (formDetails && new URL(formDetails.action).origin !== location.origin) return null;
      const chain = ancestors(node);
      if (chain.some(element => element.inert === true)) return null;
      fields.push({ node, rect, form, chain, previous: node.previousElementSibling, count: 0, mark: JSON.stringify([
        node.getAttributeNames().filter(name => name !== 'value').sort().map(name => [name, node.getAttribute(name)]),
        lemmaFillFields.words(node), field.label, formDetails, rect,
      ]) });
    }
    return { item, fields, owner, view };
  }

  function live(attempt) {
    const found = inspect(attempt.ref, attempt.snapshot, attempt.kind);
    return found && found.item.node === attempt.item.node && found.owner === attempt.owner &&
      found.item.frames.length === attempt.item.frames.length &&
      found.item.frames.every((frame, index) => frame === attempt.item.frames[index]) &&
      found.fields.length === attempt.fields.length &&
      found.fields.every((field, index) => {
        const expected = attempt.fields[index];
        return field.node === expected.node && field.form === expected.form && field.previous === expected.previous &&
          field.mark === expected.mark &&
          field.chain.length === expected.chain.length && field.chain.every((node, depth) => node === expected.chain[depth]);
      }) ? found : null;
  }

  function release(complete = false) {
    if (!active) return;
    const attempt = active;
    let completeCode = false;
    try {
      completeCode = complete && attempt.kind === 'code' && !attempt.revoked && attempt.pending?.received &&
        attempt.pending.released && attempt.fields.reduce((sum, field) => sum + field.count, 0) === attempt.expectedDigits &&
        lemmaFillFields.hasProof() && Boolean(live(attempt));
    } catch { /* Tear down the fence even when a final proof is unavailable. */ }
    active = null;
    clearTimeout(attempt.deadline);
    attempt.stopWatching?.();
    const retireFence = () => {
      attempt.disarm?.();
      attempt.restoreFrames?.();
      if (attempt.token && typeof browser !== 'undefined') {
        void browser.runtime.sendMessage({
          type: 'lemma-secure-keys-release', token: attempt.token, complete: completeCode === true,
        }).catch(() => {});
      }
      draining = false;
    };
    if (attempt.pending && !attempt.pending.released || attempt.passwordCommit && !attempt.passwordAccepted) {
      // An interrupted native key may already be queued in Gecko. Keep its route closed.
      draining = true;
      if (attempt.pending) attempt.pending.key = null;
      setTimeout(retireFence, 2_500);
    } else retireFence();
  }

  function focused(attempt, index) {
    const node = attempt.fields[index]?.node;
    return Boolean(node && node === node.getRootNode().activeElement &&
      attempt.item.frames.every(frame => frame === frame.getRootNode().activeElement));
  }

  function quarantine(attempt) {
    const route = new Map(attempt.item.frames.map(frame => [frame, frame.contentDocument]));
    const surfaces = 'iframe,frame,object,embed';
    const roots = new WeakSet();
    const covered = new Map();
    const events = new AbortController();
    const option = { subtree: true, childList: true, attributes: true, attributeFilter: ['inert', 'style', 'src', 'srcdoc', 'sandbox'] };
    const observer = new MutationObserver(records => {
      for (const record of records) {
        if (record.type === 'attributes' && record.target.matches(surfaces)) {
          if (['src', 'srcdoc', 'sandbox'].includes(record.attributeName) && route.delete(record.target)) attempt.revoked = true;
          cover(record.target);
        }
        for (const node of record.addedNodes) {
          if (node.nodeType === Node.ELEMENT_NODE && node.isConnected) scan(node);
        }
      }
    });
    function cover(node) {
      if (route.has(node)) {
        if (node.contentDocument === route.get(node)) return;
        route.delete(node);
        attempt.revoked = true;
      }
      if (!covered.has(node)) {
        covered.set(node, [node.inert, node.style.getPropertyValue('visibility'), node.style.getPropertyPriority('visibility')]);
      }
      if (!node.inert) node.inert = true;
      if (node.style.getPropertyValue('visibility') !== 'hidden' || node.style.getPropertyPriority('visibility') !== 'important') {
        node.style.setProperty('visibility', 'hidden', 'important');
      }
      if (node === node.getRootNode().activeElement) redirectFocus();
    }
    function redirectFocus() {
      attempt.revoked = true;
      // Park focus on the fenced editor solely to drain input. Its revoked fence denies the key.
      const field = attempt.fields[attempt.pending?.index];
      if (field?.node.isConnected) field.node.focus({ preventScroll: true });
    }
    function inspectNode(node) {
      if (node.matches(surfaces)) cover(node);
      const root = pagePrivacy.shadowTree(node);
      if (root && !roots.has(root)) scan(root);
    }
    function scan(root) {
      if (root.nodeType === Node.ELEMENT_NODE) inspectNode(root);
      else {
        roots.add(root);
        observer.observe(root, option);
      }
      for (const node of root.querySelectorAll('*')) inspectNode(node);
    }
    const restore = () => {
      observer.disconnect();
      events.abort();
      for (const [node, [inert, visibility, priority]] of covered) {
        node.inert = inert;
        node.style.setProperty('visibility', visibility, priority);
      }
    };
    try {
      scan(document);
      for (const [frame, doc] of route) {
        scan(doc);
        doc.defaultView.addEventListener('pagehide', event => {
          if (!event.isTrusted) return;
          route.delete(frame);
          attempt.revoked = true;
          cover(frame);
        }, { signal: events.signal });
      }
    } catch (error) {
      restore();
      throw error;
    }
    return restore;
  }

  function arm(attempt, count) {
    if (attempt.token || !document.lemmaSecureKeyBoundary || !live(attempt) ||
        !Number.isInteger(count) || count < 4 || count > 8 || attempt.fields.length !== 1 && attempt.fields.length !== count) return false;
    attempt.expectedDigits = count;
    attempt.token = `${attempt.snapshot}/secure/${attempt.ticket}`;
    attempt.restoreFrames = quarantine(attempt);
    // Release the local fence even if the native cleanup message cannot reach this document.
    attempt.deadline = setTimeout(() => { if (active === attempt) release(); }, 70_000);
    attempt.disarm = document.lemmaSecureKeyBoundary.arm((event, path, owner) => {
      if (active !== attempt || attempt.revoked) return false;
      const pending = attempt.pending;
      const field = pending && attempt.fields[pending.index];
      if (event.type === 'keyup' && pending?.key === event.key) pending.released = true;
      if (!field || owner !== attempt.owner || !path.includes(field.node) || !focused(attempt, pending.index) ||
          (event.type !== 'input' && !live(attempt))) return false;
      if (event.type === 'input') {
        const value = field.node.value;
        if (pending.received || event.data !== pending.key || value.length !== field.count + 1 ||
            value.at(-1) !== pending.key || !lemmaFillFields.matchesPrefix(value.slice(0, -1), field.count, pending.previous)
        ) return false;
        field.count++;
        pending.received = true;
        lemmaFillFields.finishWrite(field.node);
      }
      if (!pending.received && !lemmaFillFields.matchesPrefix(field.node.value, field.count, pending.previous)) return false;
      if (event.type === 'keydown' || event.type === 'keypress' || event.type === 'keyup') {
        if (!/^[0-9]$/.test(event.key)) return false;
        if (pending.key && event.key !== pending.key) return false;
        if (event.type === 'keydown') pending.key = event.key;
      }
      return event.type !== 'beforeinput' || event.data === pending.key;
    });
    const lockFrames = () => {
      if (typeof browser === 'undefined') return Promise.resolve(true);
      const frames = attempt.item.frames.map(frame => browser.runtime.getFrameId(frame));
      return browser.runtime.sendMessage({ type: 'lemma-secure-keys-arm', token: attempt.token, frames });
    };
    void lockFrames().then(async allowed => {
      if (!allowed) return;
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
      if (active === attempt) attempt.keysReady = true;
    }).catch(() => {});
    return true;
  }

  function watchPassword(attempt, notify) {
    const { node } = attempt.fields[0];
    const events = new AbortController();
    let frame;
    function invalidate() {
      if (attempt.passwordAccepted || attempt.revoked || focused(attempt, 0) && live(attempt)) return;
      attempt.revoked = true;
      notify?.({ event: 'editor-invalidated', ticket: attempt.ticket });
    }
    function tick() {
      invalidate();
      if (!attempt.revoked && !attempt.passwordAccepted) frame = requestAnimationFrame(tick);
    }
    const changes = new MutationObserver(invalidate);
    changes.observe(attempt.owner, { subtree: true, attributes: true, childList: true, characterData: true });
    for (let root = node.getRootNode(); root.host; root = root.host.getRootNode()) {
      changes.observe(root, { subtree: true, attributes: true, childList: true, characterData: true });
    }
    attempt.owner.addEventListener('focusout', () => queueMicrotask(invalidate), { capture: true, signal: events.signal });
    attempt.stopWatching = () => {
      events.abort();
      changes.disconnect();
      cancelAnimationFrame(frame);
    };
    tick();
  }

  function handle(operation, options, notify) {
    if (operation === 'input-secure-prepare') {
      release();
      if (draining || !lemmaFillFields.hasProof()) return null;
      lemmaFillFields.enableDetection();
      const proof = inspect(options.ref, options.snapshot, options.kind);
      if (!proof) return null;
      active = { ...proof, ref: options.ref, snapshot: options.snapshot, kind: options.kind, ticket: ++sequence };
      const field = proof.fields.find(field => field.node === proof.item.node);
      return { ticket: active.ticket, boxes: proof.fields.length, rect: field.rect };
    }
    const attempt = active;
    if (!attempt || attempt.ticket !== options.ticket) return null;
    if (operation === 'input-secure-clear') {
      release(options.complete === true);
      return true;
    }
    if (attempt.revoked || !live(attempt)) return null;
    if (operation === 'input-secure-current') return true;
    if (attempt.kind === 'code') {
      if (operation === 'input-secure-arm') return arm(attempt, options.count);
      if (operation === 'input-secure-keys-ready') return attempt.keysReady === true;
      if (!attempt.keysReady) return null;
      const field = attempt.fields[options.index];
      if (!field) return null;
      if (operation === 'input-secure-digit') {
        if (attempt.pending && !(attempt.pending.received && attempt.pending.released) ||
            field.count !== options.count || !lemmaFillFields.hasProof()) return null;
        field.node.focus({ preventScroll: true });
        if (!focused(attempt, options.index) || !live(attempt)) return null;
        if (!lemmaFillFields.hasProof() || field.node.value.length !== field.count) return null;
        const previous = lemmaFillFields.startWrite(field.node);
        attempt.pending = { index: options.index, previous, received: false, released: false };
        return true;
      }
      if (operation === 'input-secure-receipt') {
        return attempt.pending?.index === options.index && attempt.pending.received && attempt.pending.released &&
          lemmaFillFields.hasProof();
      }
    }
    if (attempt.kind === 'password') {
      const field = attempt.fields[0];
      if (operation === 'input-secure-password') {
        field.node.focus({ preventScroll: true });
        if (!focused(attempt, 0) || !live(attempt)) return null;
        return { rect: field.rect, view: attempt.view };
      }
      if (operation === 'input-secure-password-dispatch') {
        if (!focused(attempt, 0) || attempt.passwordDispatched) return false;
        attempt.passwordDispatched = true;
        watchPassword(attempt, notify);
        return true;
      }
      if (operation === 'input-secure-password-commit') {
        if (!document.lemmaSecureKeyBoundary || !attempt.passwordDispatched || attempt.passwordCommit ||
            !focused(attempt, 0) || field.node.value.length
        ) return false;
        attempt.passwordCommit = true;
        lemmaFillFields.startWrite(field.node);
        attempt.disarm = document.lemmaSecureKeyBoundary.arm((event, path, owner) => {
          if (owner !== attempt.owner || !path.includes(field.node) ||
              !['beforeinput', 'input'].includes(event.type)) return true;
          if (attempt.passwordAccepted) return false;
          const allowed = active === attempt && !attempt.revoked && focused(attempt, 0) && Boolean(live(attempt));
          if (event.type === 'input') {
            if (!allowed) field.node.value = '';
            else {
              lemmaFillFields.finishWrite(field.node);
              attempt.passwordAccepted = true;
            }
          }
          return allowed;
        });
        return true;
      }
      if (operation === 'input-secure-password-filled') return attempt.passwordAccepted === true && lemmaFillFields.hasProof();
    }
    return null;
  }

  lemmaPageInput.handle = (operation, options, notify) =>
    operation.startsWith('input-secure-') ? handle(operation, options, notify) : originalInput(operation, options, notify);
  lemmaPageInput.retire = () => {
    release();
    originalRetire();
  };
})();

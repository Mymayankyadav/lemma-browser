// SPDX-License-Identifier: MPL-2.0

(() => {
  const map = lemmaPageMap;
  const originalRead = map.read;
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
    if (location.href !== attempt.page || attempt.owner.location.href !== attempt.ownerPage) return null;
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

  function release() {
    if (!active) return;
    const attempt = active;
    active = null;
    attempt.stopWatching?.();
    if (attempt.passwordCommit && !attempt.passwordAccepted) {
      // A dataset already forwarded to Gecko may still be resolving.
      draining = true;
      setTimeout(() => {
        attempt.disarm?.();
        draining = false;
      }, 2_500);
    } else attempt.disarm?.();
  }

  function focused(attempt, index) {
    const node = attempt.fields[index]?.node;
    return Boolean(node && attempt.owner.hasFocus() && node === node.getRootNode().activeElement &&
      attempt.item.frames.every(frame => frame === frame.getRootNode().activeElement));
  }

  function nativeEditor() {
    return Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeEditor')?.value;
  }

  function route(attempt, node) {
    const elements = [...attempt.item.frames, node];
    return [elements, elements.map(pagePrivacy.ownerDocument)];
  }

  function proveDigit(attempt, options) {
    const { nonce, index } = options;
    if (attempt.proof || index !== attempt.written || index >= attempt.expectedDigits ||
        typeof nonce !== 'string' || !/^[0-9a-f-]{36}$/.test(nonce) || !lemmaFillFields.hasProof()) return null;
    const box = attempt.fields.length === 1 ? 0 : index;
    const field = attempt.fields[box];
    field.node.focus({ preventScroll: true });
    if (!focused(attempt, box) || !live(attempt) || field.node.value.length !== field.count) return null;
    if (field.node.selectionStart !== null) field.node.setSelectionRange(field.count, field.count);
    if (nativeEditor()?.(...route(attempt, field.node), nonce) !== nonce) return null;
    attempt.proof = { nonce, index, box, expires: performance.now() + 1_500 };
    return { ticket: attempt.ticket, nonce };
  }

  function commitDigit(attempt, options) {
    const proof = attempt.proof;
    attempt.proof = null;
    if (!proof || options.nonce !== proof.nonce || options.index !== proof.index ||
        !Number.isInteger(options.digit) || options.digit < 0 || options.digit > 9 || !lemmaFillFields.hasProof()) return false;
    const field = attempt.fields[proof.box];
    const node = field.node;
    const eligible = () => active === attempt && !attempt.revoked && performance.now() < proof.expires &&
      focused(attempt, proof.box) && Boolean(live(attempt)) && node.value.length === field.count &&
      (node.selectionStart === null || node.selectionStart === field.count && node.selectionEnd === field.count);
    if (!eligible()) return false;
    const previous = lemmaFillFields.startWrite(node, attempt.group);
    const digit = String(options.digit);
    const canEdit = () => eligible() && lemmaFillFields.matchesPrefix(node.value, field.count, previous);
    // Gecko checks the live route and invokes canEdit again at its system input boundary.
    const result = nativeEditor()?.(...route(attempt, node), proof.nonce, digit, canEdit);
    const value = node.value;
    if (result !== true || value.at(-1) !== digit ||
        !lemmaFillFields.matchesPrefix(value.slice(0, -1), field.count, previous)) return false;
    field.count++;
    attempt.written++;
    lemmaFillFields.finishWrite(node);
    return lemmaFillFields.hasProof();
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
      if (draining || typeof nativeEditor() !== 'function' || !lemmaFillFields.hasProof()) return null;
      lemmaFillFields.enableDetection();
      const proof = inspect(options.ref, options.snapshot, options.kind);
      if (!proof) return null;
      active = { ...proof, ref: options.ref, snapshot: options.snapshot, kind: options.kind, ticket: ++sequence,
        page: location.href, ownerPage: proof.owner.location.href,
        group: proof.fields.length > 1 ? proof.fields.map(field => field.node) : null, written: 0 };
      const field = proof.fields.find(field => field.node === proof.item.node);
      return { ticket: active.ticket, boxes: proof.fields.length, rect: field.rect };
    }
    const attempt = active;
    if (!attempt || attempt.ticket !== options.ticket) return null;
    if (operation === 'input-secure-clear') {
      release();
      return true;
    }
    if (attempt.revoked || !live(attempt)) return null;
    if (operation === 'input-secure-current') return true;
    if (attempt.kind === 'code') {
      if (operation === 'input-secure-start') {
        const count = options.count;
        if (attempt.expectedDigits || !Number.isInteger(count) || count < 4 || count > 8 ||
            attempt.fields.length !== 1 && attempt.fields.length !== count) return false;
        attempt.expectedDigits = count;
        return true;
      }
      if (!attempt.expectedDigits) return null;
      if (operation === 'input-secure-prove') return proveDigit(attempt, options);
      if (operation === 'input-secure-commit') return commitDigit(attempt, options);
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
        if (!document.lemmaSecureAutofill || !attempt.passwordDispatched || attempt.passwordCommit ||
            !focused(attempt, 0) || field.node.value.length
        ) return false;
        const nonce = crypto.randomUUID();
        if (nativeEditor()?.(...route(attempt, field.node), nonce) !== nonce) return false;
        attempt.passwordCommit = true;
        lemmaFillFields.startWrite(field.node);
        attempt.disarm = document.lemmaSecureAutofill.arm((event, path, owner) => {
          if (owner !== attempt.owner || !path.includes(field.node)) return true;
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

// SPDX-License-Identifier: MPL-2.0

(() => {
  const map = lemmaPageMap;
  const originalRead = map.read;
  const originalInput = lemmaPageInput.handle;
  const originalRetire = lemmaPageInput.retire;
  const FIRST_TICKET = 0x40000000;
  let sequence = FIRST_TICKET;
  let active;
  const writes = new Map();

  map.read = async options => {
    if (!lemmaFillFields.hasProof()) throw new Error('secure-field-redaction-unavailable');
    if (options?.secureFill === true) lemmaFillFields.enableDetection();
    const result = await originalRead(options);
    if (!lemmaFillFields.hasProof()) throw new Error('secure-field-redaction-unavailable');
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
    return { item, fields, owner };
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
  }

  function beginWrite(attempt) {
    let settled;
    writes.set(attempt.ticket, new Promise(resolve => { settled = resolve; }));
    return () => {
      writes.delete(attempt.ticket);
      settled(true);
    };
  }

  function focused(attempt, index) {
    const node = attempt.fields[index]?.node;
    return Boolean(node && attempt.owner.hasFocus() && node === node.getRootNode().activeElement &&
      attempt.item.frames.every(frame => frame === frame.getRootNode().activeElement));
  }

  function nativeEditor() {
    return Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeEditor')?.value;
  }

  function nativeAutofill() {
    return Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeAutofill')?.value;
  }

  function nativeCodeReceipt() {
    return Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeCodeReceipt')?.value;
  }

  function route(attempt, node) {
    const elements = [...attempt.item.frames, node];
    return [elements, elements.map(pagePrivacy.ownerDocument)];
  }

  function proofTime() {
    return { elapsed: performance.now(), wall: Date.now() };
  }

  // Kotlin measures the remaining authorization after receipt of the earlier proof.
  // Measuring from proof issuance covers a late delivery to Gecko as well.
  function withinBudget(proof, remaining) {
    const budget = Math.min(remaining, 1_500);
    return proof && Number.isSafeInteger(remaining) && budget > 0 &&
      performance.now() - proof.elapsed < budget && Date.now() - proof.wall < budget;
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
    attempt.proof = { nonce, index, box, time: proofTime() };
    return { ticket: attempt.ticket, nonce };
  }

  function commitDigit(attempt, options) {
    const proof = attempt.proof;
    attempt.proof = null;
    if (!proof || options.nonce !== proof.nonce || options.index !== proof.index ||
        !Number.isInteger(options.digit) || options.digit < 0 || options.digit > 9 || !lemmaFillFields.hasProof()) return false;
    const field = attempt.fields[proof.box];
    const node = field.node;
    const eligible = () => active === attempt && !attempt.revoked && withinBudget(proof.time, options.budgetMillis) &&
      focused(attempt, proof.box) && Boolean(live(attempt)) && node.value.length === field.count &&
      (node.selectionStart === null || node.selectionStart === field.count && node.selectionEnd === field.count);
    if (!eligible()) return false;
    const previous = lemmaFillFields.startWrite(node, attempt.group);
    const digit = String(options.digit);
    const canEdit = () => eligible() && lemmaFillFields.matchesPrefix(node.value, field.count, previous);
    // Gecko checks the live route and invokes canEdit again at its system input boundary.
    const finish = beginWrite(attempt);
    try {
      const binding = route(attempt, node);
      return nativeCodeReceipt()?.(...binding, digit,
        () => nativeEditor()?.(...binding, proof.nonce, digit, canEdit),
        () => {
          const value = node.value;
          if (value.at(-1) !== digit || !lemmaFillFields.matchesPrefix(value.slice(0, -1), field.count, previous)) return false;
          field.count++;
          attempt.written++;
          lemmaFillFields.finishWrite(node);
          return true;
        }) === true;
    } finally {
      finish();
    }
  }

  function watchPassword(attempt, notify) {
    const { node } = attempt.fields[0];
    const events = new AbortController();
    let frame;
    attempt.revokePassword = () => {
      if (attempt.revoked) return;
      attempt.revoked = true;
      notify?.({ event: 'editor-invalidated', ticket: attempt.ticket });
    };
    function invalidate() {
      if (!attempt.passwordAccepted && !attempt.revoked && !(focused(attempt, 0) && live(attempt))) attempt.revokePassword();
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

  function commitPassword(attempt, field, budgetMillis) {
    const proof = attempt.passwordProof;
    attempt.passwordProof = null;
    const eligible = () => active === attempt && !attempt.revoked && withinBudget(proof, budgetMillis) &&
      focused(attempt, 0) && Boolean(live(attempt));
    if (attempt.passwordCommit || !eligible() || field.node.value.length) return false;

    const binding = route(attempt, field.node);
    let finish;
    const identity = nativeAutofill()?.(...binding, () => {
      if (!attempt.passwordCommit || !eligible() || field.node.value.length || !lemmaFillFields.hasProof()) return false;
      lemmaFillFields.startWrite(field.node);
      finish = beginWrite(attempt);
      return true;
    }, () => {
      lemmaFillFields.finishWrite(field.node);
      attempt.passwordAccepted = true;
    }, () => {
      finish?.();
      if (active === attempt && !attempt.passwordAccepted) attempt.revokePassword();
    });
    if (!identity || identity !== attempt.passwordIdentity) return false;
    attempt.passwordCommit = true;
    return true;
  }

  function handle(operation, options, notify) {
    if (operation === 'input-secure-prepare') {
      release();
      if (typeof nativeEditor() !== 'function' || !lemmaFillFields.hasProof()) return null;
      const renderer = Object.getOwnPropertyDescriptor(globalThis, 'lemmaNativeRenderer')?.value?.();
      if (typeof renderer !== 'string' || !/^[0-9a-f-]{36}$/.test(renderer)) return null;
      lemmaFillFields.enableDetection();
      const proof = inspect(options.ref, options.snapshot, options.kind);
      if (!proof) return null;
      active = { ...proof, ref: options.ref, snapshot: options.snapshot, kind: options.kind, ticket: ++sequence,
        page: location.href, ownerPage: proof.owner.location.href,
        group: proof.fields.length > 1 ? proof.fields.map(field => field.node) : null, written: 0 };
      const field = proof.fields.find(field => field.node === proof.item.node);
      return { ticket: active.ticket, boxes: proof.fields.length, rect: field.rect, renderer };
    }
    if (operation === 'input-secure-clear') {
      const ticket = options.ticket;
      if (!Number.isSafeInteger(ticket) || ticket <= FIRST_TICKET || ticket > sequence) return null;
      if (active?.ticket === ticket) release();
      return writes.get(ticket) ?? true;
    }
    const attempt = active;
    if (!attempt || attempt.ticket !== options.ticket) return null;
    if (operation === 'input-secure-password-filled' && attempt.kind === 'password') {
      // A completed trusted replacement is a receipt even if the page consumed
      // or removed the field. Export still requires the separate live proof.
      return attempt.passwordAccepted === true && !writes.has(attempt.ticket);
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
        attempt.passwordIdentity = nativeAutofill()?.(...route(attempt, field.node));
        return attempt.passwordIdentity ?? null;
      }
      if (operation === 'input-secure-password-dispatch') {
        if (!attempt.passwordIdentity || !focused(attempt, 0) || attempt.passwordDispatched) return false;
        attempt.passwordDispatched = true;
        watchPassword(attempt, notify);
        return true;
      }
      if (operation === 'input-secure-password-prove') {
        if (!attempt.passwordDispatched || attempt.passwordProof || attempt.passwordCommit ||
            !focused(attempt, 0) || field.node.value.length) return false;
        const nonce = crypto.randomUUID();
        if (nativeEditor()?.(...route(attempt, field.node), nonce) !== nonce) return false;
        attempt.passwordProof = proofTime();
        return true;
      }
      if (operation === 'input-secure-password-commit') return commitPassword(attempt, field, options.budgetMillis);
    }
    return null;
  }

  lemmaPageInput.handle = (operation, options, notify) =>
    operation.startsWith('input-secure-') ? handle(operation, options, notify) : originalInput(operation, options, notify);
  lemmaPageInput.retire = notify => {
    release();
    originalRetire();
    if (!notify) return null;
    // A synchronous clear can retire the last ticket just before pagehide.
    // Acknowledge that ticket as well as any edit still inside native dispatch.
    if (sequence > FIRST_TICKET && !writes.has(sequence)) notify(sequence);
    const pending = [...writes].map(([ticket, write]) => write.then(() => notify(ticket)));
    return pending.length ? Promise.all(pending) : null;
  };
})();

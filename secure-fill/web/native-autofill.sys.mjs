// SPDX-License-Identifier: MPL-2.0

const CAPTURE = { capture: true, passive: false };
const AFTER_PAGE = { mozSystemGroup: true };
const PRE_EDIT = ['beforeinput', 'textInput', 'compositionstart', 'compositionupdate', 'compositionend',
  'select', 'selectionchange', 'change'];
const RETIRED = Object.freeze({ get: () => null });

function capturesCodePreEdit(node, root) {
  // beforeinput crosses shadow boundaries; Gecko's legacy textInput takes
  // the non-composed route. Prove that chrome capture sees both routes.
  return [true, false].every(composed => {
    const probe = new node.ownerGlobal.Event('lemma-code-route', { bubbles: true, composed });
    let seen = false;
    const witness = event => { if (event === probe && event.originalTarget === node) seen = true; };
    root.addEventListener(probe.type, witness, CAPTURE, true);
    try { node.dispatchEvent(probe); }
    finally { root.removeEventListener(probe.type, witness, CAPTURE); }
    return seen;
  });
}

function fenceEdit(target, wrote, settled) {
  const win = target.ownerGlobal;
  const root = win?.windowRoot;
  if (!root) return null;
  const probe = new win.Event('lemma-autofill-route', { bubbles: true, composed: true });
  let captured = false;
  let completed = false;
  const witness = event => {
    if (event === probe && event.originalTarget === target) captured = true;
  };
  const tail = event => {
    if (event === probe && event.originalTarget === target) completed = true;
  };
  try {
    root.addEventListener(probe.type, witness, CAPTURE, true);
    root.addEventListener(probe.type, tail, AFTER_PAGE, true);
    target.dispatchEvent(probe);
  } finally {
    root.removeEventListener(probe.type, witness, CAPTURE);
    root.removeEventListener(probe.type, tail, AFTER_PAGE);
  }
  if (!captured || !completed) return null;

  // The chrome root sees the default event group before page listeners. Gecko
  // does not let those listeners cancel setUserInput, so keep them outside the
  // interval between the final authorization and the synchronous native write.
  let observed = false;
  let dispatching;
  let deferred = false;
  const suppress = event => {
    if (!observed && event.isTrusted) event.stopImmediatePropagation();
  };
  const observe = event => {
    if (observed || !event.isTrusted) return;
    if (event.originalTarget !== target || event.inputType !== 'insertReplacementText' || event.isComposing) {
      suppress(event);
      return;
    }
    observed = true;
    dispatching = event;
    // Capture the equality proof before the page can replace or echo the value.
    try { wrote(); } catch { /* Keep the field private if proof collection failed. */ }
  };
  const afterPage = event => {
    if (event !== dispatching) return;
    dispatching = null;
    if (deferred) settleAfterEdit();
  };
  const clear = () => {
    for (const type of PRE_EDIT) root.removeEventListener(type, suppress, CAPTURE);
    root.removeEventListener('input', observe, CAPTURE);
    root.removeEventListener('input', afterPage, AFTER_PAGE);
  };
  const settleAfterEdit = () => {
    // The pinned Add callback resolves the entry and calls setUserInput in one
    // synchronous turn. This also retires an edit that throws or emits no input.
    void Promise.resolve().then(() => {
      // A modal page input listener can let Gecko process a nested checkpoint.
      // Its system-group tail witnesses return from that listener.
      if (dispatching) deferred = true;
      else {
        try { clear(); } finally { settled(); }
      }
    }).catch(() => { /* The destination context may have been destroyed. */ });
  };
  try {
    for (const type of PRE_EDIT) root.addEventListener(type, suppress, CAPTURE);
    // Observe the original target even behind a closed shadow root. Only the
    // system-group tail runs after page input listeners, including modal ones.
    root.addEventListener('input', observe, CAPTURE);
    root.addEventListener('input', afterPage, AFTER_PAGE);
  } catch (error) {
    clear();
    throw error;
  }
  return { clear, settleAfterEdit };
}

function reserveAutofillTarget(actor, node, authorize, wrote, settled) {
  if (node.type !== 'password' || node.value.length || node.disabled || !node.parentElement) return null;
  const { FormLikeFactory } = ChromeUtils.importESModule('resource://gre/modules/FormLikeFactory.sys.mjs');
  const form = node.form ? FormLikeFactory.createFromForm(node.form) : FormLikeFactory.createFromField(node);
  if (!form.elements.includes(node)) return null;
  const previousInfos = actor._autofillInfos;
  const previous = previousInfos?.get(node);
  if (typeof previous?.uuid === 'string') actor._autofillElements?.set(previous.uuid, RETIRED);
  previousInfos?.delete(node);

  // Every manager request gets its own Add callback and Android virtual ID,
  // even when an earlier request ended before any dataset reached Gecko.
  // The pinned actor assigns the UUID and posts Add before its first await.
  void actor.addElement(form).catch(() => {});
  const infos = actor._autofillInfos;
  const entries = actor._autofillElements;
  const uuid = infos?.get(node)?.uuid;
  const original = entries?.get(uuid);
  if (typeof uuid !== 'string' || uuid === previous?.uuid || original?.get() !== node) {
    if (typeof uuid === 'string') entries?.set(uuid, RETIRED);
    if (!uuid && previous && infos === previousInfos) infos.set(node, previous);
    return null;
  }

  // Gecko resolves the guard immediately before applying the dataset. Until
  // the renderer receives a live commit proof this reservation cannot write.
  let deliver = () => {
    let fence;
    let admitted = false;
    try {
      if (actor._autofillElements !== entries || entries.get(uuid) !== guard ||
          actor._autofillInfos?.get(node)?.uuid !== uuid || original.get() !== node ||
          node.type !== 'password' || node.disabled || !node.parentElement) return null;
      fence = fenceEdit(node, wrote, settled);
      if (!fence) return null;
      // Gecko can synchronously commit an active IME composition before the
      // replacement. Require an editor with no pending composition instead.
      const editor = node.editor;
      if (editor !== null && editor?.composing !== false) return null;
      if (authorize() !== true) return null;
      fence.settleAfterEdit();
      admitted = true;
      return node;
    } catch {
      return null;
    } finally {
      if (!admitted) {
        try {
          fence?.clear();
          settled();
        } catch { /* The destination context may have been destroyed. */ }
      }
    }
  };
  const guard = { get() {
    const run = deliver;
    deliver = null;
    return run?.() ?? null;
  } };
  entries.set(uuid, guard);
  return { uuid, retire() {
    deliver = null;
    if (entries.get(uuid) === guard) entries.set(uuid, RETIRED);
  } };
}

export function installSecureAutofill(sandbox, document) {
  Cu.exportFunction((route, documents, digit, edit, written) => {
    if (typeof digit !== 'string' || !/^[0-9]$/.test(digit) || typeof edit !== 'function' ||
        typeof written !== 'function') return false;
    const nodes = Array.from(route, node => Cu.unwaiveXrays(node));
    const owners = Array.from(documents, owner => Cu.unwaiveXrays(owner));
    const node = nodes.at(-1);
    if (!node || nodes.length !== owners.length || owners[0] !== document ||
        !nodes.every((element, index) => element.ownerDocument === owners[index] &&
          element.getRootNode({ composed: true }) === owners[index] &&
          owners[index].defaultView?.document === owners[index] &&
          (index === nodes.length - 1 || element.contentDocument === owners[index + 1]))) return false;
    const root = node.ownerGlobal?.windowRoot;
    if (!root || !capturesCodePreEdit(node, root)) return false;
    let delivered = false;
    const suppress = event => {
      if (!delivered && event.isTrusted) event.stopImmediatePropagation();
    };
    const receipt = event => {
      if (delivered || !event.isTrusted || event.originalTarget !== node || event.inputType !== 'insertText' ||
          event.data !== digit || event.isComposing) return;
      // Preserve proof of the native edit before page listeners consume or clear it.
      try { delivered = written() === true; } catch { /* Keep publication closed. */ }
    };
    // The privileged system group still checks and can reject the edit.
    // Keep its proposed digit out of the page's default event group.
    try {
      for (const type of PRE_EDIT) root.addEventListener(type, suppress, CAPTURE);
      root.addEventListener('input', receipt, CAPTURE);
      return edit() === true && delivered;
    } finally {
      for (const type of PRE_EDIT) root.removeEventListener(type, suppress, CAPTURE);
      root.removeEventListener('input', receipt, CAPTURE);
    }
  }, sandbox, { defineAs: 'lemmaNativeCodeReceipt' });

  let pagehide;
  Cu.exportFunction(retire => {
    if (pagehide) return true;
    const window = document.defaultView;
    const root = window?.windowRoot;
    if (!root || window.document !== document) return false;
    const retireDocument = event => {
      // Gecko dispatches from the Window with the hiding Document as target.
      if (!event.isTrusted || event.originalTarget !== document) return;
      root.removeEventListener('pagehide', retireDocument, AFTER_PAGE);
      pagehide = null;
      try { retire(); } catch { /* The destination context may have been destroyed. */ }
    };
    // Content can stop the default event group, including a Window listener.
    root.addEventListener('pagehide', retireDocument, AFTER_PAGE);
    pagehide = retireDocument;
    return true;
  }, sandbox, { defineAs: 'lemmaNativePageRetirement' });

  let reservation;
  Cu.exportFunction(identity => {
    if (!reservation || reservation.uuid !== identity) return;
    reservation.retire();
    reservation = null;
  }, sandbox, { defineAs: 'lemmaRetireNativeAutofill' });

  Cu.exportFunction((route, documents, authorize, wrote, settled) => {
    try {
      if (typeof authorize !== 'function' || typeof wrote !== 'function' || typeof settled !== 'function') return null;
      const nodes = Array.from(route, node => Cu.unwaiveXrays(node));
      const owners = Array.from(documents, owner => Cu.unwaiveXrays(owner));
      const node = nodes.at(-1);
      const owner = owners.at(-1);
      const ownsRoute = () => node && owner && nodes.length === owners.length && owners[0] === document &&
        nodes.every((element, index) => {
          const doc = owners[index];
          return element.ownerDocument === doc && element.getRootNode({ composed: true }) === doc &&
            doc.defaultView?.document === doc && (index === nodes.length - 1 || element.contentDocument === owners[index + 1]);
        });
      if (!ownsRoute()) return null;
      const actor = owner.defaultView.windowGlobalChild.getActor('GeckoViewAutoFill');
      const check = () => {
        try { return ownsRoute() && authorize() === true; } catch { return false; }
      };
      reservation?.retire();
      reservation = reserveAutofillTarget(actor, node, check, wrote, settled);
      if (!reservation) return null;
      actor.onFocus(node);
      if (ownsRoute()) return reservation.uuid;
    } catch {
      // Unavailable actors and documents cannot authorize a request.
    }
    reservation?.retire();
    reservation = null;
    return null;
  }, sandbox, { defineAs: 'lemmaNativeAutofill' });
}

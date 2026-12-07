// SPDX-License-Identifier: MPL-2.0

const fencedEntries = new WeakSet();
const CAPTURE = { capture: true, passive: false };
const AFTER_PAGE = { mozSystemGroup: true };
const PRE_EDIT = ['beforeinput', 'textInput', 'compositionend'];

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
  root.addEventListener(probe.type, witness, CAPTURE, true);
  root.addEventListener(probe.type, tail, AFTER_PAGE, true);
  try {
    target.dispatchEvent(probe);
  } finally {
    root.removeEventListener(probe.type, witness, CAPTURE);
    root.removeEventListener(probe.type, tail, AFTER_PAGE);
  }
  if (!captured || !completed) return null;

  // The chrome root sees the default event group before page listeners. Gecko
  // does not let those listeners cancel setUserInput, so keep them outside the
  // interval between the final authorization and the synchronous native write.
  const suppress = event => {
    if (event.isTrusted && event.originalTarget === target) event.stopImmediatePropagation();
  };
  let delivery;
  const observe = event => {
    if (delivery || !event.isTrusted || event.originalTarget !== target) return;
    delivery = event;
    wrote();
  };
  const afterPage = event => {
    if (event !== delivery) return;
    clear();
    settled();
  };
  const clear = () => {
    for (const type of PRE_EDIT) root.removeEventListener(type, suppress, CAPTURE);
    root.removeEventListener('input', observe, CAPTURE);
    root.removeEventListener('input', afterPage, AFTER_PAGE);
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
  return clear;
}

// Gecko resolves this weak reference immediately before applying the Android dataset.
// Deny a second or stale callback for the same identity without inspecting its value.
function guardAutofillTarget(actor, node, authorize, wrote, settled) {
  const uuid = actor?._autofillInfos?.get(node)?.uuid;
  const entries = actor?._autofillElements;
  const original = entries?.get(uuid);
  if (typeof uuid !== 'string' || !original || fencedEntries.has(original) || original.get() !== node) return null;
  if (authorize === undefined) return uuid;
  let check = authorize;
  const guard = {
    get() {
      const allow = check;
      check = null;
      if (!allow || actor._autofillElements !== entries || entries.get(uuid) !== guard) return null;
      if (original.get() !== node) return null;
      const unfence = fenceEdit(node, wrote, settled);
      if (!unfence) return null;
      if (allow() === true) return node;
      unfence();
      return null;
    },
  };
  fencedEntries.add(guard);
  entries.set(uuid, guard);
  return uuid;
}

export function installSecureAutofill(sandbox, document) {
  Cu.exportFunction((route, documents, authorize, wrote, settled) => {
    try {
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
      const check = authorize === undefined ? undefined : () => {
        try { return ownsRoute() && authorize() === true; } catch { return false; }
      };
      return guardAutofillTarget(actor, node, check, wrote, settled);
    } catch {
      return null;
    }
  }, sandbox, { defineAs: 'lemmaNativeAutofill' });
}

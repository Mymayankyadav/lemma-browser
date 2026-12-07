// SPDX-License-Identifier: MPL-2.0

const fencedEntries = new WeakSet();

// Gecko resolves this weak reference immediately before applying the Android dataset.
// Deny a second or stale callback for the same identity without inspecting its value.
function guardAutofillTarget(actor, node, authorize) {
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
      return original.get() === node && allow() === true ? node : null;
    },
  };
  fencedEntries.add(guard);
  entries.set(uuid, guard);
  return uuid;
}

export function installSecureAutofill(sandbox, document) {
  Cu.exportFunction((route, documents, authorize) => {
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
      return guardAutofillTarget(actor, node, check);
    } catch {
      return null;
    }
  }, sandbox, { defineAs: 'lemmaNativeAutofill' });
}

// SPDX-License-Identifier: MPL-2.0

// Document-local mutation witness for B48 settlement. The native caller must
// pair this with the trusted request listener; DOM quiet alone is not settle.
const lemmaPageSettle = (() => {
  let revision = 0;
  let available = false;
  let observed = new Set();
  let rootDocument = null;
  const observer = new MutationObserver(records => {
    if (records.length) revision++;
    refresh();
  });

  function refresh() {
    try {
      if (!pagePrivacy.canInspectShadows() || document !== rootDocument) {
        available = false;
        return;
      }
      const roots = new Set();
      const pending = [document];
      let visited = 0;
      while (pending.length) {
        const root = pending.pop();
        if (roots.has(root)) continue;
        roots.add(root);
        for (const node of root.querySelectorAll('*')) {
          if (++visited > 20_000) {
            available = false;
            return;
          }
          const shadow = pagePrivacy.shadowTree(node);
          if (shadow) pending.push(shadow);
          if (node.matches('iframe,frame')) {
            const child = node.contentDocument;
            // An opaque frame can mutate without the top document noticing.
            // Part E must supply its own authenticated witness.
            if (!child) {
              available = false;
              return;
            }
            pending.push(child);
          }
        }
      }
      if (roots.size !== observed.size || [...roots].some(root => !observed.has(root))) {
        // Shadow attachment and frame document replacement do not necessarily
        // produce mutations in their parent. A changed root set resets quiet.
        revision++;
        if (observer.takeRecords().length) revision++;
        observer.disconnect();
        observed = new Set();
        for (const root of roots) {
          observer.observe(root, { subtree: true, childList: true, characterData: true, attributes: true });
          observed.add(root);
        }
      }
      available = true;
    } catch {
      available = false;
    }
  }

  function start() {
    stop();
    rootDocument = document;
    refresh();
    return sample();
  }

  function sample() {
    if (observer.takeRecords().length) revision++;
    refresh();
    return available ? { mutationRevision: revision } : null;
  }

  function stop() {
    observer.disconnect();
    observed.clear();
    rootDocument = null;
    revision++;
    available = false;
  }

  return { start, sample, stop };
})();

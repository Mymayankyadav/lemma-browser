// SPDX-License-Identifier: MPL-2.0

// Document-local mutation witness for B48 settlement. The native caller must
// pair this with the trusted request listener; DOM quiet alone is not settle.
const lemmaPageSettle = (() => {
  let revision = 0;
  let available = false;
  let observed = new Set();
  let rootDocument = null;
  let viewport = null;
  // Cross-origin frames this document cannot observe. Their quiet is witnessed by their own scripts
  // (reported through the background); with no such witness, quiet is unproved.
  let opaqueFrames = [];
  let allowOpaque = false;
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
      const opaque = [];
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
            // An opaque frame can mutate without this document noticing. Its own script supplies the witness.
            if (!child) {
              if (!allowOpaque) {
                available = false;
                return;
              }
              opaque.push(node);
              continue;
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
      opaqueFrames = opaque;
      available = true;
    } catch {
      available = false;
    }
  }

  function start(options = {}) {
    stop();
    rootDocument = document;
    allowOpaque = options.allowOpaque === true;
    refresh();
    return sample();
  }

  function sample() {
    if (observer.takeRecords().length) revision++;
    refresh();
    // Focusing an editor can zoom or pan the visual viewport with no DOM mutation.
    // Give the next gesture the same quiet window for the geometry it must prove.
    const view = window.visualViewport;
    if (available && view) {
      const current = [view.pageLeft, view.pageTop, view.offsetLeft, view.offsetTop, view.width, view.height, view.scale];
      if (viewport && current.some((value, index) => value !== viewport[index])) revision++;
      viewport = current;
    }
    return available ? { mutationRevision: revision, opaqueFrames: opaqueFrames.slice() } : null;
  }

  function stop() {
    observer.disconnect();
    observed.clear();
    rootDocument = null;
    viewport = null;
    revision++;
    available = false;
    opaqueFrames = [];
  }

  return { start, sample, stop };
})();

// SPDX-License-Identifier: MPL-2.0

// B48E: pure staging of one frame's already-screened map. This module does not
// install a listener, send page data, authorize input or change the live map.
// The caller must authenticate the frame/embedding relationship and revalidate
// BOTH documents' redaction proofs before publishing anything from this result.
(function (root) {
  'use strict';

  const REF = /^e[1-9][0-9]{0,10}$/;
  const MAX_WAIT_MS = 300;

  function webOrigin(value) {
    try {
      const url = new URL(value);
      return (url.protocol === 'https:' || url.protocol === 'http:') &&
        url.origin === value ? value : null;
    } catch { return null; }
  }

  function validRect(rect) {
    return Array.isArray(rect) && rect.length === 4 && rect.every(Number.isFinite) &&
      rect[0] < rect[2] && rect[1] < rect[3];
  }

  // Coordinates must be in CSS pixels in the child viewport. The caller must
  // prove the content box (not the border box) and untransformed projection.
  // A wholly clipped target has no dispatchable rectangle.
  function offsetRect(rect, contentBox) {
    if (!validRect(rect) || !validRect(contentBox)) return null;
    const [left, top, right, bottom] = contentBox;
    const projected = [
      Math.max(left, left + rect[0]), Math.max(top, top + rect[1]),
      Math.min(right, left + rect[2]), Math.min(bottom, top + rect[3]),
    ];
    return validRect(projected) ? projected : null;
  }

  // No unverified origin is published. 'origin' here is an independently
  // privacy-screened origin, not iframe.src or a message supplied by the page.
  function unreadable(origin) {
    const label = (webOrigin(origin) || 'Frame') + ' (not readable)';
    return { kind: 'frame', label, role: 'frame', name: label };
  }

  function withinDeadline(read, timeout = MAX_WAIT_MS) {
    if (!Number.isFinite(timeout) || timeout < 0 || timeout > MAX_WAIT_MS) {
      return Promise.resolve(null);
    }
    let timer;
    return Promise.race([
      new Promise(resolve => { timer = setTimeout(() => resolve(null), timeout); }),
      Promise.resolve().then(read).catch(() => null),
    ]).finally(() => clearTimeout(timer));
  }

  // Allocate from the TOP map's counter. Reserve existing refs (including
  // option refs); never trust the child's numbering as a top-level reference.
  // Failure is atomic: no entries or bindings are returned on partial failure.
  function stageFrame({ origin, frameId, documentId, snapshot, contentBox, elements, allocate, reserved, unreadableChildren = false }) {
    if (!webOrigin(origin) || !Number.isSafeInteger(frameId) || frameId <= 0 ||
        typeof documentId !== 'string' || !documentId ||
        typeof snapshot !== 'string' || !snapshot || !validRect(contentBox) ||
        !Array.isArray(elements) || elements.length > 150 ||
        typeof allocate !== 'function' || !(reserved instanceof Set)) return null;
    const entries = [], bindings = new Map(), childRefs = new Set(), topRefs = new Set(reserved);

    function bind(localRef) {
      if (!REF.test(localRef) || typeof localRef !== 'string' || childRefs.has(localRef)) throw new Error('child-ref');
      const ref = allocate();
      if (typeof ref !== 'string' || !REF.test(ref) || topRefs.has(ref)) throw new Error('top-ref');
      childRefs.add(localRef);
      topRefs.add(ref);
      bindings.set(ref, { frameId, documentId, origin, snapshot, localRef });
      return ref;
    }

    try {
      for (const entry of elements) {
        // Nested embedding requires its own independent origin and clipping
        // proof; do not flatten a nested frame under the outer frame's origin.
        if (!entry || typeof entry !== 'object' || Array.isArray(entry) || entry.frame != null) return null;
        if (entry.role === 'frame' || entry.kind === 'frame') {
          if (!unreadableChildren || entry.unreadable !== true) return null;
          const ref = bind(entry.ref);
          bindings.delete(ref);
          const rect = offsetRect(entry.rect, contentBox);
          entries.push({ ...unreadable(), ref, unreadable: true, ...(rect ? { rect } : {}) });
          continue;
        }
        const ref = bind(entry.ref);
        const projected = { ...entry, ref, frame: origin };
        delete projected.rect;
        if (entry.rect != null) {
          const rect = offsetRect(entry.rect, contentBox);
          if (rect) projected.rect = rect;
        }
        if (entry.options != null) {
          if (!Array.isArray(entry.options) || entry.options.length > 50) return null;
          projected.options = entry.options.map(option => ({ ...option, ref: bind(option.ref) }));
        }
        entries.push(projected);
      }
    } catch { return null; }
    return { entries, bindings };
  }

  const api = Object.freeze({ offsetRect, unreadable, withinDeadline, stageFrame });
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.lemmaFrameMaps = api;
})(globalThis);

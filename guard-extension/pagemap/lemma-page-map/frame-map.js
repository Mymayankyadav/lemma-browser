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

  function intersect(a, b) {
    if (!validRect(a) || !validRect(b)) return null;
    const rect = [Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3])];
    return validRect(rect) ? rect : null;
  }

  function translate(rect, parentBox) {
    if (!validRect(rect) || !validRect(parentBox)) return null;
    return rect.map((edge, index) => edge + parentBox[index % 2]);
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
  function stageFrame({ origin, frameId, documentId, snapshot, contentBox, elements, allocate, reserved, unreadableChildren = false,
    childPlaceholders = null }) {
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
          childPlaceholders?.set(ref, entry.ref);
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

  function stageTree(report, contentBox, clip, allocate, path = []) {
    if (!report || path.some(parent => parent.frameId === report.frameId) || path.length >= 4) return null;
    const placeholders = new Map();
    const staged = stageFrame({ ...report, contentBox, allocate, reserved: new Set(), unreadableChildren: true,
      childPlaceholders: placeholders });
    if (!staged) return null;
    const entries = [], bindings = new Map();
    for (const entry of staged.entries) {
      if (entry.rect) {
        const visible = intersect(entry.rect, clip);
        if (!visible && path.length) continue;
        if (visible) entry.rect = visible;
      }
      const localRef = placeholders.get(entry.ref);
      if (!localRef) {
        entries.push(entry);
        for (const ref of [entry.ref, ...(entry.options ?? []).map(option => option.ref)]) {
          bindings.set(ref, { ...staged.bindings.get(ref), path, box: contentBox, clip });
        }
        continue;
      }
      const matches = report.children?.filter(child => child.ref === localRef);
      const child = matches?.length === 1 ? matches[0] : null;
      const box = translate(child?.box, contentBox);
      const childClip = intersect(intersect(translate(child?.clip, contentBox), contentBox), clip);
      const link = { frameId: report.frameId, origin: report.origin, documentId: report.documentId,
        box: contentBox, childFrameId: child?.frameId, childRef: localRef, childBox: child?.box };
      const nested = box && childClip ? stageTree(child, box, childClip, allocate, [...path, link]) : null;
      if (!nested) {
        entries.push({ ...entry, ...unreadable(child?.origin) });
        continue;
      }
      entries.push({ ...entry, name: child.origin, label: child.origin, unreadable: false }, ...nested.entries);
      for (const [ref, route] of nested.bindings) bindings.set(ref, route);
    }
    return { entries, bindings };
  }

  const api = Object.freeze({ offsetRect, intersect, unreadable, withinDeadline, stageFrame, stageTree });
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.lemmaFrameMaps = api;
})(globalThis);

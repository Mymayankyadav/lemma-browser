// SPDX-License-Identifier: MPL-2.0

// B48 Part E · the top document's half of input into a cross-origin frame.
//
// A frame target in a stitched map is prepared, proved, fenced and delivered by that frame's own script (page-input.js
// running in the frame, through the background). This module is the top document's part of that, and no more:
//   1. it checks that the iframe element still is that frame (the id the browser gives it) and still sits where the
//      stitched rectangle says, and that the centre of that rectangle hits the iframe element itself;
//   2. it takes the one-frame lease from the browser's registry and arms its own input boundary against every other
//      input while the frame's gesture is armed;
//   3. it turns the frame's rectangle into the top viewport, which is where the native tap is aimed (its centre).
// It never touches a node of the frame and never arms a top element. All collaborators are injected.
(function (root) {
  'use strict';

  const OWN_TICKET_FREE = ['input-prepare', 'input-point-prepare', 'input-key-prepare', 'input-origins', 'input-locate'];
  const SECRET_FREE_REPLY = ['input-prove', 'input-commit'];
  const GESTURE_LIFETIME_MS = 30_000;
  // Once the top boundary and the lease are armed, they outlive neither the registry's 6 s lease nor a step's budget.
  const ARMED_LIFETIME_MS = 8_000;

  function create(deps) {
    const { frameIdOf, send, map, frameMaps, boundary, paint, retireLocal, bindWidget, widget, pointFrame } = deps;
    let gesture = null;

    function release() {
      const current = gesture;
      if (!current) return;
      gesture = null;
      clearTimeout(current.timer);
      try { current.disarm?.(); } catch { /* The boundary retired with its document. */ }
      try { current.disarmKeys?.(); } catch { /* The boundary retired with its document. */ }
      if (current.token) void Promise.resolve(send({ type: 'lemma-input-release', token: current.token })).catch(() => {});
    }

    async function relay(current, operation, options) {
      const route = current.route;
      const learning = route.origin === null && route.documentId === null;
      const answer = await Promise.resolve(send({
        type: 'lemma-frame-input', frameId: route.frameId, origin: route.origin, documentId: route.documentId, operation, options,
      })).catch(() => null);
      if (answer?.ok !== true || typeof answer.origin !== 'string' || typeof answer.documentId !== 'string') {
        console.warn('B48: frame input relay missing authenticated response');
        return null;
      }
      // Fresh focus and point prepares learn the frame's origin and document from the browser's own answer.
      if (learning) {
        if (operation !== 'input-key-prepare' && operation !== 'input-point-prepare') return null;
        route.origin = answer.origin;
        route.documentId = answer.documentId;
      }
      if (answer.origin !== route.origin || answer.documentId !== route.documentId) {
        console.warn('B48: frame input reply origin or document changed');
        return null;
      }
      return { data: answer.data };
    }

    // The iframe element must still be this frame, with the content box it had when the target was proved, and the
    // centre of the stitched rectangle must hit that iframe element and nothing above it.
    function stillThere(current, rect) {
      const { node, route } = current;
      if (!node.isConnected || frameIdOf(node) !== route.frameId) {
        console.warn('B48: frame input embedding identity changed');
        return false;
      }
      const view = map.viewport();
      const box = map.frameContentBox(node, view);
      if (!box || box.some((value, index) => Math.abs(value - current.box[index]) > 0.5)) {
        console.warn('B48: frame input content box unavailable or changed');
        return false;
      }
      if (current.points) {
        const [[x, y]] = current.points;
        return x >= rect[0] && y >= rect[1] && x < rect[2] && y < rect[3] &&
          current.points.every(([px, py]) => pointFrame(px, py) === node);
      }
      const x = (rect[0] + rect[2]) / 2 + view.left;
      const y = (rect[1] + rect[3]) / 2 + view.top;
      const scope = node.getRootNode();
      const hit = typeof scope.elementFromPoint === 'function' && scope.elementFromPoint(x, y) === node;
      if (!hit) console.warn('B48: frame input embedding hit test failed');
      return hit;
    }

    // A description from the frame, in the frame's own viewport, as the description of the stitched target.
    function stitched(current, data) {
      if (!data || typeof data !== 'object') return null;
      const view = map.viewport();
      const placed = Array.isArray(data.rect) ? frameMaps.offsetRect(data.rect, current.box) : null;
      const rect = placed && [Math.max(0, placed[0]), Math.max(0, placed[1]),
        Math.min(view.width, placed[2]), Math.min(view.height, placed[3])];
      if (!rect || !(rect[0] < rect[2] && rect[1] < rect[3]) || !stillThere(current, rect)) {
        console.warn('B48: frame input stitched target has no proved visible rectangle');
        return null;
      }
      const description = { ...data, ref: current.ref, snapshot: current.snapshot, rect, view,
        frameOrigin: current.route.origin, frameInput: true };
      const projected = widget?.(rect);
      if (projected) description.widget = projected;
      return description;
    }

    async function prepare(options) {
      release();
      retireLocal?.();
      await bindWidget?.();
      const route = map.frameRoute?.(options.ref, options.snapshot);
      const node = route?.node;
      if (!route || !frameMaps || !node?.isConnected || frameIdOf(node) !== route.frameId) return null;
      const box = map.frameContentBox(node, map.viewport());
      if (!box) return null;
      const current = { route, node, box, ref: options.ref, snapshot: options.snapshot, ticket: null, token: null, revoked: false };
      // A media download is the top document's own proof. A choice names an option of the same frame.
      if (options.action === 'download') return null;
      const forward = { ...options, ref: route.localRef, snapshot: route.snapshot };
      if (options.action === 'select') {
        const option = map.frameRoute?.(options.option, options.snapshot);
        if (!option || option.frameId !== route.frameId || option.documentId !== route.documentId ||
            option.origin !== route.origin || option.snapshot !== route.snapshot) return null;
        forward.option = option.localRef;
      }
      const answer = await relay(current, 'input-prepare', forward);
      const data = answer?.data;
      if (data?.code === 'stale_ref') return { code: 'stale_ref' };
      if (!data || !Number.isSafeInteger(data.ticket) || data.ticket < 1) {
        console.warn('B48: frame input prepare has no valid ticket');
        return null;
      }
      current.ticket = data.ticket;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      // A description with no placeable rectangle is still a description: the host refuses on `eligible`.
      return stitched(current, data) ?? { ...data, ref: options.ref, snapshot: options.snapshot, rect: null,
        eligible: false, frameOrigin: route.origin, frameInput: true };
    }

    // A key or focused typing whose recipient is inside the cross-origin frame that holds focus. The iframe element
    // is the top document's active element; the frame's own script proves the focused element inside it.
    async function prepareFocused(node, options, refuse = () => {}) {
      release();
      retireLocal?.();
      const frameId = node?.isConnected ? frameIdOf(node) : -1;
      if (!(frameId > 0) || !frameMaps || !focusedFrame(node)) return null;
      const box = map.frameContentBox(node, map.viewport());
      const current = { route: { frameId, origin: null, documentId: null }, node, box, ref: null, snapshot: null,
        ticket: null, token: null, revoked: false, focus: true };
      const answer = await relay(current, 'input-key-prepare', options);
      const data = answer?.data;
      if (!data || !focusedFrame(node)) return null;
      if (data.code === 'secure_field') {
        refuse({ code: 'secure_field', frameOrigin: current.route.origin });
        return null;
      }
      if (data.code || !Number.isSafeInteger(data.ticket) || data.ticket < 1) return null;
      current.ticket = data.ticket;
      current.ref = data.ref;
      current.snapshot = data.snapshot;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      // A key is not aimed. The rectangle is the stitched one when the target is placeable, else none.
      const placed = box && stitched(current, data);
      return placed ?? { ...data, rect: null, view: map.viewport(), frameOrigin: current.route.origin, frameInput: true };
    }

    async function preparePoint(node, options) {
      release();
      retireLocal?.();
      const frameId = node?.isConnected ? frameIdOf(node) : -1;
      if (!(frameId > 0) || !frameMaps || !pointFrame) return null;
      const view = map.viewport();
      const box = map.frameContentBox(node, view);
      if (!box) return null;
      const points = [[options.fx * view.width, options.fy * view.height]];
      if (options.kind === 'drag') points.push([options.toFx * view.width, options.toFy * view.height]);
      if (points.some(([x, y]) => !(x >= box[0] && y >= box[1] && x < box[2] && y < box[3]) ||
          pointFrame(x, y) !== node)) return null;
      await bindWidget?.();
      const current = { route: { frameId, origin: null, documentId: null }, node, box, points,
        ref: null, snapshot: null, ticket: null, token: null, revoked: false };
      const width = box[2] - box[0], height = box[3] - box[1];
      const [start, end] = points.map(([x, y]) => [(x - box[0]) / width, (y - box[1]) / height]);
      const answer = await relay(current, 'input-point-prepare', {
        kind: options.kind, fx: start[0], fy: start[1], expectedWidth: width, expectedHeight: height,
        ...(end ? { toFx: end[0], toFy: end[1] } : {}),
      });
      const data = answer?.data;
      if (!data || data.unresolved || !Number.isSafeInteger(data.ticket) || data.ticket < 1 ||
          typeof data.snapshot !== 'string' || typeof data.ref !== 'string') return null;
      current.ticket = data.ticket;
      current.ref = data.ref;
      current.snapshot = data.snapshot;
      const proved = stitched(current, data);
      if (!proved) return null;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      return proved;
    }

    function focusedFrame(node) {
      const scope = node.getRootNode();
      return scope.activeElement === node;
    }

    // True when this operation belongs to the frame's live gesture.
    function owns(operation, options) {
      return Boolean(gesture) && !OWN_TICKET_FREE.includes(operation) && options?.ticket === gesture.ticket;
    }

    const refused = operation => SECRET_FREE_REPLY.includes(operation) ? 'sensitive' : null;

    async function operate(operation, options, report = () => {}) {
      const current = gesture;
      if (!current || current.revoked || options?.ticket !== current.ticket) {
        console.warn('B48: frame input gesture absent, revoked or ticket mismatch');
        return refused(operation);
      }
      if (operation === 'input-clear') {
        const cleared = relay(current, 'input-clear', options);
        release();
        await cleared;
        return null;
      }
      if (operation === 'input-validate') {
        const reject = stage => { report(stage); return null; };
        const first = await relay(current, 'input-validate', options);
        if (!first?.data) return reject('child-proof');
        if (current.revoked || gesture !== current) return reject('boundary');
        if (first.data.already) return stitched(current, first.data) ?? reject('geometry');
        await paint();
        const gate = boundary();
        if (current.revoked || gesture !== current || !gate) return reject('boundary');
        // The top document admits no input of its own while the frame's gesture is armed.
        current.disarm = gate.arm(() => false, () => {
          current.revoked = true;
          void relay(current, 'input-clear', { ticket: current.ticket });
        });
        current.token = `${current.snapshot}/frame/${current.ticket}`;
        const locked = await Promise.resolve(send({ type: 'lemma-input-fence', token: current.token,
          frames: [current.route.frameId], own: true })).catch(() => false);
        if (locked !== true) current.token = null;
        if (locked !== true || current.revoked || gesture !== current) {
          console.warn('B48: frame input boundary lease failed or gesture changed');
          return reject(locked === true ? 'boundary' : 'lease');
        }
        clearTimeout(current.timer);
        current.timer = setTimeout(() => { if (gesture === current) release(); }, ARMED_LIFETIME_MS);
        const hit = await relay(current, 'input-hit', { ...options, leased: true });
        if (!hit?.data) return reject('hit');
        if (current.revoked || gesture !== current) return reject('boundary');
        return stitched(current, hit.data) ?? reject('geometry');
      }
      if (current.focus && (operation === 'input-key-verify' || operation === 'input-key-arm') && !focusedFrame(current.node)) {
        // Focus left the frame: the recipient proved in the frame is no longer where the keys go.
        return false;
      }
      if (current.focus && operation === 'input-key-arm') {
        // No key may reach this document while the frame's keys are armed.
        current.disarmKeys?.();
        current.disarmKeys = boundary()?.armKeys?.(() => false, () => { current.revoked = true; });
        if (!current.disarmKeys) return false;
      }
      const answer = await relay(current, operation, options);
      if (current.revoked || gesture !== current) return refused(operation);
      if (operation === 'input-hit') return answer?.data ? stitched(current, answer.data) : null;
      return answer?.data ?? refused(operation);
    }

    // A page event the frame's gesture raised (the background forwards only what it whitelists). Returns the event to
    // pass to the native side, or null when it is not for the live gesture's exact frame, document and ticket.
    function accept(message) {
      const current = gesture;
      if (!current || message?.frameId !== current.route.frameId || message.documentId !== current.route.documentId ||
          message.event?.event !== 'editor-invalidated' || message.event.ticket !== current.ticket) return null;
      return { event: 'editor-invalidated', ticket: current.ticket };
    }

    return Object.freeze({ prepare, prepareFocused, preparePoint, owns, operate, accept, release, active: () => gesture !== null });
  }

  const api = Object.freeze({ create });
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.lemmaFrameInput = api;
})(globalThis);

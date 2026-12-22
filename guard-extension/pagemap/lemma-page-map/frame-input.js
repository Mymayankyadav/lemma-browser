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
    const { frameIdOf, send, map, frameMaps, boundary, paint, retireLocal, bindWidget, widget, pointFrame, repeatsNothing } = deps;
    let gesture = null;
    let fileRoute = null;
    // The readable frames of this page around the iframe element. It is shown, hit and focused only through them.
    const wrappers = node => map.embeddingFrames?.(node) ?? [];

    async function approvedFile(operation, options) {
      const ticket = options?.ticket;
      if (operation === 'probe') {
        if (fileRoute || location.origin !== options.origin) return null;
        const routes = map.fileTargets(options.snapshot)?.routes;
        const entries = options.refs.map(ref => [ref, routes?.get(ref)]);
        const route = entries[0]?.[1];
        const node = route?.node;
        if (!node?.isConnected || frameIdOf(node) !== route.frameId || route.origin !== options.frame ||
            entries.some(([, candidate]) => candidate?.node !== node || candidate.origin !== route.origin ||
              candidate.documentId !== route.documentId || candidate.snapshot !== route.snapshot)) return null;
        const box = map.frameContentBox(node, map.viewport());
        if (!box) return null;
        fileRoute = { ticket, node, route, box, entries, snapshot: options.snapshot };
        fileRoute.timer = setTimeout(() => { if (fileRoute?.ticket === ticket) retireFile(); }, 30_000);
      }
      const current = fileRoute;
      if (!current || ticket !== current.ticket) return null;
      const { route, entries } = current;
      let forward = options;
      if (operation === 'retire') {
        clearTimeout(current.timer);
        fileRoute = null;
      } else if (operation === 'probe') {
        forward = { ...options, snapshot: route.snapshot, refs: entries.map(([, candidate]) => candidate.localRef) };
      } else {
        if (!current.rect || !stillThere(current, current.rect) || !map.validateRead(current.snapshot)?.originVisible)
          return operation === 'commit' ? { ticket, assigned: false } : null;
        if (operation === 'verify') {
          const fresh = map.fileTargets(options.snapshot)?.routes;
          const bound = fresh && [...fresh.values()].find(candidate => candidate.node === current.node &&
            candidate.origin === route.origin && candidate.frameId === route.frameId &&
            candidate.documentId === route.documentId && candidate.localRef === current.localRef);
          if (!bound) return null;
          forward = { ...options, snapshot: bound.snapshot };
        }
      }
      const answer = await send({ type: 'lemma-frame-file', operation, frameId: route.frameId,
        origin: route.origin, documentId: route.documentId, options: forward });
      if (!answer?.ok || answer.documentId !== route.documentId || answer.origin !== route.origin ||
          answer.data?.ticket !== ticket || current !== fileRoute) return null;
      const data = answer.data;
      if (operation === 'probe') {
        const pair = entries.find(([, candidate]) => candidate.localRef === data.ref);
        if (!pair) return null;
        current.ref = pair[0];
        current.localRef = data.ref;
        const placed = stitched(current, data);
        if (!placed) return null;
        current.rect = placed.rect;
        return placed;
      }
      if (operation === 'verify' && !stitched(current, data)) return null;
      return data;
    }

    function retireFile() {
      if (fileRoute) void approvedFile('retire', { ticket: fileRoute.ticket }).catch(() => {});
    }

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

    // The check that refused the geometry last, for the log: fixed words, and how many CSS pixels the frame's box or else
    // the target in its frame has moved since the step was prepared.
    function refuse(current, check, from = current.description?.rect, to = current.seen) {
      const moved = Math.max(...[0, 1, 2, 3].map(index => Math.abs(from?.[index] - to?.[index])));
      current.refused = check + (Number.isFinite(moved) ? `, moved ${moved.toFixed(1)} px` : '');
      return false;
    }

    // The iframe element must still be this frame, with the content box it had when the target was proved, and the
    // centre of the stitched rectangle must hit that iframe element and nothing above it.
    function stillThere(current, rect) {
      const { node, route } = current;
      const first = route.path?.[0];
      if (!node.isConnected || frameIdOf(node) !== (first?.frameId ?? route.frameId)) {
        console.warn('B48: frame input embedding identity changed');
        return refuse(current, 'frame identity', null);
      }
      const view = map.viewport();
      const box = map.frameContentBox(node, view);
      if (!box || box.some((value, index) => Math.abs(value - (first?.box ?? current.box)[index]) > 0.5)) {
        console.warn('B48: frame input content box unavailable or changed');
        return refuse(current, 'frame box', first?.box ?? current.box, box);
      }
      if (current.points) {
        const [[x, y]] = current.points;
        if (!(x >= rect[0] && y >= rect[1] && x < rect[2] && y < rect[3])) return refuse(current, 'visible target');
        return current.points.every(([px, py]) => pointFrame(px, py) === node) || refuse(current, 'hit test');
      }
      if (first || wrappers(node).length) {
        return pointFrame?.((rect[0] + rect[2]) / 2, (rect[1] + rect[3]) / 2) === node || refuse(current, 'hit test');
      }
      const x = (rect[0] + rect[2]) / 2 + view.left;
      const y = (rect[1] + rect[3]) / 2 + view.top;
      const scope = node.getRootNode();
      const hit = typeof scope.elementFromPoint === 'function' && scope.elementFromPoint(x, y) === node;
      if (!hit) console.warn('B48: frame input embedding hit test failed');
      return hit || refuse(current, 'hit test');
    }

    // A description from the frame, in the frame's own viewport, as the description of the stitched target.
    function stitched(current, data) {
      if (!data || typeof data !== 'object') return null;
      current.seen = data.rect;
      const view = map.viewport();
      const placed = Array.isArray(data.rect) ? frameMaps.offsetRect(data.rect, current.box) : null;
      const inChain = placed && current.route.path?.length ? frameMaps.intersect(placed, current.route.clip) : placed;
      const shown = inChain && wrappers(current.node).length ? map.frameClip(current.node, view) : inChain;
      const clipped = shown && frameMaps.intersect(inChain, shown);
      const rect = clipped && [Math.max(0, clipped[0]), Math.max(0, clipped[1]),
        Math.min(view.width, clipped[2]), Math.min(view.height, clipped[3])];
      const visible = rect && rect[0] < rect[2] && rect[1] < rect[3] || refuse(current, 'visible target');
      if (!visible || !stillThere(current, rect)) {
        console.warn('B48: frame input stitched target has no proved visible rectangle');
        return null;
      }
      const description = { ...data, ref: current.ref, snapshot: current.snapshot, rect, view,
        frameOrigin: current.route.origin, frameInput: true, frameId: current.route.frameId, frameDocument: current.route.documentId,
        ...(current.route.path?.length ? { frameAncestors: current.route.path.map(link => link.origin) } : {}) };
      const projected = widget?.(rect);
      if (projected) description.widget = projected;
      return description;
    }

    async function provedDescription(current, data) {
      const result = stitched(current, data);
      if (!result || !current.route.path?.length) return result;
      const [left, top, right, bottom] = result.rect;
      const points = current.points ?? [[(left + right) / 2, (top + bottom) / 2]];
      if (!await proveEmbeddings(current, points)) refuse(current, 'outer frame', null);
      else if (stillThere(current, result.rect)) return result;
      return null;
    }

    async function proveEmbeddings(current, points) {
      const checks = await Promise.all((current.route.path ?? []).flatMap(link => points.map(([x, y]) =>
        relay({ route: link }, 'input-embedding', { x: x - link.box[0], y: y - link.box[1],
          ...(current.focus ? { focused: true } : {}), frameId: link.childFrameId, box: link.childBox }))));
      return checks.every(check => check?.data === true);
    }

    // Every document around a nested frame screens the description of a step in it, or the step is not prepared. Only a
    // frame of the same site is given the text to type.
    async function screened(current, data, text) {
      const { origin, path } = current.route;
      await screenUnproved(current, data);
      if (!path?.length) return true;
      const labels = [data.name, data.choice, data.reached?.name, ...(data.form?.fields ?? []).flatMap(field => [field.name, field.value])]
        .filter(label => typeof label === 'string');
      const address = data.displayAddress ?? null;
      const checks = await Promise.all(path.map(link => relay({ route: link }, 'input-parent-screen',
        { labels: typeof text === 'string' && link.origin === origin ? [...labels, text] : labels, address })));
      if (repeatsNothing({ labels, address }) && checks.every(check => check?.data === true)) return true;
      if (data.ticket) void relay(current, 'input-clear', { ticket: data.ticket });
      return false;
    }

    // A name that is not proved never leaves with a value of a document around the frame. Null stands for it, and the
    // step is the Owner's then.
    async function screenUnproved(current, data) {
      const controls = [data, data.reached].filter(control => control?.unproved);
      const labels = controls.flatMap(control => control.unproved).filter(name => name !== null);
      if (!labels.length) return;
      const screen = { labels, address: null };
      const checks = await Promise.all((current.route.path ?? []).map(link => relay({ route: link }, 'input-parent-screen', screen)));
      if (repeatsNothing(screen) && checks.every(check => check?.data === true)) return;
      for (const control of controls) control.unproved = [null];
    }

    // Only the prepared description carries those names: that is where they were screened.
    const checked = data => data && { ...data, unproved: undefined, reached: undefined };

    async function prepareDescendant(current, operation, options) {
      for (let depth = 0; depth < 4; depth++) {
        const { route, box } = current;
        let forward = options;
        if (current.points) {
          const width = box[2] - box[0], height = box[3] - box[1];
          const [start, end] = current.points.map(([x, y]) => [(x - box[0]) / width, (y - box[1]) / height]);
          forward = { kind: options.kind, fx: start[0], fy: start[1], expectedWidth: width, expectedHeight: height,
            ...(end ? { toFx: end[0], toFy: end[1] } : {}) };
        }
        const data = (await relay(current, operation, forward))?.data;
        const next = data?.nextFrame;
        if (!next) return data;
        const path = route.path ?? [];
        if (depth === 3 || !Number.isInteger(next.frameId) || next.frameId <= 0 || next.frameId === route.frameId ||
            path.some(link => link.frameId === next.frameId) || !box || !frameMaps.intersect(next.box, next.clip)) return null;
        const translate = bounds => bounds.map((edge, index) => edge + box[index % 2]);
        const childBox = translate(next.box);
        const clip = frameMaps.intersect(frameMaps.intersect(translate(next.clip), childBox), route.clip ?? box);
        if (!clip || current.points?.some(([x, y]) => x < clip[0] || y < clip[1] || x >= clip[2] || y >= clip[3])) return null;
        current.route = { frameId: next.frameId, origin: null, documentId: null, clip, path: [...path, {
          frameId: route.frameId, origin: route.origin, documentId: route.documentId, box,
          childFrameId: next.frameId, childBox: next.box,
        }] };
        current.box = childBox;
      }
      return null;
    }

    async function prepare(options) {
      release();
      retireLocal?.();
      await bindWidget?.();
      const route = map.frameRoute?.(options.ref, options.snapshot);
      const node = route?.node;
      if (!route || !frameMaps || !node?.isConnected || frameIdOf(node) !== (route.path?.[0]?.frameId ?? route.frameId)) return null;
      const box = route.path?.length ? route.box : map.frameContentBox(node, map.viewport());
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
      if (!await screened(current, data, options.text)) return null;
      current.ticket = data.ticket;
      current.description = data;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      // A description with no placeable rectangle is still a description: the host refuses on `eligible`.
      return await provedDescription(current, data) ?? { ...data, ref: options.ref, snapshot: options.snapshot, rect: null,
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
      const data = await prepareDescendant(current, 'input-key-prepare', options);
      if (!data || !focusedFrame(node)) return null;
      if (data.code === 'secure_field') {
        if (!await proveEmbeddings(current, [[0, 0]]) || !focusedFrame(node)) return null;
        refuse({ code: 'secure_field', frameOrigin: current.route.origin,
          ...(current.route.path?.length ? { frameAncestors: current.route.path.map(link => link.origin) } : {}) });
        return null;
      }
      if (data.code || !Number.isSafeInteger(data.ticket) || data.ticket < 1 ||
          !await screened(current, data, options.text)) return null;
      current.ticket = data.ticket;
      current.ref = data.ref;
      current.snapshot = data.snapshot;
      current.description = data;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      // A key is not aimed. The rectangle is the stitched one when the target is placeable, else none.
      const placed = box && await provedDescription(current, data);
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
      const data = await prepareDescendant(current, 'input-point-prepare', options);
      if (!data || data.unresolved || !Number.isSafeInteger(data.ticket) || data.ticket < 1 ||
          typeof data.snapshot !== 'string' || typeof data.ref !== 'string') {
        const { origin, path } = current.route;
        return origin && points.every(([x, y]) => pointFrame(x, y) === node) && await proveEmbeddings(current, points)
          ? { unresolved: true, frameOrigin: origin, frameAncestors: path?.map(link => link.origin) ?? [] } : null;
      }
      current.ticket = data.ticket;
      current.ref = data.ref;
      current.snapshot = data.snapshot;
      current.description = data;
      const proved = await provedDescription(current, data);
      if (!proved || !await screened(current, data)) return null;
      gesture = current;
      current.timer = setTimeout(() => { if (gesture === current) release(); }, GESTURE_LIFETIME_MS);
      return data.unproved ? { ...proved, unproved: data.unproved } : proved;
    }

    function heldGesture(target) {
      const current = gesture;
      return current && !current.revoked && target?.ref === current.ref && target.snapshot === current.snapshot &&
        current.description?.form?.complete === true && current.description.form.sensitive === false ? current : null;
    }

    async function armRequest(target, token, hostPage) {
      const current = heldGesture(target);
      if (!current || !await provedDescription(current, current.description) || heldGesture(target) !== current) return null;
      const { ticket, route, description } = current;
      const answer = await relay(current, 'input-hold-arm', {
        ticket, token, hostPage, target: { ref: route.localRef ?? description.ref,
          snapshot: route.snapshot ?? description.snapshot, name: target.name },
      });
      if (answer?.data !== true || heldGesture(target) !== current) return null;
      const path = route.path ?? [];
      return async () => (await Promise.all(path.map(link => relay({ route: link }, 'input-hold-parent-screen', {}))))
        .every(reply => reply?.data === true);
    }

    function requestCropNode(target, rect) {
      const current = heldGesture(target);
      if (!current) return null;
      const description = stitched(current, current.description);
      return description && rect?.length === 4 && description.rect.every((edge, index) =>
        Math.fround(edge) === Math.fround(rect[index])) ? current.node : null;
    }

    async function requestCropProved(target, token, cropProof) {
      const current = heldGesture(target);
      if (!current || !await provedDescription(current, current.description) || heldGesture(target) !== current) return false;
      const reply = await relay(current, 'input-hold-crop', { ticket: current.ticket, token, cropProof });
      return reply?.data === true && heldGesture(target) === current;
    }

    function focusedFrame(node) {
      return [...wrappers(node), node].every(frame => frame.getRootNode().activeElement === frame);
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
        const reject = (stage, detail) => { report(stage, detail); return null; };
        const first = await relay(current, 'input-validate', options);
        if (!first?.data) return reject(first ? 'child-proof' : 'no-answer');
        if (current.revoked || gesture !== current) return reject('boundary');
        if (first.data.already) return await provedDescription(current, checked(first.data)) ?? reject('geometry', current.refused);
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
        if (!hit?.data) return reject(hit ? 'hit' : 'no-answer');
        if (current.revoked || gesture !== current) return reject('boundary');
        const proved = await provedDescription(current, checked(hit.data));
        if (current.revoked || gesture !== current) return reject('boundary');
        return proved ?? reject('geometry', current.refused);
      }
      if (current.focus && (operation === 'input-key-verify' || operation === 'input-key-arm') &&
          (!focusedFrame(current.node) || !await proveEmbeddings(current, [[0, 0]]) || !focusedFrame(current.node))) {
        // Focus left the frame: the recipient proved in the frame is no longer where the keys go.
        return false;
      }
      if (current.focus && operation === 'input-key-arm') {
        // No key may reach this document while the frame's keys are armed.
        current.disarmKeys?.();
        current.disarmKeys = boundary()?.armKeys?.(() => false, () => { current.revoked = true; });
        if (!current.disarmKeys) return false;
        if ((options.requestClick === true || current.route.path?.length) && !current.token) {
          current.token = `${current.snapshot}/frame/${current.ticket}`;
          const locked = await Promise.resolve(send({ type: 'lemma-input-fence', token: current.token,
            frames: [current.route.frameId], own: true, keys: true })).catch(() => false);
          if (locked !== true) current.token = null;
          if (locked !== true || current.revoked || gesture !== current || !focusedFrame(current.node)) return false;
        }
      }
      const answer = await relay(current, operation, options);
      if (current.revoked || gesture !== current) return refused(operation);
      if (operation === 'input-hit') {
        const proved = answer?.data ? await provedDescription(current, checked(answer.data)) : null;
        return current.revoked || gesture !== current ? null : proved;
      }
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

    return Object.freeze({ prepare, prepareFocused, preparePoint, armRequest, requestCropNode, requestCropProved,
      owns, operate, accept, release, active: () => gesture !== null,
      approvedFile, retireFile, hasFile: ticket => fileRoute !== null && fileRoute.ticket === ticket });
  }

  const api = Object.freeze({ create });
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.lemmaFrameInput = api;
})(globalThis);

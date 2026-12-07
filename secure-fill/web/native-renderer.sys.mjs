// SPDX-License-Identifier: MPL-2.0

const { EventDispatcher } = ChromeUtils.importESModule('resource://gre/modules/Messaging.sys.mjs');
const EXIT = 'ipc:content-shutdown';

// This parent-process observer survives pagehide, port disconnection, and a new
// WindowGlobal replacing the editor. Only the exact content process can retire
// its token; GeckoSession crash callbacks do not identify that process.
export function createSecureRendererRegistry() {
  const tokens = new Map();
  const exited = new Set();
  let closed = false;
  const observer = {
    observe(_subject, topic, childId) {
      if (closed || topic !== EXIT || !/^[1-9][0-9]*$/.test(childId)) return;
      exited.add(childId);
      const token = tokens.get(childId);
      tokens.delete(childId);
      if (token) EventDispatcher.byName('lemma.secure_fill').sendRequest({ type: 'Lemma:SecureRendererExited', token });
    },
  };
  Services.obs.addObserver(observer, EXIT);
  return {
    bind(window) {
      const id = window.contentParentId;
      if (closed || !Number.isSafeInteger(id) || id <= 0 || exited.has(String(id))) return null;
      const childId = String(id);
      if (!tokens.has(childId)) tokens.set(childId, Services.uuid.generateUUID().toString().slice(1, -1));
      return tokens.get(childId);
    },
    close() {
      if (closed) return;
      closed = true;
      Services.obs.removeObserver(observer, EXIT);
      tokens.clear();
      exited.clear();
    },
  };
}

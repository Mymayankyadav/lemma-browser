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
      const renderer = tokens.get(childId);
      tokens.delete(childId);
      if (renderer) EventDispatcher.byName('lemma.secure_fill').sendRequest({ type: 'Lemma:SecureRendererRetiring', ...renderer });
    },
  };
  Services.obs.addObserver(observer, EXIT);
  return {
    bind(window) {
      const id = window.contentParentId;
      const pid = window.osPid;
      if (closed || !Number.isSafeInteger(id) || id <= 0 || !Number.isInteger(pid) || pid <= 0 ||
          pid > 0x7fffffff || exited.has(String(id))) return null;
      const childId = String(id);
      if (!tokens.has(childId)) tokens.set(childId, { token: Services.uuid.generateUUID().toString().slice(1, -1), pid });
      const renderer = tokens.get(childId);
      return renderer.pid === pid ? renderer.token : null;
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

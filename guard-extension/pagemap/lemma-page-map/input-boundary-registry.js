// SPDX-License-Identifier: MPL-2.0

function installInputBoundaryRegistry(api) {
  const tabs = new Map();
  api.runtime.onConnect.addListener(port => {
    if (port.name !== 'lemma-input-boundary') return;
    const tab = port.sender?.tab?.id;
    const frame = port.sender?.frameId;
    if (!Number.isInteger(tab) || tab < 0 || !Number.isInteger(frame) || frame <= 0) return;
    if (!tabs.has(tab)) tabs.set(tab, new Map());
    const frames = tabs.get(tab);
    frames.set(frame, port);
    port.onDisconnect.addListener(() => {
      if (frames.get(frame) !== port) return;
      frames.delete(frame);
      if (!frames.size) tabs.delete(tab);
    });
  });

  api.runtime.onMessage.addListener((message, sender) => {
    if (message?.type !== 'lemma-input-route-ready') return undefined;
    const frames = tabs.get(sender.tab?.id);
    return Promise.resolve(Boolean(sender.frameId === 0 && Array.isArray(message.frames) && message.frames.length && frames &&
      message.frames.every(frame => frames.has(frame))));
  });
}

if (typeof browser !== 'undefined') installInputBoundaryRegistry(browser);

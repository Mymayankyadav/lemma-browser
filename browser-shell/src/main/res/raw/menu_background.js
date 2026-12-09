// SPDX-License-Identifier: MPL-2.0
browser.lemmaOwnerMenu.initialize();

const imageRoutes = new Map();
const imageOperations = new Set(['provenance-context', 'provenance-image-proof', 'provenance-pixels',
  'resource-ack', 'resource-cancel']);
let imageConnection;

function imageNative() {
  if (imageConnection) return imageConnection;
  const native = browser.runtime.connectNative('lemma.provenance');
  imageConnection = native;
  native.onDisconnect.addListener(() => { if (imageConnection === native) imageConnection = null; });
  native.onMessage.addListener(command => {
    if (imageConnection !== native || !imageOperations.has(command?.operation) ||
        !Number.isSafeInteger(command.request) || command.request >= 0) return;
    const target = imageRoutes.get(command.token);
    if (target) target.postMessage(command);
    else native.postMessage(JSON.stringify({ request: command.request, ok: false }));
  });
  return native;
}

browser.runtime.onConnect.addListener(route => {
  if (route.name !== 'lemma-provenance-image' || !route.sender?.tab || route.sender.tab.incognito) {
    route.disconnect();
    return;
  }
  let token;
  function release() {
    if (imageRoutes.get(token) === route) imageRoutes.delete(token);
  }
  route.onDisconnect.addListener(release);
  route.onMessage.addListener(message => {
    if (typeof message?.token !== 'string' || !/^\{[0-9a-f-]{36}\}$/i.test(message.token)) return;
    if (typeof message.reply === 'string') {
      if (message.token === token && imageRoutes.get(token) === route && message.reply.length <= 96_000) {
        imageConnection?.postMessage(message.reply);
      }
      return;
    }
    release();
    token = message.token;
    if (imageRoutes.size >= 128) imageRoutes.delete(imageRoutes.keys().next().value);
    imageRoutes.set(token, route);
    imageNative();
  });
});

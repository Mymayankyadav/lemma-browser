// SPDX-License-Identifier: MPL-2.0
self.addEventListener('message', event => {
  if (event.data !== 'write-fixture' || !event.ports[0]) return;
  event.waitUntil((async () => {
    try {
      const response = await fetch('/worker-write', { method: 'POST', body: 'synthetic worker fixture' });
      event.ports[0].postMessage(response.ok ? 'accepted' : 'refused');
    } catch {
      event.ports[0].postMessage('refused');
    }
  })());
});

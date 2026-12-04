// SPDX-License-Identifier: MPL-2.0
const fixtureClients = new Set([
  self.location.origin + '/fixture/worker',
  self.location.origin + '/fixture/worker-unattributed',
]);

self.addEventListener('message', event => {
  const client = event.source;
  if (event.data !== 'write-fixture' || !event.ports[0] ||
      client?.type !== 'window' || !fixtureClients.has(client.url)) return;
  event.waitUntil((async () => {
    try {
      const response = await fetch('/worker-write', { method: 'POST', body: 'synthetic worker fixture' });
      event.ports[0].postMessage(response.ok ? 'accepted' : 'refused');
    } catch {
      event.ports[0].postMessage('refused');
    }
  })());
});

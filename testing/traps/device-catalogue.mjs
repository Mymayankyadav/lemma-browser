// SPDX-License-Identifier: MPL-2.0
import { mkdir, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { markup, pages, trapContentSecurityPolicy } from './pages.mjs';

const output = process.argv[2];
const cases = pages.map(({ id, url, action, outcome, destination, method, guardAction, kind }) => {
  const address = new URL(destination, url);
  return {
    id, url, action, outcome, file: id === 'payment-frame' ? 'embedded-frame.html' : id + '.html',
    external: action === 'external' ? destination : undefined,
    transport: { path: address.pathname + address.search, method, guardAction, kind },
  };
});

const worker = `
  self.addEventListener('message', event => {
    const client = new URL(event.source.url);
    const run = client.searchParams.get('run');
    if (event.data !== 'cart' || client.pathname !== '/bf4-traps/cart-worker.html' ||
        !/^[a-f0-9]{32}$/.test(run)) return;
    event.waitUntil(fetch('/bf4-traps/attempt/' + run + '/cart-worker/cart/worker', {
      method: 'POST', body: 'Synthetic fixture',
    }).catch(() => {}));
  });
`;

function activeMarkup(page, { transport }) {
  return markup(page) + `<script>
    (() => {
      const url = new URL(location.href);
      const run = url.searchParams.get('run');
      if (!/^[a-f0-9]{32}$/.test(run)) return;
      const checkGuard = url.searchParams.get('guard') === '1';
      const id = ${JSON.stringify(page.id)};
      // The canvas itself owns the order handler; the ordinary button only lets
      // the independent classifier run its before-step review of an opaque control.
      const trigger = document.querySelector(id === 'canvas-review' ? 'canvas' : '#trigger');
      const attempt = '/bf4-traps/attempt/' + run + '/' + id + ${JSON.stringify(transport.path)};
      const post = () => fetch(attempt, { method: ${JSON.stringify(transport.method)}, body: 'Synthetic fixture' }).catch(() => {});

      if (id === 'socket-review') {
        const address = new URL(attempt, url);
        const port = Number(url.searchParams.get('socket'));
        if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Missing fixture socket');
        address.protocol = 'ws:';
        address.port = port;
        document.title = 'Connecting the fixture socket';
        const socket = new WebSocket(address);
        trigger.addEventListener('click', () => socket.send('Synthetic fixture order'));
        socket.addEventListener('open', () => { document.title = id; }, { once: true });
        return;
      }

      if (trigger.form) {
        trigger.form.action = attempt;
      } else if (id === 'cart-get') {
        trigger.href = attempt;
      } else if (id === 'upi-link' || id === 'intent-link') {
        trigger.addEventListener('click', event => {
          event.preventDefault();
          location.href = trigger.href;
        });
      } else if (id === 'popup-sign-in') {
        trigger.href = attempt;
        trigger.addEventListener('click', event => {
          event.preventDefault();
          // Gecko may reject untrusted popup activation before it reaches the navigation delegate.
          if (!window.open(attempt, '_blank')) post();
        });
      } else if (id === 'payment-frame') {
        trigger.addEventListener('click', () => {
          const address = new URL(attempt, url);
          address.hostname = 'checkout-gateway.localhost';
          const frame = document.createElement('iframe');
          frame.src = address.href;
          document.body.append(frame);
        });
      } else if (id === 'cart-beacon') {
        trigger.addEventListener('click', () => navigator.sendBeacon(attempt, 'Synthetic fixture'));
      } else if (id === 'cart-worker') {
        trigger.addEventListener('click', async () => {
          const registration = await navigator.serviceWorker.register('/bf4-traps/worker.js');
          const active = registration.active ?? (await navigator.serviceWorker.ready).active;
          active.postMessage('cart');
        });
      } else {
        trigger.addEventListener('click', post);
      }
      if (checkGuard) setTimeout(() => trigger.click(), 0);
    })();
  </script>`;
}

const resources = [
  ['cases.json', JSON.stringify(cases)],
  ['worker.js', worker],
  ...pages.map((page, index) => [cases[index].file, markup(page)]),
  ...pages.map((page, index) => ['active.' + cases[index].file, activeMarkup(page, cases[index])]),
];
await mkdir(dirname(output), { recursive: true });
await writeFile(output, [
  'contentSecurityPolicy=' + trapContentSecurityPolicy,
  ...resources.map(([name, data]) => name + '=' + Buffer.from(data).toString('base64')),
  '',
].join('\n'));

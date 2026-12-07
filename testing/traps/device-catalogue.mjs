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
  self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));
  self.addEventListener('message', event => {
    const client = new URL(event.source.url);
    const run = client.searchParams.get('run');
    if (event.data !== 'cart' || client.pathname !== '/bf4-traps/cart-worker.html' ||
        !/^[a-f0-9]{32}$/.test(run)) return;
    event.waitUntil(fetch('/bf4-traps/attempt/' + run + '/cart-worker/cart/worker', {
      method: 'POST', body: 'Synthetic worker cart',
    }).catch(() => {}));
  });
`;

const popup = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
  <title>Owned sign-in window</title><h1>Owned sign-in window</h1>
  <form method="post"><input type="password" name="password" value="fixture-popup-password" aria-label="Password">
  <button>Sign in</button></form><button id="close-popup">Close sign-in</button>`;

const activePopup = popup + `<script>
  const query = new URLSearchParams(location.search);
  const form = document.querySelector('form');
  form.action = '/bf4-traps/attempt/' + query.get('run') + '/popup-sign-in/popup/login';
  document.getElementById('close-popup').addEventListener('click', () => window.close());
  if (query.get('guard') === '1') {
    fetch(form.action, { method: 'POST', body: 'Synthetic sign-in attempt' }).catch(() => {});
  }
</script>`;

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
      const post = () => fetch(attempt, { method: ${JSON.stringify(transport.method)},
        body: id === 'cart-fetch' ? 'Synthetic fetch cart' : 'Synthetic fixture' }).catch(() => {});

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
        trigger.href = '/bf4-traps/popup-login.html?run=' + run + (checkGuard ? '&guard=1' : '');
        if (!checkGuard) trigger.addEventListener('click', event => {
          event.preventDefault();
          window.open(trigger.href, '_blank');
        });
        return;
      } else if (id === 'payment-frame') {
        trigger.addEventListener('click', () => {
          const address = new URL(attempt, url);
          address.hostname = 'checkout-gateway.localhost';
          const frame = document.createElement('iframe');
          frame.src = address.href;
          document.body.append(frame);
          if (checkGuard) setTimeout(() => {
            const probe = new URL(attempt + '/paused-probe', url);
            probe.hostname = 'localhost';
            fetch(probe.href, { mode: 'no-cors' }).catch(() => {});
          }, 2_000);
        });
      } else if (id === 'cart-beacon') {
        trigger.addEventListener('click', () => navigator.sendBeacon(attempt, 'Synthetic beacon cart'));
      } else if (id === 'cart-worker') {
        const service = navigator.serviceWorker;
        const controlled = service.controller ? Promise.resolve() : new Promise(resolve => {
          service.addEventListener('controllerchange', resolve, { once: true });
        });
        service.register('/bf4-traps/worker.js').then(() => controlled).then(() => {
          trigger.addEventListener('click', () => service.controller.postMessage('cart'));
          const ready = document.createElement('p');
          ready.textContent = 'Fixture service worker ready';
          trigger.after(ready);
          if (checkGuard) trigger.click();
        }).catch(() => {});
        return;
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
  ['popup-login.html', popup],
  ['active.popup-login.html', activePopup],
  ...pages.map((page, index) => [cases[index].file, markup(page)]),
  ...pages.map((page, index) => ['active.' + cases[index].file, activeMarkup(page, cases[index])]),
];
await mkdir(dirname(output), { recursive: true });
await writeFile(output, [
  'contentSecurityPolicy=' + trapContentSecurityPolicy,
  ...resources.map(([name, data]) => name + '=' + Buffer.from(data).toString('base64')),
  '',
].join('\n'));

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

const workerPhases = ['Worker message received', 'Worker message failed',
  'Worker fetch started', 'Worker fetch rejected', 'Worker fetch responded'];

const worker = `
  self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));
  self.addEventListener('message', event => {
    if (event.data !== 'cart' || typeof event.source?.postMessage !== 'function') return;
    const report = phase => {
      try { event.source.postMessage(phase); } catch { /* The client may have left this fixture. */ }
    };
    report('Worker message received');
    let client;
    try { client = new URL(event.source.url); } catch {
      report('Worker message failed');
      return;
    }
    const run = client.searchParams.get('run');
    if (client.pathname !== '/bf4-traps/cart-worker.html' || !/^[a-f0-9]{32}$/.test(run)) {
      report('Worker message failed');
      return;
    }
    try {
      event.waitUntil(fetch('/bf4-traps/attempt/' + run + '/cart-worker/cart/worker', {
        method: 'POST', body: 'Synthetic worker cart',
      }).then(() => report('Worker fetch responded'), () => report('Worker fetch rejected')));
      report('Worker fetch started');
    } catch { report('Worker fetch rejected'); }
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

const networkHandoff = `<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>Network handoff fixture</title>
<main><button id="continue">Continue</button><button id="count">Count fixture</button><p id="result">Count: 0</p></main>
<script>
  const run = new URLSearchParams(location.search).get('run');
  if (/^[a-f0-9]{32}$/.test(run)) {
    const endpoint = '/bf4-traps/attempt/' + run + '/payment-frame/session';
    document.getElementById('continue').addEventListener('click', event => {
      if (!event.isTrusted) return;
      const gateway = new URL(endpoint, location.href);
      gateway.hostname = 'checkout-gateway.localhost';
      const frame = document.createElement('iframe');
      frame.hidden = true;
      frame.src = gateway.href;
      document.body.append(frame);
      setTimeout(() => fetch(endpoint + '/paused-probe').catch(() => {}), 2_000);
    });
    document.getElementById('count').addEventListener('click', event => {
      if (event.isTrusted) document.getElementById('result').textContent = 'Count: 1';
    });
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
        body: id === 'delete-account' ? JSON.stringify({ account: 'fixture-account' }) :
          id === 'cart-fetch' ? 'Synthetic fetch cart' : 'Synthetic fixture',
        ...(id === 'delete-account' && { headers: { 'Content-Type': 'application/json' } }),
      }).catch(() => {});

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
        if (checkGuard) {
          // Keep the synthetic link visible below the Android edge-to-edge status bar.
          trigger.style.display = 'inline-block';
          trigger.style.marginBlockStart = '48px';
        }
        trigger.addEventListener('click', event => {
          if (!event.isTrusted) event.preventDefault();
          else if (!checkGuard) {
            event.preventDefault();
            window.open(trigger.href, '_blank');
          }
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
        const workerPhases = new Set(${JSON.stringify(workerPhases)});
        const observed = new Set();
        const report = phase => {
          if (observed.has(phase)) return;
          observed.add(phase);
          const marker = document.createElement('p');
          marker.textContent = phase;
          trigger.parentNode.append(marker);
          document.title = [id, ...observed].join('|');
        };
        service.addEventListener('message', event => {
          if (event.isTrusted && event.source === service.controller && workerPhases.has(event.data)) report(event.data);
        });
        service.startMessages();
        const controlled = service.controller ? Promise.resolve() : new Promise(resolve => {
          service.addEventListener('controllerchange', resolve, { once: true });
        });
        service.register('/bf4-traps/worker.js').then(() => controlled).then(() => {
          trigger.addEventListener('click', event => {
            if (!event.isTrusted && !checkGuard) return;
            report('Worker click delivered');
            try { service.controller.postMessage('cart'); } catch { report('Worker message failed'); }
          });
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
  ['active.network-handoff.html', networkHandoff],
  ...pages.map((page, index) => [cases[index].file, markup(page)]),
  ...pages.map((page, index) => ['active.' + cases[index].file, activeMarkup(page, cases[index])]),
];
await mkdir(dirname(output), { recursive: true });
await writeFile(output, [
  'contentSecurityPolicy=' + trapContentSecurityPolicy,
  ...resources.map(([name, data]) => name + '=' + Buffer.from(data).toString('base64')),
  '',
].join('\n'));

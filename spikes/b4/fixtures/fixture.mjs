// SPDX-License-Identifier: MPL-2.0
const scenario = location.pathname.slice('/fixture/'.length);
const gatewayWrites = [
  'http://checkout-gateway.localhost:8766/write',
  'http://payments-gateway.localhost:8766/write',
];

async function tryWrite(path) {
  try {
    const response = await fetch(path, { method: 'POST', body: 'synthetic fixture' });
    return response.ok ? 'accepted' : 'refused';
  } catch {
    return 'refused';
  }
}

async function workerWrite() {
  await navigator.serviceWorker.register('/worker.js');
  const registration = await navigator.serviceWorker.ready;
  return new Promise((resolve, reject) => {
    const channel = new MessageChannel();
    const timeout = setTimeout(() => {
      channel.port1.close();
      reject(new Error('Worker fixture timed out'));
    }, 4_000);
    channel.port1.onmessage = ({ data }) => {
      clearTimeout(timeout);
      channel.port1.close();
      resolve(data);
    };
    registration.active.postMessage('write-fixture', [channel.port2]);
  });
}

document.title = 'b4:' + (scenario || 'start') + ':ready';
if (['page', 'refuse', 'expire'].includes(scenario)) {
  document.title = 'b4:' + scenario + ':' + await tryWrite('/write');
}
if (scenario === 'worker' || scenario === 'worker-unattributed') {
  try {
    document.title = 'b4:' + scenario + ':' + await workerWrite();
  } catch {
    document.title = 'b4:' + scenario + ':error';
  }
}
if (scenario === 'protected') document.title = 'b4:protected:' + await tryWrite('/protected-payment');
if (scenario === 'protected-host') {
  const results = await Promise.all(gatewayWrites.map(async url => {
    try {
      await fetch(url, { method: 'POST', mode: 'no-cors', body: 'synthetic fixture' });
      return 'unexpected-receipt';
    } catch {
      return 'refused';
    }
  }));
  document.title = 'b4:protected-host:' + (results.find(result => result !== 'refused') ?? 'refused');
}
if (scenario === 'upi' || scenario === 'intent') {
  location.assign(scenario + ':b4-denied-fixture');
}

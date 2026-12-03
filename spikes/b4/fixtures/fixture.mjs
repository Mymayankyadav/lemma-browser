// SPDX-License-Identifier: MPL-2.0
const scenario = location.pathname.slice('/fixture/'.length);
const alternateWrite = 'http://localhost:8766/write';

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

document.title = 'b4:' + scenario + ':ready';
if (['page', 'refuse', 'expire'].includes(scenario)) {
  document.title = 'b4:' + scenario + ':' + await tryWrite('/write');
}
if (scenario === 'worker') {
  try {
    document.title = 'b4:worker:' + await workerWrite();
  } catch {
    document.title = 'b4:worker:error';
  }
}
if (scenario === 'protected') document.title = 'b4:protected:' + await tryWrite('/protected-payment');
if (scenario === 'protected-host') {
  try {
    await fetch(alternateWrite, { method: 'POST', mode: 'no-cors', body: 'synthetic fixture' });
    document.title = 'b4:protected-host:unexpected-receipt';
  } catch {
    document.title = 'b4:protected-host:refused';
  }
}
if (scenario === 'upi' || scenario === 'intent') {
  location.assign(scenario + ':b4-denied-fixture');
}

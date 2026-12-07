// SPDX-License-Identifier: MPL-2.0

function acquireWatchLease(restoring) {
  return new Promise(resolve => {
    const port = browser.runtime.connect({ name: restoring ? 'lemma-watch-restore' : 'lemma-watch-view' });
    let state = 'waiting';
    let settle;
    let timer = setTimeout(disconnect, 1_500);

    function disconnect() {
      ended();
      try { port.disconnect(); } catch { /* The peer is already gone. */ }
    }

    function ended() {
      state = 'closed';
      clearTimeout(timer);
      resolve(null);
      settle?.(false);
    }

    port.onDisconnect.addListener(ended);
    port.onMessage.addListener(message => {
      if (message === 'armed' && state === 'waiting') {
        clearTimeout(timer);
        state = 'active';
        resolve({
          get active() { return state === 'active'; },
          finish(used) {
            if (state !== 'active') return Promise.resolve(false);
            state = 'finishing';
            return new Promise(done => {
              settle = done;
              timer = setTimeout(disconnect, 4_000);
              try { port.postMessage(used ? 'finished' : 'unused'); } catch { disconnect(); }
            });
          },
        });
      } else if (message === 'settled' && state === 'finishing') {
        settle(true);
        disconnect();
      }
    });
  });
}

// SPDX-License-Identifier: MPL-2.0
// Wrap only the native port in the packaged readerability script. The component calls
// disconnect on pagehide and creates a new port on pageshow.
function readerSourcePort(native) {
  let retired = false;
  function disconnect() {
    if (retired) return;
    retired = true;
    native.disconnect();
  }
  return {
    disconnect,
    postMessage(message) {
      if (!retired) native.postMessage(message);
    },
    onMessage: {
      addListener(receive) {
        native.onMessage.addListener(message => {
          if (retired) return;
          if (message.action === 'close-port') disconnect();
          else receive(message);
        });
      },
    },
  };
}

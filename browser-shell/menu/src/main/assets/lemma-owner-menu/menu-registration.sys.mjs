// SPDX-License-Identifier: MPL-2.0
export const ACTOR = 'LemmaOwnerMenu';
const owners = new Map();

// A Private-permission reload can overlap two instances of the built-in extension.
// Gecko registers actors by process-wide name; a system module shares their ownership.
export function ensureActor(extension) {
  if (extension.id !== 'owner-menu@lemma.invalid') throw new Error('Unexpected owner-menu extension');
  if (owners.has(extension)) return;
  if (!owners.size) {
    try {
      ChromeUtils.registerWindowActor(ACTOR, {
        allFrames: true,
        matches: ['http://*/*', 'https://*/*'],
        child: {
          esModuleURI: 'resource://android/assets/lemma-owner-menu/menu_child.mjs',
          events: { contextmenu: { capture: true, mozSystemGroup: true }, pagehide: {} },
        },
      });
    } catch (error) {
      // A registration from an earlier extension version retains its own closer.
      // bindMedia can use that actor on the authenticated sender's document.
      if (error.name === 'NotSupportedError' && error.message.endsWith(`'${ACTOR}' actor is already registered.`)) return;
      throw error;
    }
  }
  const closer = {
    close() {
      if (owners.get(extension) !== closer) return;
      owners.delete(extension);
      if (!owners.size) ChromeUtils.unregisterWindowActor(ACTOR);
    },
  };
  owners.set(extension, closer);
  try { extension.callOnClose(closer); }
  catch (error) { closer.close(); throw error; }
}

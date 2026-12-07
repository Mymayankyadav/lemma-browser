// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { createContext, runInContext } from 'node:vm';

const source = (await readFile(new URL('../../secure-fill/web/native-renderer.sys.mjs', import.meta.url), 'utf8'))
  .replace('export function ', 'function ');

function parent() {
  const receipts = [];
  let observer;
  const context = createContext({
    Services: {
      uuid: { generateUUID: () => `{${randomUUID()}}` },
      obs: {
        addObserver(value, topic) { assert.equal(topic, 'ipc:content-shutdown'); observer = value; },
        removeObserver(value, topic) { assert.equal(value, observer); assert.equal(topic, 'ipc:content-shutdown'); observer = null; },
      },
    },
    ChromeUtils: { importESModule(path) {
      assert.equal(path, 'resource://gre/modules/Messaging.sys.mjs');
      return { EventDispatcher: { byName(name) {
        assert.equal(name, 'lemma.secure_fill');
        return { sendRequest: message => receipts.push(JSON.parse(JSON.stringify(message))) };
      } } };
    } },
  });
  runInContext(source, context);
  const registry = runInContext('createSecureRendererRegistry()', context);
  return { registry, receipts, exit: id => observer?.observe({}, 'ipc:content-shutdown', String(id)),
    otherEvent: id => observer?.observe({}, 'ipc:actor-destroyed', String(id)) };
}

test('the parent identifies the original retiring renderer after its public document has been replaced', () => {
  const { registry, receipts, exit, otherEvent } = parent();
  const old = registry.bind({ contentParentId: 41, osPid: 941 });
  const replacement = registry.bind({ contentParentId: 52, osPid: 952 });
  assert.notEqual(old, replacement);
  assert.equal(registry.bind({ contentParentId: 41, osPid: 941 }), old);
  otherEvent(41);
  exit(99);
  assert.deepEqual(receipts, []);
  exit(52);
  assert.deepEqual(receipts, [{ type: 'Lemma:SecureRendererRetiring', token: replacement, pid: 952 }]);
  exit(41);
  assert.deepEqual(receipts.at(-1), { type: 'Lemma:SecureRendererRetiring', token: old, pid: 941 });
  exit(41);
  assert.equal(receipts.length, 2);
  assert.equal(registry.bind({ contentParentId: 41, osPid: 941 }), null);
});

test('an already dead or unidentifiable process cannot mint a live fill capability', () => {
  const { registry, receipts, exit } = parent();
  exit(73);
  for (const contentParentId of [73, 0, -1, undefined, '73', Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(registry.bind({ contentParentId, osPid: 973 }), null);
  }
  for (const osPid of [0, -1, undefined, '981', 0x80000000]) assert.equal(registry.bind({ contentParentId: 81, osPid }), null);
  registry.bind({ contentParentId: 81, osPid: 981 });
  assert.equal(registry.bind({ contentParentId: 81, osPid: 982 }), null);
  registry.close();
  registry.close();
  exit(81);
  assert.deepEqual(receipts, []);
  assert.equal(registry.bind({ contentParentId: 82, osPid: 982 }), null);
});

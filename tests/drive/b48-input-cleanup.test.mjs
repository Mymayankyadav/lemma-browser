// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = [
  `Object.defineProperty(Element.prototype, 'openOrClosedShadowRoot', { get() { return this.shadowRoot; } });`,
  ...await Promise.all(['input-boundary.js', 'privacy.js', 'page-map.js', 'page-input.js'].map(
    file => readFile(new URL(file, root), 'utf8'),
  )),
];

test('a failed embedded hit stays fenced until its exact host ticket is cleared and stale clears cannot release a later gesture',
  { timeout: 30_000 }, async t => {
    const browser = await fixtureBrowser(t, {
      '/': '<!doctype html><button style="position:fixed;left:40px;top:40px;width:160px;height:42px">Verified control</button>',
      '/frame': `<!doctype html><button style="width:100%;height:80px">Frame control</button>
        <script>
          window.trustedEvents = [];
          for (const type of ['pointerdown','mousedown','click']) {
            window.addEventListener(type, event => { if (event.isTrusted) trustedEvents.push(type); }, true);
          }
        </script>`,
      '/other': '<!doctype html><button>Unrelated control</button>',
    }, scripts);
    await browser.load('/');
    const call = (name, args) => browser.evaluate(`lemmaPageInput.handle(${JSON.stringify(name)}, ${JSON.stringify(args)})`, true);
    const inert = id => browser.evaluate(`document.getElementById(${JSON.stringify(id)}).inert`);
    const frameEvents = () => browser.evaluate("document.getElementById('late').contentWindow.trustedEvents");
    async function validate(name) {
      const map = await browser.evaluate("lemmaPageMap.read({scope:'viewport'})", true);
      const target = map.elements.find(entry => entry.name === name);
      assert.ok(target, name);
      const prepared = await call('input-prepare', { action: 'click', ref: target.ref, snapshot: map.id });
      assert.ok(prepared?.eligible, name);
      const proof = await call('input-validate', { ticket: prepared.ticket });
      assert.ok(proof, name);
      return { ticket: prepared.ticket, proof };
    }
    async function tap({ rect: [left, top, right, bottom] }) {
      const point = { button: 'left', x: (left + right) / 2, y: (top + bottom) / 2, clickCount: 1 };
      await browser.command('Input.dispatchMouseEvent', { type: 'mousePressed', ...point });
      await browser.command('Input.dispatchMouseEvent', { type: 'mouseReleased', ...point });
    }
    const top = await validate('Verified control');
    await browser.evaluate(`new Promise(resolve => {
      const frame = document.createElement('iframe');
      frame.id = 'late'; frame.src = '/frame';
      frame.style.cssText = 'position:fixed;left:36px;top:30px;width:175px;height:110px;z-index:1;border:0';
      frame.onload = resolve;
      document.body.append(frame);
    })`);
    await tap(top.proof);
    assert.deepEqual(await frameEvents(), []);
    assert.equal(await inert('late'), true, 'the rejected gesture remains fenced for pending native release');
    await call('input-clear', { ticket: top.ticket + 1 });
    assert.equal(await inert('late'), true, 'a different ticket cannot retire the active fence');
    await call('input-clear', { ticket: top.ticket });
    assert.equal(await inert('late'), false, 'the native operation finally clears its exact ticket');
    await tap(top.proof);
    assert.deepEqual(await frameEvents(), ['pointerdown', 'mousedown', 'click'], 'owner input resumes after clear');
    await browser.evaluate(`document.getElementById('late').contentWindow.trustedEvents = [];
      new Promise(resolve => {
        const frame = document.createElement('iframe');
        frame.id = 'other'; frame.src = '/other';
        frame.style.cssText = 'position:fixed;left:300px;top:30px;width:175px;height:110px;border:0';
        frame.onload = resolve;
        document.body.append(frame);
      })`);
    const framed = await validate('Frame control');
    assert.notEqual(framed.ticket, top.ticket);
    assert.equal(await inert('other'), true);
    await call('input-clear', { ticket: top.ticket });
    assert.equal(await inert('other'), true, 'a delayed clear from the previous operation cannot release the next one');
    await tap(framed.proof);
    assert.deepEqual(await frameEvents(), ['pointerdown', 'mousedown', 'click']);
    assert.deepEqual(await call('input-effect', { ticket: framed.ticket }), { effective: true });
    assert.equal(await inert('other'), false, 'a completed verified click retires its embedded fence');
  });

// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { fixtureBrowser } from '../browser-fixture.mjs';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const scripts = await Promise.all(['privacy.js', 'page-map.js'].map(path => readFile(new URL(path, root), 'utf8')));
async function form(t) {
  const browser = await fixtureBrowser(t, { '/': `<!doctype html><form>
  <label>University <input id="university"></label>
  <label>Full name <input id="name" required value="FlowerName"></label>
  <label>Exam day / month / year <input id="exam" value="12 / 26 / 2026"></label>
  <label><input type="radio" name="course"> Full time</label>
  <label><input type="radio" name="course"> Part time</label>
  <label><input type="checkbox" checked id="ads"> Offers</label>
  <label>Password <input type="password" value="OrchidSensitive" id="pwd"></label>
  <label>Again <input type="password"></label>
  <label>Card <input id="card"></label>
  <label>PIN <input id="pin"></label>
  <label>Code <input autocomplete="one-time-code"></label>
  <label>Course <input id="course"></label>
  <label>Town <input id="town"></label>
  <button id="submit">Submit</button></form>` }, [
    'const browser = { dom: { openOrClosedShadowRoot: () => null } };', ...scripts,
  ]);
  await browser.load('/');
  return source => browser.evaluate(source, true);
}

test('eleven boxes in page order and no contents in the local form projection', async t => {
  const run = await form(t);
  const data = await run('lemmaPageMap.guideMap()');
  assert.equal(data.boxes.length, 11);
  assert.equal(data.boxes[0].label, 'University');
  assert.equal(data.boxes[2].reversed, true);
  assert.equal(data.boxes[4].checkedBefore, true);
  assert.equal(data.boxes.filter(box => box.kind === 'password').length, 1);
  assert.equal(data.boxes.slice(5, 9).every(box => box.secure), true);
  assert.doesNotMatch(JSON.stringify(data), /FlowerName|OrchidSensitive|2026/);
});

test('only the displayed ordinary input changes once, no submission or hidden words', async t => {
  const run = await form(t);
  const result = await run(`(() => {
    let sends = 0;
    document.forms[0].addEventListener('submit', e => { e.preventDefault(); ++sends; });
    function put(index, words, change) {
      const {ticket, boxes} = lemmaPageMap.guideMap();
      const request = {ticket, id: boxes[index].id, words, edit:'put'};
      change?.();
      const accepted = lemmaPageMap.guideStep('guide-edit', request);
      if (lemmaPageMap.guideStep('guide-edit', {...request, id:boxes.at(-1).id})) throw Error('replayed');
      return accepted?.applied === true;
    }
    const cases = [put(0, 'A\\u202eB'), put(5,'abc'), put(6,'abc'), put(7,'abc'), put(8,'abc'),
      put(0, 'Orchid'), put(10, 'Other', () => {
        const old = document.querySelector('#town');
        old.replaceWith(old.cloneNode());
      })];
    return [cases, sends, document.querySelector('#university').value, document.querySelector('#town').value];
  })()`);
  assert.deepEqual(result, [[false, false, false, false, false, true, false], 0, 'Orchid', '']);
});

test('thirty dates including leap days, ambiguous orders and future exams', async t => {
  const run = await form(t);
  const cases = await run(`(() => {
    const date = text => lemmaPageMap.guideDate(text, 'day/month/year', new Date(2026, 0, 1));
    return [Array.from({length: 30}, (_, i) => date('01/' + (i + 1) + '/2026')?.reversed),
      date('29/02/2024')?.reversed, date('29/02/2025'), date('02/01/2026')?.future, date('01/01/2026')?.future,
      date('12 / 26 / 2026')?.replacement];
  })()`);
  assert.deepEqual(cases, [Array.from({length: 30}, (_, i) => i >= 12), false, null, true, false, '26 / 12 / 2026']);
});

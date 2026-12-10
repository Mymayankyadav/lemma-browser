// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const root = new URL('../../guard-extension/pagemap/lemma-page-map/', import.meta.url);
const privacySource = await readFile(new URL('privacy.js', root), 'utf8');
const mapSource = await readFile(new URL('page-map.js', root), 'utf8');
class Node { static TEXT_NODE = 3; get ownerDocument() { return this.document; } }
class Element {}
const privacy = runInNewContext(privacySource + '\npagePrivacy', { Node, Element, URL });
// Layout and native visibility are the inputs here; the shipped flow/line
// redactor and privacy policy, including all cross-fragment masking, run intact.
const renderedRuns = runInNewContext(mapSource.slice(mapSource.indexOf('  function redacts('),
  mapSource.indexOf('  function* mappedItems(')) + '\nrenderedRuns;', {
  Node, pagePrivacy: privacy, nativeInputValue: node => node.value,
  visiblePageRect: node => node.rectangle,
  textFlow: node => node.parentNode, parentOf: node => node.parentNode,
});

function row(values, top = 0) {
  const parent = { parentNode: null };
  return values.map((value, index) => {
    const node = new Node();
    Object.assign(node, { nodeType: typeof value === 'string' ? 1 : 3, localName: 'input', type: 'search',
      value: typeof value === 'string' ? value : undefined, data: typeof value === 'string' ? undefined : value.text,
      parentNode: parent, document: { defaultView: { getComputedStyle: () => ({ display: 'inline-block' }) } } });
    node.rectangle = [index * 200, top, index * 200 + 180, top + 32];
    // scan() supplies pageRect for text nodes only, never for an input element.
    return { node, frames: [], sensitive: false, ...(node.nodeType === 3 && { pageRect: node.rectangle }) };
  });
}

test('search values sharing a known credential are masked together', () => {
  const nodes = row(['482', '915']);
  const runs = renderedRuns(nodes, ['482915']);
  for (const { node } of nodes) assert.equal(runs.byNode.get(node)?.masked, true);
});

test('search values forming a card number are masked without a discovered secret', () => {
  const nodes = row(['4111', '111111111111']);
  const runs = renderedRuns(nodes, []);
  for (const { node } of nodes) assert.equal(runs.byNode.get(node)?.masked, true);
});

test('search and text fragments share masking while an ordinary row remains public', () => {
  const privateRow = row([{ text: '482' }, '915']);
  const publicRow = row(['Library books'], 64);
  const runs = renderedRuns([...privateRow, ...publicRow], ['482915']);
  for (const { node } of privateRow) assert.equal(runs.byNode.get(node)?.masked, true);
  assert.equal(runs.byNode.get(publicRow[0].node)?.masked, false);
});

test('an individually private query does not mask an unrelated neighboring query', () => {
  const nodes = row(['Find PrivateQuery', 'Library books']);
  const runs = renderedRuns(nodes, ['PrivateQuery']);
  assert.equal(runs.byNode.get(nodes[0].node)?.masked, true);
  assert.equal(runs.byNode.get(nodes[1].node)?.masked, false);
});

test('partial individual masks cannot hide a second credential split across search values', () => {
  const nodes = row(['PrivateEcho482', '915PrivateEcho']);
  const runs = renderedRuns(nodes, ['PrivateEcho', '482915']);
  for (const { node } of nodes) assert.equal(runs.byNode.get(node)?.joinedMask, true);
});

test('a search value without mapped geometry has no publishable run', () => {
  const nodes = row(['Library books']);
  nodes[0].node.rectangle = null;
  assert.equal(renderedRuns(nodes, []).byNode.has(nodes[0].node), false);
});

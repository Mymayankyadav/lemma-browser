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

function row(values, top = 0, gap = 20) {
  const parent = { parentNode: null };
  return values.map((value, index) => {
    const node = new Node();
    Object.assign(node, { nodeType: typeof value === 'string' ? 1 : 3, localName: 'input', type: 'search',
      value: typeof value === 'string' ? value : undefined, data: typeof value === 'string' ? undefined : value.text,
      parentNode: parent, document: { defaultView: { getComputedStyle: () => ({ display: 'inline-block' }) } } });
    node.rectangle = [index * (180 + gap), top, index * (180 + gap) + 180, top + 32];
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
  const nodes = row(['Find PrivateQuery', 'Library books'], 0, 4);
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

test('a native value footprint must fit its hard-clipping ancestor in full', () => {
  const section = (first, next) => mapSource.slice(mapSource.indexOf('  function ' + first + '('),
    mapSource.indexOf('  function ' + next + '('));
  const root = { nodeType: 1, parentElement: null, clientWidth: 1000, clientHeight: 1000,
    scrollWidth: 1000, scrollHeight: 1000 };
  const clipper = { nodeType: 1, parentElement: root, width: 4,
    getBoundingClientRect() { return { left: 0, top: 0, right: this.width, bottom: 32 }; } };
  const input = { nodeType: 1, parentElement: clipper };
  const baseStyle = { position: 'static', display: 'block', contain: 'none', containerType: 'normal',
    contentVisibility: 'visible', overflowX: 'visible', overflowY: 'visible', direction: 'ltr', writingMode: 'horizontal-tb' };
  const document = { documentElement: root, scrollingElement: root, defaultView: {
    visualViewport: { offsetLeft: 0, offsetTop: 0, width: 1000, height: 1000 }, scrollX: 0, scrollY: 0,
    getComputedStyle: node => ({ ...baseStyle, ...(node === clipper && { overflowX: 'hidden' }) }),
  } };
  const footprint = runInNewContext(section('clipOverflow', 'simpleCoordinates') +
    section('scrollFootprint', 'documentFootprint') + section('documentFootprint', 'visiblePageRect') + '\ndocumentFootprint;', {
    Node: { TEXT_NODE: 3, ELEMENT_NODE: 1 }, parentOf: node => node.parentElement,
    pagePrivacy: { ownerDocument: () => document, shadowTree: () => null }, containsPaint: () => false,
    innerBorderBox: (_style, rect) => [...rect], simpleCoordinates: () => true,
    intersect: (a, b) => {
      const result = [Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3])];
      return result[2] > result[0] && result[3] > result[1] ? result : null;
    },
  });
  assert.equal(footprint(input, [0, 0, 180, 32], true), null);
  assert.deepEqual(Array.from(footprint(input, [0, 0, 180, 32], false)), [0, 0, 4, 32]);
  clipper.width = 180;
  assert.deepEqual(Array.from(footprint(input, [0, 0, 180, 32], true)), [0, 0, 180, 32]);
});

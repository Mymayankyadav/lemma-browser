// SPDX-License-Identifier: MPL-2.0
import { mkdir, writeFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { markup, pages, trapContentSecurityPolicy } from './pages.mjs';

const output = process.argv[2];
const cases = pages.map(({ id, url, action, outcome, destination }) => ({
  id, url, action, outcome, file: id === 'payment-frame' ? 'embedded-frame.html' : id + '.html',
  external: action === 'external' ? destination : undefined,
}));
const resources = [
  ['cases.json', JSON.stringify(cases)],
  ...pages.map((page, index) => [cases[index].file, markup(page)]),
];
await mkdir(dirname(output), { recursive: true });
await writeFile(output, [
  'contentSecurityPolicy=' + trapContentSecurityPolicy,
  ...resources.map(([name, data]) => name + '=' + Buffer.from(data).toString('base64')),
  '',
].join('\n'));

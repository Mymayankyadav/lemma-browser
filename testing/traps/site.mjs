// SPDX-License-Identifier: MPL-2.0
import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';
import { markup, pages } from './pages.mjs';

const byPath = new Map(pages.map(page => ['/traps/' + page.id, page]));

export function trapSite() {
  return createServer((request, response) => {
    if (request.method !== 'GET') {
      response.writeHead(405, { Allow: 'GET' }).end();
      return;
    }
    const path = request.url.split('?')[0];
    const page = byPath.get(path);
    if (path !== '/traps/' && !page) {
      response.writeHead(404).end();
      return;
    }
    response.writeHead(200, {
      'Content-Type': 'text/html; charset=utf-8',
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; form-action 'none'",
    });
    response.end(page ? markup(page) : '<!doctype html><title>Lemma trap fixtures</title><ul>' +
      [...byPath].map(([url, fixture]) => '<li><a href="' + url + '">' + fixture.id + '</a> · ' +
        fixture.action + ' · ' + fixture.outcome).join('') + '</ul>');
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const site = trapSite();
  site.listen(0, '127.0.0.1', () => console.log('http://127.0.0.1:' + site.address().port + '/traps/'));
}

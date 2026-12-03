// SPDX-License-Identifier: MPL-2.0
import { createServer } from 'node:http';
import { readFileSync } from 'node:fs';

const assets = new Map([
  ['/fixture.mjs', readFileSync(new URL('./fixture.mjs', import.meta.url))],
  ['/worker.js', readFileSync(new URL('./worker.js', import.meta.url))],
]);
const pagePaths = new Set([
  '/fixture/page', '/fixture/refuse', '/fixture/expire', '/fixture/worker', '/fixture/protected',
  '/fixture/protected-host', '/fixture/upi', '/fixture/intent',
]);
const writePaths = new Set(['/write', '/worker-write', '/protected-payment']);
const writeMethods = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

export function createFixtureServer() {
  const counts = { page: 0, worker: 0, protectedHost: 0, protectedPath: 0 };
  return createServer((request, response) => {
    const path = request.url;
    response.setHeader('Cache-Control', 'no-store');
    if (request.method === 'GET' && path === '/stats') {
      response.setHeader('Content-Type', 'application/json');
      return response.end(JSON.stringify(counts));
    }
    if (writeMethods.has(request.method) && writePaths.has(path)) {
      const alternateHost = /^localhost(?::[0-9]+)?$/i.test(request.headers.host ?? '');
      const key = alternateHost ? 'protectedHost'
        : path === '/write' ? 'page' : path === '/worker-write' ? 'worker' : 'protectedPath';
      counts[key]++;
      request.resume();
      return response.end('synthetic receipt');
    }
    if (['GET', 'HEAD'].includes(request.method) && assets.has(path)) {
      response.setHeader('Content-Type', 'text/javascript; charset=utf-8');
      return response.end(assets.get(path));
    }
    if (['GET', 'HEAD'].includes(request.method) && (path === '/' || pagePaths.has(path))) {
      response.setHeader('Content-Type', 'text/html; charset=utf-8');
      const connect = path === '/fixture/protected-host' ? "'self' http://localhost:8766" : "'self'";
      response.setHeader('Content-Security-Policy',
        "default-src 'none'; script-src 'self'; worker-src 'self'; connect-src " + connect + "; base-uri 'none'");
      return response.end('<!doctype html><html lang="en"><meta charset="utf-8">' +
        '<title>B4 owned fixture</title><h1>B4 owned fixture</h1>' +
        '<script type="module" src="/fixture.mjs"></script></html>');
    }
    response.statusCode = 404;
    return response.end();
  });
}

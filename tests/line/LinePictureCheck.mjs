// SPDX-License-Identifier: MPL-2.0
// Standalone local comparison, independent of Android CI. Usage:
// node tests/line/LinePictureCheck.mjs <folder> <screen> [<screen> ...]
// The folder contains boxes/<screen>.json, pic/<screen>[-night].webp,
// and captures/<screen>[-night].png. Only synthetic fixtures may be captured.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import { evaluateFixture } from '../../testing/chromium-fixture.mjs';

export function compare(width, height, reference, candidate, masks) {
  const covered = new Uint8Array(width * height);
  for (const [x, y, w, h, hide = 1] of masks) {
    const left = Math.max(0, Math.floor(x * 2));
    const right = Math.min(width, Math.ceil((x + w) * 2));
    if (left >= right) continue;
    for (let row = Math.max(0, Math.floor(y * 2)); row < Math.min(height, Math.ceil((y + h) * 2)); row++) {
      covered.fill(hide, left + width * row, right + width * row);
    }
  }
  let counted = 0, different = 0;
  for (let i = 0; i < covered.length; i++) {
    if (covered[i]) continue;
    counted++;
    for (let channel = 0; channel < 4; channel++) {
      const p = 4 * i + channel;
      if (Math.abs(reference[p] - candidate[p]) > 24) { different++; break; }
    }
  }
  return { counted, different, passed: counted > 0 && different * 100 <= counted };
}

async function inspect(data, calculate) {
  const pixels = await Promise.all(data.images.map(async url => {
    const image = new Image();
    image.src = url;
    await image.decode();
    if (image.width !== data.width || image.height !== data.height) throw Error('Unexpected image size');
    const canvas = document.createElement('canvas');
    canvas.width = data.width;
    canvas.height = data.height;
    const ctx = canvas.getContext('2d');
    ctx.drawImage(image, 0, 0);
    return ctx.getImageData(0, 0, image.width, image.height).data;
  }));
  return calculate(data.width, data.height, pixels[0], pixels[1], data.masks);
}

export class LinePictureCheck {
  constructor(folder) {
    this.folder = resolve(folder);
  }

  async run(screen, night) {
    assert.match(screen, /^[a-z0-9-]+$/);
    const id = screen + (night ? '-night' : '');
    const { boxes, size } = JSON.parse(await readFile(join(this.folder, 'boxes', screen + '.json'), 'utf8'));
    // A site's viewport may extend underneath the browser. Later opaque chrome reveals
    // those pixels for comparison again, before masking its own text.
    const masks = boxes.filter(b => ['words', 'phone', 'site'].includes(b.kind) ||
      (b.kind === 'fill' && b.fill && b.opacity == null && b.fill !== 'scrim'))
      .map(({ x, y, w, h, kind }) => [x, y, w, h, kind === 'fill' ? 0 : 1]);
    const images = [
      'data:image/webp;base64,' + await readFile(join(this.folder, 'pic', id + '.webp'), 'base64'),
      'data:image/png;base64,' + await readFile(join(this.folder, 'captures', id + '.png'), 'base64'),
    ];
    const data = JSON.stringify({ width: size[0] * 2, height: size[1] * 2, images, masks });
    const result = await evaluateFixture('(' + inspect.toString() + ')(' + data + ',' + compare.toString() + ')');
    assert.ok(result.passed, id + ' failed ' + JSON.stringify(result));
    return result;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [, , folder, ...screens] = process.argv;
  assert.ok(folder && screens.length > 0, 'Supply the local fixture folder and screen names');
  const check = new LinePictureCheck(folder);
  for (const screen of screens) for (const night of [false, true]) {
    console.log(screen, night ? 'night' : 'day', await check.run(screen, night));
  }
}

// SPDX-License-Identifier: MPL-2.0
// Pages with a picture that did not arrive, for the page map's Node and Gecko tests.
const missing = '/missing.png';
const sentence = 'Boats at the north pier in the evening, seen from the harbour wall';

// Chromium's own style sheet clips images. Gecko's does not, so the pages say it.
const picturePage = (picture, style = '') => `<!doctype html><html lang="en"><meta charset="utf-8">
  <title>Harbour desk</title><style>body { background:#fff; color:#123 } img { overflow:visible } ${style}</style>
  <h1>Harbour desk</h1><p>Row above</p>${picture}<p>Row below</p>
  <a href="/tides">Tide table</a> <button type="button">Go on</button></html>`;
const img = (alt = 'Boats', attributes = '') =>
  `<img id="picture" src="${missing}"${alt === null ? '' : ` alt="${alt}"`} ${attributes}>`;

export const labels = ['Harbour desk', 'Row above', 'Row below', 'Tide table', 'Go on'];
// A native button can prove its own face, so its caption stays readable on an unproved page.
export const provedLabels = labels.slice(0, -1);

// Nothing restyles the replacement text, and it stays inside the picture's own box.
export const containedPictures = {
  'in a paragraph': picturePage(`<p>Before ${img()} after</p>`),
  'in a link': picturePage(`<p><a href="/home">${img('Harbour Line')}</a></p>`),
  'without replacement text': picturePage(`<p>${img(null)}</p>`),
  'with empty replacement text': picturePage(`<p>${img('')}</p>`),
  'with a declared size': picturePage(`<p>${img('Boats', 'width="120" height="60"')}</p>`),
  'with a long replacement text': picturePage(`<p>${img(sentence)}</p>`),
  'as a block': picturePage(img(sentence), 'img { display:block; max-width:100% }'),
  'as a roomy block': picturePage(img(), 'img { display:block; width:200px; height:90px }'),
  'in a table cell': picturePage(`<table><tr><td>${img()}</td><td>Berth 4</td></tr></table>`),
  'in right-to-left text': picturePage(`<p dir="rtl">${img('مراكب في الميناء', 'dir="rtl"')}</p>`),
  'in a link beside a font of the page': picturePage(`<p><a href="/home">${img('Harbour Line')}</a></p>`,
    '@font-face { font-family:Pier; src:local("DejaVu Sans") } h1 { font-family:Pier }'),
  'in a clipped box': picturePage(`<div style="overflow:hidden;height:40px">${img()}</div>`),
};

// The replacement text can be painted outside the picture's own box, or the page map cannot rule it out.
const restyled = style => picturePage(img(), `img::before { ${style} }`);
const paragraph = style => picturePage(`<p id="line">Before ${img()} after</p>`, style);
export const unprovedPictures = {
  'moved': restyled('position:absolute; left:0; top:0; width:300px; height:200px; background:#fff'),
  'shadow': restyled('text-shadow:0 60px 0 red'),
  'margin': restyled('margin-left:-200px'),
  'relative': restyled('position:relative; top:-30px'),
  'transform': restyled('display:inline-block; transform:translateY(-30px)'),
  'box': picturePage(img(sentence), 'img { display:block; width:80px; height:40px }'),
  'narrow box': picturePage(img('Harbourmastersoffice'), 'img { display:block; width:40px; height:90px }'),
  'indent': picturePage(img(), 'img { display:block; width:300px; height:40px; text-indent:-200px }'),
  'line height': picturePage(img(), 'img { line-height:0 }'),
  'spacing': picturePage(img('Lo go'), 'img { word-spacing:-90px }'),
  'own box': restyled('display:block'),
  'alignment': restyled('vertical-align:90px'),
  'font size': restyled('font-size:60px'),
  'font family': restyled('font-family:sans-serif'),
  'emphasis': restyled('text-emphasis:filled'),
  'decoration': restyled('text-decoration:underline 30px'),
  'background': restyled('background:#fff; padding:60px'),
  'background image': restyled('background:linear-gradient(#fff, #fff); padding:60px'),
  'border': restyled('border:40px solid #fff'),
  'border image': restyled('border-image:linear-gradient(#fff, #fff) 30 / 20px / 60px'),
  'outline': restyled('outline:30px solid #fff'),
  'row of boxes': picturePage(img('Boats'), 'img { display:flex; width:80px; height:60px }'),
  'table box': picturePage(img('Boats'), 'img { display:table; width:80px; height:60px }'),
  'block alignment': picturePage(img('Boats'), 'img { display:block; width:80px; height:60px; align-content:end }'),
  'line decoration': paragraph('#line { text-decoration:underline; text-underline-offset:60px }'),
  'line decoration below': paragraph('#line { text-decoration:underline; text-underline-position:under }'),
  'wavy line decoration': paragraph('#line { text-decoration:underline wavy }'),
  'line decoration of a larger font': picturePage(`<div style="font-size:90px; text-decoration:underline">
    <span style="font-size:16px">${img()}</span></div>`),
  'line decoration in a font of the page': paragraph(`@font-face { font-family:Pier; src:local("DejaVu Sans") }
    #line { font-family:Pier, sans-serif; text-decoration:underline } img { font-family:sans-serif }`),
  'line decoration under text in a font of the page': paragraph(`@font-face { font-family:Pier; src:local("DejaVu Sans") }
    #line { font-family:sans-serif; text-decoration:underline } img { font-family:Pier, sans-serif }`),
  'line decoration in a quoted font of the page': paragraph(`@font-face { font-family:"Pier \\"4"; src:local("DejaVu Sans") }
    #line { font-family:"Pier \\"4", sans-serif; text-decoration:underline }`),
  'first line': paragraph('#line::first-line { font-size:60px }'),
  'first line height': picturePage(img(), 'img { display:block; width:200px; height:60px } img::first-line { line-height:0 }'),
  'first line shadow': paragraph('#line::first-line { text-shadow:0 60px 0 red }'),
  'first letter': paragraph('#line::first-letter { float:left }'),
  'stacked marks': picturePage(img('o' + '\u0323'.repeat(8))),
  'font features': picturePage(img(), 'img { font-feature-settings:"sups" }'),
  'waiting': picturePage(`<div style="height:9000px"></div>${img('Boats', 'loading="lazy"')}`),
};

const schemePage = (head = '', body = '', root = '') => `<!doctype html><html lang="en"${root}><meta charset="utf-8">
  <title>Harbour desk</title>${head}<h1>Harbour desk</h1><p>Row above</p>${body}</html>`;
const meta = content => `<meta name="color-scheme" content="${content}">`;

// Whether dark mode leaves the page's own canvas white. `null` as the second
// value marks a page that the rule leaves unproved although it stays white.
export const darkPages = {
  'no declaration': [schemePage(), true],
  'media rule with a background': [schemePage(`<style>@media (prefers-color-scheme:dark) {
    body { background:#123; color:#eee } }</style>`), true],
  'scheme on the body only': [schemePage('<style>body { color-scheme:dark }</style>'), true],
  'light style': [schemePage('<style>html { color-scheme:light }</style>'), true],
  'meta element': [schemePage(meta('dark light')), false],
  'meta element, dark only': [schemePage(meta('dark')), false],
  'meta element in the body': [schemePage('', meta('dark light')), false],
  'meta element under a normal style': [schemePage(meta('dark light') + '<style>html { color-scheme:normal }</style>'), false],
  'meta element, light only': [schemePage(meta('light')), null],
  'dark style': [schemePage('<style>html { color-scheme:dark }</style>'), false],
  'dark style with a text color': [schemePage('<style>html { color-scheme:dark } body { color:#123 }</style>'), false],
  'light and dark style': [schemePage('<style>html { color-scheme:light dark }</style>'), false],
  'dark style in a media rule': [schemePage(`<style>@media (prefers-color-scheme:dark) {
    html { color-scheme:dark } }</style>`), false],
};

// Three frames in a light page: one shares its scheme, one sets its own with a
// style, one with a meta element. A fourth has an element with another scheme.
export const framePages = {
  'page': `<!doctype html><html lang="en"><meta charset="utf-8"><style>body { background:#fff }</style><h1>Harbour desk</h1>
    <iframe src="shared" width="300" height="70"></iframe><iframe src="own" width="300" height="70"></iframe>
    <iframe src="declared" width="300" height="70"></iframe>
    <iframe src="shared" width="300" height="70" style="color-scheme:dark"></iframe></html>`,
  'shared': '<!doctype html><meta charset="utf-8"><p>Shared scheme</p>',
  'own': '<!doctype html><meta charset="utf-8"><style>html { color-scheme:dark } body { color:#1c1b22 }</style><p>Own scheme</p>',
  'declared': `<!doctype html><meta charset="utf-8">${meta('dark')}<style>body { color:#1c1b22 }</style><p>Declared scheme</p>`,
};

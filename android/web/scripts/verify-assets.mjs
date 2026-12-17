import { readdirSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import assert from 'node:assert/strict';
// The phone serves only these three bundled files, not arbitrary paths.
const dir = resolve(process.env.REELER_WEB_OUT || '../app/build/generated/reelerWebAssets/web');
assert.deepEqual(readdirSync(dir).sort(), ['app.js', 'index.html', 'style.css']);
for (const file of ['app.js', 'index.html', 'style.css']) assert.ok(statSync(resolve(dir, file)).size > 0);
const html = readFileSync(resolve(dir, 'index.html'), 'utf8');
assert.match(html, /src="\/app\.js"/);
assert.match(html, /href="\/style\.css"/);
const css = readFileSync(resolve(dir, 'style.css'), 'utf8');
for (const selector of ['.panel-section', '.field-input', '.button-dark', '.page-theme-black'])
  assert.ok(css.includes(selector), 'Missing upstream style: ' + selector);
console.log('Verified self-contained upstream MRR frontend assets.');

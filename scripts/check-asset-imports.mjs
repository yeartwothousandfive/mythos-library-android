#!/usr/bin/env node
// Verifies every relative ES module import inside bundled WebView assets resolves to a file
// that is actually packaged under app/src/main/assets. Catches broken vendored imports
// (e.g. paths copied from the web app) before they ship as runtime "Failed to fetch module" errors.
//
// Lazy imports for formats the app never hands to foliate-js (pdf/fb2/tts) are allow-listed.
import { readdirSync, readFileSync, existsSync, statSync } from 'node:fs';
import { join, dirname, resolve, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const assetsDir = join(root, 'app', 'src', 'main', 'assets');
const OPTIONAL = new Set(['foliate-js/pdf.js', 'foliate-js/fb2.js', 'foliate-js/tts.js']);

const walk = (dir) => readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    return statSync(p).isDirectory() ? walk(p) : [p];
});

const importRe = /(?:^|[\s;])(?:import|export)\s[^'"]*?from\s*['"]([^'"]+)['"]|(?:^|[\s;])import\s*['"]([^'"]+)['"]|import\(\s*['"]([^'"]+)['"]\s*\)/gm;
const problems = [];

for (const file of walk(assetsDir).filter((f) => /\.(m?js|html)$/.test(f))) {
    const src = readFileSync(file, 'utf8');
    for (const m of src.matchAll(importRe)) {
        const spec = m[1] ?? m[2] ?? m[3];
        if (!spec || !spec.startsWith('.')) continue;
        const target = resolve(dirname(file), spec);
        const rel = relative(assetsDir, target).split(sep).join('/');
        if (rel.startsWith('..')) {
            problems.push(`${relative(root, file)}: '${spec}' escapes the assets directory`);
        } else if (!existsSync(target) && !OPTIONAL.has(rel)) {
            problems.push(`${relative(root, file)}: '${spec}' -> assets/${rel} is missing`);
        }
    }
}

if (problems.length) {
    console.error('Broken WebView asset imports:\n  ' + problems.join('\n  '));
    process.exit(1);
}
console.log('All WebView asset imports resolve.');

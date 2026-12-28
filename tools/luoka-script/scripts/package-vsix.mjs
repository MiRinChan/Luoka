#!/usr/bin/env node
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { buildZipBuffer } = require('../out/packager.js');

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '..');
const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'));

const includePaths = [
  'package.json',
  'README.md',
  'API.md',
  'luoka.pyi',
  'examples',
  'scripts/script.mjs',
  'media',
  'schemas',
  'out',
  'bin/luoka_studio_runner',
];

const entries = [];

function addPath(rel) {
  const abs = path.join(root, rel);
  if (!fs.existsSync(abs)) {
    throw new Error(`Missing build artifact: ${rel} (run scripts/build.sh first)`);
  }
  const st = fs.statSync(abs);
  if (st.isDirectory()) {
    for (const name of fs.readdirSync(abs).sort()) {
      addPath(`${rel}/${name}`);
    }
  } else if (st.isFile()) {
    entries.push({
      relPath: `extension/${rel}`,
      data: fs.readFileSync(abs),
    });
  }
}

for (const rel of includePaths) addPath(rel);

for (const [file, name] of [['LICENSE', 'GPL-3.0'], ['third_party/pocketpy/LICENSE', 'PocketPy']]) {
  entries.push({ relPath: `extension/licenses/${name}.txt`, data: fs.readFileSync(path.resolve(root, '../..', file)) });
}

const contentTypes = `<?xml version="1.0" encoding="utf-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension=".txt" ContentType="text/plain"/>
  <Default Extension=".pyi" ContentType="text/plain"/>
  <Default Extension=".py" ContentType="text/plain"/>
  <Default Extension=".mjs" ContentType="application/javascript"/>
  <Default Extension=".json" ContentType="application/json"/>
  <Default Extension=".js" ContentType="application/javascript"/>
  <Default Extension=".map" ContentType="application/json"/>
  <Default Extension=".svg" ContentType="image/svg+xml"/>
  <Default Extension=".md" ContentType="text/markdown"/>
  <Default Extension=".vsixmanifest" ContentType="text/xml"/>
  <Override PartName="/extension/bin/luoka_studio_runner" ContentType="application/octet-stream"/>
</Types>
`;

const vsixManifest = `<?xml version="1.0" encoding="utf-8"?>
<PackageManifest Version="2.0.0" xmlns="http://schemas.microsoft.com/developer/vsx-schema/2011" xmlns:d="http://schemas.microsoft.com/developer/vsx-schema-design/2011">
  <Metadata>
    <Identity Language="en-US" Id="${pkg.name}" Version="${pkg.version}" Publisher="${pkg.publisher}"/>
    <DisplayName>${pkg.displayName}</DisplayName>
    <Description xml:space="preserve">${pkg.description}</Description>
    <Tags>${(pkg.keywords || []).join(',')}</Tags>
    <Categories>${(pkg.categories || []).join(',')}</Categories>
    <GalleryFlags>Public</GalleryFlags>
  </Metadata>
  <Installation>
    <InstallationTarget Id="Microsoft.VisualStudio.Code"/>
  </Installation>
  <Dependencies/>
  <Assets>
    <Asset Type="Microsoft.VisualStudio.Code.Manifest" Path="extension/package.json" Addressable="true"/>
    <Asset Type="Microsoft.VisualStudio.Services.Content.Details" Path="extension/README.md" Addressable="true"/>
  </Assets>
</PackageManifest>
`;

const allEntries = [
  { relPath: '[Content_Types].xml', data: Buffer.from(contentTypes, 'utf8') },
  { relPath: 'extension.vsixmanifest', data: Buffer.from(vsixManifest, 'utf8') },
  ...entries,
];

const zipBuf = buildZipBuffer(allEntries);
const outPath = path.join(root, `${pkg.name}-${pkg.version}.vsix`);
fs.writeFileSync(outPath, zipBuf);
console.log(`Packaged VSIX: ${outPath} (${(zipBuf.length / 1024).toFixed(1)} KiB, ${allEntries.length} files)`);

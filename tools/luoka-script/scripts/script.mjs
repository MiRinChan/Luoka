import fs from 'node:fs';
import path from 'node:path';
import { packageScriptDirectory } from '../out/packager.js';

const [action, dir, destination, ...rest] = process.argv.slice(2);
if (!dir || rest.length || !(action === 'check' && !destination || action === 'pack' && destination?.endsWith('.zip'))) {
  console.error('Usage: node scripts/script.mjs check DIR | pack DIR OUTPUT.zip');
  process.exit(2);
}
const result = packageScriptDirectory(dir);
for (const d of result.diagnostics) console.error(d.level, d.code, d.file ?? '', d.message);
if (!result.ok || !result.zipBuffer) process.exit(1);
if (destination) {
  try {
    fs.writeFileSync(destination, result.zipBuffer, { flag: 'wx' });
  } catch (error) {
    console.error(error.message);
    process.exit(1);
  }
}
console.log(JSON.stringify({
  id: result.manifest.id,
  files: result.fileCount,
  compressedBytes: result.compressedBytes,
  uncompressedBytes: result.uncompressedBytes,
  output: destination ? path.resolve(destination) : null,
}));

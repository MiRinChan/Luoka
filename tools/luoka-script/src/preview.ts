import { DirectoryInspection, SCRIPT_LIMITS, ScriptManifest, validateManifestText } from './manifest';

export interface PreviewSource {
  manifest: ScriptManifest;
  python: Map<string, Buffer>;
  drafts: Map<string, string>;
  hasDrafts: boolean;
}

// The file list comes from the last inspection. Ignore unrelated editor buffers.
export function previewSource(inspection: DirectoryInspection, drafts: ReadonlyMap<string, string>): PreviewSource {
  const python = new Map<string, Buffer>();
  const overrides = new Map<string, string>();
  let bytes = 0;
  for (const { relPath, data } of inspection.files) {
    if (!relPath.endsWith('.py')) continue;
    const draft = drafts.get(relPath);
    const source = draft === undefined ? data : Buffer.from(draft);
    if (source.length > SCRIPT_LIMITS.MAX_PYTHON_SOURCE_BYTES || source.includes(0)) {
      throw new Error(`Invalid Python source in ${relPath}. Check for NUL bytes or files over 2 MiB.`);
    }
    bytes += source.length;
    if (bytes > SCRIPT_LIMITS.MAX_UNCOMPRESSED_BYTES) throw new Error('Python sources exceed the 4 MiB package limit.');
    if (draft !== undefined) overrides.set(relPath, draft);
    python.set(relPath, source);
  }
  const text = drafts.get('manifest.json');
  const result = text === undefined ? inspection :
    validateManifestText(text, new Set(inspection.files.map(file => file.relPath)));
  if (!result.manifest) {
    throw new Error(result.diagnostics.find(d => d.level === 'error')?.message ?? 'Invalid manifest.json');
  }
  return { manifest: result.manifest, python, drafts: overrides, hasDrafts: text !== undefined || overrides.size > 0 };
}

// Auto Save can follow an already rendered edit. Do not run the same hooks twice.
export function samePreview(a: PreviewSource | null, b: PreviewSource): boolean {
  if (!a || a.python.size !== b.python.size || JSON.stringify(a.manifest) !== JSON.stringify(b.manifest)) return false;
  for (const [name, content] of b.python) {
    if (!a.python.get(name)?.equals(content)) return false;
  }
  return true;
}

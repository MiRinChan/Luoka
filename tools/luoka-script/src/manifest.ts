import * as fs from 'fs';
import * as path from 'path';

export const SCRIPT_LIMITS = {
  MAX_ZIP_BYTES: 1024 * 1024,
  MAX_UNCOMPRESSED_BYTES: 4 * 1024 * 1024,
  MAX_PYTHON_SOURCE_BYTES: 2 * 1024 * 1024,
  MAX_ENTRY_COUNT: 128,
  SUPPORTED_MANIFEST_VERSION: 1,
  CURRENT_LUOKA_API: 1,
} as const;

export const KNOWN_TRIGGERS = ['onStart', 'onUnlock', 'onBoot', 'background'] as const;
export type KnownTrigger = (typeof KNOWN_TRIGGERS)[number];

export interface ScriptManifest {
  manifest_version: number;
  id: string;
  name: string;
  version: string;
  description: string;
  author: string;
  entry: string;
  icon: string | null;
  min_luoka_api: number;
  triggers: string[];
}

export interface PackageFileEntry {
  relPath: string;
  data: Buffer;
}

export interface ValidationDiagnostic {
  level: 'error' | 'warning';
  code: string;
  message: string;
  file?: string;
}

export interface DirectoryInspection {
  ok: boolean;
  scriptDir: string;
  manifest: ScriptManifest | null;
  files: PackageFileEntry[];
  uncompressedBytes: number;
  diagnostics: ValidationDiagnostic[];
}

const ID_REGEX = /^[a-zA-Z0-9][a-zA-Z0-9._-]{1,127}$/;
const IGNORED_NAMES = new Set([
  '.git',
  '.gitignore',
  '.DS_Store',
  '__pycache__',
  '.pytest_cache',
  'node_modules',
  '.vscode',
  '.luoka-studio',
  '.luoka-script',
]);

export function validId(id: string): boolean {
  return ID_REGEX.test(id) && !id.includes('..');
}

export function safePath(relPath: string): boolean {
  if (
    !relPath ||
    relPath.includes('\\') ||
    relPath.includes('\u0000') ||
    relPath.startsWith('/') ||
    relPath.endsWith('/')
  ) {
    return false;
  }
  const parts = relPath.split('/');
  if (parts.length - 1 >= 128) return false;
  return parts.every((part) => part.length > 0 && part !== '.' && part !== '..');
}

export function validateManifestText(
  text: string,
  presentFiles?: ReadonlySet<string>,
): { manifest: ScriptManifest | null; diagnostics: ValidationDiagnostic[] } {
  const diagnostics: ValidationDiagnostic[] = [];
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch (err) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_JSON',
      file: 'manifest.json',
      message: `manifest.json is not valid JSON: ${err instanceof Error ? err.message : String(err)}`,
    });
    return { manifest: null, diagnostics };
  }
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_MANIFEST',
      file: 'manifest.json',
      message: 'manifest.json root must be a JSON object',
    });
    return { manifest: null, diagnostics };
  }
  const obj = raw as Record<string, unknown>;

  const manifestVersion = obj['manifest_version'];
  if (typeof manifestVersion !== 'number' || !Number.isInteger(manifestVersion)) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_MANIFEST',
      file: 'manifest.json',
      message: 'manifest_version must be integer 1',
    });
  } else if (manifestVersion !== SCRIPT_LIMITS.SUPPORTED_MANIFEST_VERSION) {
    diagnostics.push({
      level: 'error',
      code: 'UNSUPPORTED_VERSION',
      file: 'manifest.json',
      message: `Unsupported manifest_version ${manifestVersion} (expected ${SCRIPT_LIMITS.SUPPORTED_MANIFEST_VERSION})`,
    });
  }

  const minApiRaw = 'min_luoka_api' in obj ? obj['min_luoka_api'] : 1;
  let minLuokaApi = 1;
  if (typeof minApiRaw !== 'number' || !Number.isInteger(minApiRaw) || minApiRaw < 1) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_MANIFEST',
      file: 'manifest.json',
      message: 'min_luoka_api must be an integer >= 1',
    });
  } else if (minApiRaw > SCRIPT_LIMITS.CURRENT_LUOKA_API) {
    diagnostics.push({
      level: 'error',
      code: 'UNSUPPORTED_VERSION',
      file: 'manifest.json',
      message: `min_luoka_api ${minApiRaw} exceeds supported API ${SCRIPT_LIMITS.CURRENT_LUOKA_API}`,
    });
  } else {
    minLuokaApi = minApiRaw;
  }

  const readStr = (key: string, fallback = ''): string => {
    if (!(key in obj)) return fallback;
    const v = obj[key];
    if (typeof v !== 'string') {
      diagnostics.push({
        level: 'error',
        code: 'INVALID_MANIFEST',
        file: 'manifest.json',
        message: `${key} must be a string`,
      });
      return fallback;
    }
    return v;
  };

  const id = readStr('id');
  if (!validId(id)) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_ID',
      file: 'manifest.json',
      message: 'id must match ^[a-zA-Z0-9][a-zA-Z0-9._-]{1,127}$ and contain no ".."',
    });
  }

  const name = readStr('name').trim();
  if (name.length < 1 || name.length > 80) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_NAME',
      file: 'manifest.json',
      message: 'name is required and must be 1..80 characters',
    });
  }

  const version = readStr('version', '1.0.0');
  const description = readStr('description', '');
  const author = readStr('author', '');
  const entry = readStr('entry', 'main.py');
  if (!safePath(entry) || !entry.endsWith('.py')) {
    diagnostics.push({
      level: 'error',
      code: 'INVALID_ENTRY',
      file: 'manifest.json',
      message: `entry "${entry}" must be a safe relative .py path`,
    });
  } else if (presentFiles && !presentFiles.has(entry)) {
    diagnostics.push({
      level: 'error',
      code: 'MISSING_ENTRY',
      file: entry,
      message: `Declared entry script "${entry}" does not exist in package`,
    });
  }

  const iconRaw = readStr('icon', '').trim();
  const icon = iconRaw.length > 0 ? iconRaw : null;
  if (icon !== null) {
    if (!safePath(icon)) {
      diagnostics.push({
        level: 'error',
        code: 'INVALID_ICON',
        file: 'manifest.json',
        message: `icon "${icon}" must be a safe relative path`,
      });
    } else if (presentFiles && !presentFiles.has(icon)) {
      diagnostics.push({
        level: 'error',
        code: 'MISSING_ICON',
        file: icon,
        message: `Declared icon "${icon}" does not exist in package`,
      });
    }
  }

  const triggers: string[] = [];
  if ('triggers' in obj) {
    const rawTriggers = obj['triggers'];
    if (!Array.isArray(rawTriggers)) {
      diagnostics.push({
        level: 'error',
        code: 'INVALID_TRIGGERS',
        file: 'manifest.json',
        message: 'triggers must be an array of non-empty strings',
      });
    } else {
      const seen = new Set<string>();
      for (const item of rawTriggers) {
        if (typeof item !== 'string' || item.trim().length === 0) {
          diagnostics.push({
            level: 'error',
            code: 'INVALID_TRIGGERS',
            file: 'manifest.json',
            message: 'Every trigger must be a non-empty string',
          });
          continue;
        }
        if (!seen.has(item)) {
          seen.add(item);
          triggers.push(item);
          if (!(KNOWN_TRIGGERS as readonly string[]).includes(item)) {
            diagnostics.push({
              level: 'warning',
              code: 'UNKNOWN_TRIGGER',
              file: 'manifest.json',
              message: `Unknown trigger "${item}" (supported: ${KNOWN_TRIGGERS.join(', ')})`,
            });
          }
        }
      }
    }
  }

  const hasError = diagnostics.some((d) => d.level === 'error');
  const manifest: ScriptManifest | null = hasError
    ? null
    : {
        manifest_version: SCRIPT_LIMITS.SUPPORTED_MANIFEST_VERSION,
        id,
        name,
        version,
        description,
        author,
        entry,
        icon,
        min_luoka_api: minLuokaApi,
        triggers,
      };
  return { manifest, diagnostics };
}

export function inspectScriptDirectory(scriptDir: string): DirectoryInspection {
  const diagnostics: ValidationDiagnostic[] = [];
  const files: PackageFileEntry[] = [];
  let uncompressedBytes = 0;

  const resolvedRoot = path.resolve(scriptDir);
  if (!fs.existsSync(resolvedRoot) || !fs.statSync(resolvedRoot).isDirectory()) {
    diagnostics.push({
      level: 'error',
      code: 'DIR_NOT_FOUND',
      message: `Script directory does not exist: ${scriptDir}`,
    });
    return { ok: false, scriptDir: resolvedRoot, manifest: null, files, uncompressedBytes, diagnostics };
  }

  const walk = (currentDir: string, prefix: string): void => {
    const entries = fs.readdirSync(currentDir, { withFileTypes: true }).sort((a, b) =>
      a.name.localeCompare(b.name),
    );
    for (const dirent of entries) {
      if (!prefix && dirent.name === 'luoka.pyi' && dirent.isFile()) continue;
      if (IGNORED_NAMES.has(dirent.name) || dirent.name.endsWith('.zip') || dirent.name.endsWith('.pyc')) {
        continue;
      }
      const fullPath = path.join(currentDir, dirent.name);
      const relPath = prefix ? `${prefix}/${dirent.name}` : dirent.name;
      if (dirent.isSymbolicLink()) {
        diagnostics.push({
          level: 'warning',
          code: 'SYMLINK_SKIPPED',
          file: relPath,
          message: `Skipped symlink "${relPath}" (symlinks are not packaged)`,
        });
        continue;
      }
      if (dirent.isDirectory()) {
        walk(fullPath, relPath);
      } else if (dirent.isFile()) {
        if (!safePath(relPath)) {
          diagnostics.push({
            level: 'error',
            code: 'UNSAFE_PATH',
            file: relPath,
            message: `Unsafe relative path "${relPath}"`,
          });
          continue;
        }
        const data = fs.readFileSync(fullPath);
        if (relPath.endsWith('.py') && data.length > SCRIPT_LIMITS.MAX_PYTHON_SOURCE_BYTES) {
          diagnostics.push({
            level: 'error', code: 'SOURCE_TOO_LARGE', file: relPath,
            message: `Python file "${relPath}" exceeds 2 MiB`,
          });
        }
        if (relPath.endsWith('.py') && data.includes(0)) {
          diagnostics.push({
            level: 'error',
            code: 'NUL_IN_PYTHON',
            file: relPath,
            message: `Python file "${relPath}" contains an embedded NUL byte`,
          });
        }
        uncompressedBytes += data.length;
        files.push({ relPath, data });
      }
    }
  };

  walk(resolvedRoot, '');

  if (files.length === 0) {
    diagnostics.push({
      level: 'error',
      code: 'EMPTY_PACKAGE',
      message: 'Script directory contains no packageable files',
    });
  }
  if (files.length > SCRIPT_LIMITS.MAX_ENTRY_COUNT) {
    diagnostics.push({
      level: 'error',
      code: 'TOO_MANY_ENTRIES',
      message: `Package has ${files.length} files (max ${SCRIPT_LIMITS.MAX_ENTRY_COUNT})`,
    });
  }
  if (uncompressedBytes > SCRIPT_LIMITS.MAX_UNCOMPRESSED_BYTES) {
    diagnostics.push({
      level: 'error',
      code: 'UNPACKED_TOO_LARGE',
      message: `Uncompressed size ${(uncompressedBytes / 1024).toFixed(1)} KiB exceeds 4 MiB limit`,
    });
  }

  const fileMap = new Map(files.map((f) => [f.relPath, f.data]));
  const manifestData = fileMap.get('manifest.json');
  let manifest: ScriptManifest | null = null;
  if (!manifestData) {
    diagnostics.push({
      level: 'error',
      code: 'MISSING_MANIFEST',
      file: 'manifest.json',
      message: 'Missing required manifest.json at script root',
    });
  } else {
    const res = validateManifestText(manifestData.toString('utf8'), new Set(fileMap.keys()));
    manifest = res.manifest;
    diagnostics.push(...res.diagnostics);
  }

  return {
    ok: diagnostics.every((d) => d.level !== 'error') && manifest !== null,
    scriptDir: resolvedRoot,
    manifest,
    files,
    uncompressedBytes,
    diagnostics,
  };
}

export function findNearestScriptDir(startPath: string, stopRoot?: string): string | null {
  let current = path.resolve(startPath);
  if (fs.existsSync(current) && fs.statSync(current).isFile()) {
    current = path.dirname(current);
  }
  const bound = stopRoot ? path.resolve(stopRoot) : undefined;
  while (true) {
    if (fs.existsSync(path.join(current, 'manifest.json'))) {
      return current;
    }
    if (bound && current === bound) return null;
    const parent = path.dirname(current);
    if (parent === current) return null;
    current = parent;
  }
}

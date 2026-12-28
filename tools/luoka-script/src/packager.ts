import * as fs from 'fs';
import * as path from 'path';
import * as zlib from 'zlib';
import {
  DirectoryInspection,
  inspectScriptDirectory,
  PackageFileEntry,
  SCRIPT_LIMITS,
  ScriptManifest,
  ValidationDiagnostic,
} from './manifest';

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();

export function crc32(buf: Buffer): number {
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    crc = CRC_TABLE[(crc ^ buf[i]) & 0xff] ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

/**
 * Builds a deterministic, strictly contiguous ZIP archive (STORE or DEFLATE,
 * UTF-8 filename flag bit 11 set, zero data descriptors) guaranteed compatible
 * with LibreLuoka's central-directory-driven ScriptPackageValidator.kt.
 */
export function buildZipBuffer(entries: readonly PackageFileEntry[]): Buffer {
  const localParts: Buffer[] = [];
  const centralParts: Buffer[] = [];
  let offset = 0;

  // Deterministic DOS timestamp (2026-01-01 00:00:00) for reproducible builds.
  const dosTime = 0;
  const dosDate = ((2026 - 1980) << 9) | (1 << 5) | 1;
  const utf8Flag = 1 << 11;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.relPath, 'utf8');
    const uncompressed = entry.data;
    const crc = crc32(uncompressed);
    const deflated = zlib.deflateRawSync(uncompressed, { level: 9 });
    const useDeflate = deflated.length < uncompressed.length;
    const method = useDeflate ? 8 : 0;
    const payload = useDeflate ? deflated : uncompressed;

    const localHeader = Buffer.alloc(30 + nameBuf.length);
    localHeader.writeUInt32LE(0x04034b50, 0);
    localHeader.writeUInt16LE(20, 4); // version needed: 2.0
    localHeader.writeUInt16LE(utf8Flag, 6);
    localHeader.writeUInt16LE(method, 8);
    localHeader.writeUInt16LE(dosTime, 10);
    localHeader.writeUInt16LE(dosDate, 12);
    localHeader.writeUInt32LE(crc, 14);
    localHeader.writeUInt32LE(payload.length, 18);
    localHeader.writeUInt32LE(uncompressed.length, 22);
    localHeader.writeUInt16LE(nameBuf.length, 26);
    localHeader.writeUInt16LE(0, 28);
    nameBuf.copy(localHeader, 30);

    const centralHeader = Buffer.alloc(46 + nameBuf.length);
    centralHeader.writeUInt32LE(0x02014b50, 0);
    centralHeader.writeUInt16LE(20, 4); // version made by
    centralHeader.writeUInt16LE(20, 6); // version needed
    centralHeader.writeUInt16LE(utf8Flag, 8);
    centralHeader.writeUInt16LE(method, 10);
    centralHeader.writeUInt16LE(dosTime, 12);
    centralHeader.writeUInt16LE(dosDate, 14);
    centralHeader.writeUInt32LE(crc, 16);
    centralHeader.writeUInt32LE(payload.length, 20);
    centralHeader.writeUInt32LE(uncompressed.length, 24);
    centralHeader.writeUInt16LE(nameBuf.length, 28);
    centralHeader.writeUInt16LE(0, 30);
    centralHeader.writeUInt16LE(0, 32);
    centralHeader.writeUInt16LE(0, 34);
    centralHeader.writeUInt16LE(0, 36);
    centralHeader.writeUInt32LE(0, 38);
    centralHeader.writeUInt32LE(offset, 42);
    nameBuf.copy(centralHeader, 46);

    localParts.push(localHeader, payload);
    centralParts.push(centralHeader);
    offset += localHeader.length + payload.length;
  }

  const centralDir = Buffer.concat(centralParts);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralDir.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([...localParts, centralDir, eocd]);
}

export interface PackageBuildResult {
  ok: boolean;
  manifest: ScriptManifest | null;
  zipBuffer: Buffer | null;
  outputPath: string | null;
  compressedBytes: number;
  uncompressedBytes: number;
  fileCount: number;
  diagnostics: ValidationDiagnostic[];
}

export function packageScriptDirectory(
  scriptDir: string,
  outputZipPath?: string,
): PackageBuildResult {
  return packageInspection(inspectScriptDirectory(scriptDir), outputZipPath);
}

export function packageInspection(inspection: DirectoryInspection, outputZipPath?: string): PackageBuildResult {
  const diagnostics = [...inspection.diagnostics];
  if (inspection.files.length === 0) {
    return {
      ok: false,
      manifest: inspection.manifest,
      zipBuffer: null,
      outputPath: null,
      compressedBytes: 0,
      uncompressedBytes: inspection.uncompressedBytes,
      fileCount: 0,
      diagnostics,
    };
  }

  const zipBuffer = buildZipBuffer(inspection.files);
  const compressedBytes = zipBuffer.length;
  if (compressedBytes > SCRIPT_LIMITS.MAX_ZIP_BYTES) {
    diagnostics.push({
      level: 'error',
      code: 'PACKAGE_TOO_LARGE',
      message: `Compressed .zip size ${(compressedBytes / 1024).toFixed(1)} KiB exceeds Luoka's 1 MiB hard cap (larger tools should be standalone apps)`,
    });
  }

  const ok = diagnostics.every((d) => d.level !== 'error') && inspection.manifest !== null;
  let writtenPath: string | null = null;
  if (ok && outputZipPath) {
    const resolvedOut = path.resolve(outputZipPath);
    fs.mkdirSync(path.dirname(resolvedOut), { recursive: true });
    fs.writeFileSync(resolvedOut, zipBuffer);
    writtenPath = resolvedOut;
  }

  return {
    ok,
    manifest: inspection.manifest,
    zipBuffer: ok ? zipBuffer : null,
    outputPath: writtenPath,
    compressedBytes,
    uncompressedBytes: inspection.uncompressedBytes,
    fileCount: inspection.files.length,
    diagnostics,
  };
}

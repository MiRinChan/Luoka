import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const studioRoot = path.resolve(__dirname, '..');

const { inspectScriptDirectory, validateManifestText, SCRIPT_LIMITS } = await import('../out/manifest.js');
const { packageScriptDirectory } = await import('../out/packager.js');
const { scaffoldTemplate, SCRIPT_TEMPLATES } = await import('../out/templates.js');
const { StudioMockHost, parseUiNodes } = await import('../out/mockRpc.js');
const { PocketPyUiSession, resolveRunnerBinary, runOneShotHook } = await import('../out/runner.js');

function tmpDir(prefix) {
  return fs.mkdtempSync(path.join(os.tmpdir(), prefix));
}

function waitFor(predicate, timeoutMs = 4000) {
  return new Promise((resolve, reject) => {
    const start = Date.now();
    const tick = () => {
      const val = predicate();
      if (val) return resolve(val);
      if (Date.now() - start > timeoutMs) return reject(new Error('Timed out waiting for condition'));
      setTimeout(tick, 15);
    };
    tick();
  });
}

test('templates validate and produce valid <= 1 MiB ZIP archives', () => {
  const base = tmpDir('luoka-script-tpl-');
  try {
    for (const tpl of SCRIPT_TEMPLATES) {
      const dir = path.join(base, tpl.defaultFolder);
      scaffoldTemplate(tpl.id, dir);
      const insp = inspectScriptDirectory(dir);
      assert.equal(insp.ok, true, `Template ${tpl.id} failed inspection: ${JSON.stringify(insp.diagnostics)}`);
      const zipPath = path.join(base, `${tpl.id}.zip`);
      const pkg = packageScriptDirectory(dir, zipPath);
      assert.equal(pkg.ok, true, `Template ${tpl.id} failed packaging`);
      assert.ok(pkg.compressedBytes > 0 && pkg.compressedBytes <= SCRIPT_LIMITS.MAX_ZIP_BYTES);
      assert.ok(fs.existsSync(zipPath));

      // Verify ZIP integrity using Python's stdlib zipfile (CRC + central directory check).
      const checkOut = execFileSync(
        'python3',
        [
          '-c',
          `import zipfile, sys
with zipfile.ZipFile(sys.argv[1], 'r') as z:
    bad = z.testzip()
    assert bad is None, f"CRC mismatch: {bad}"
    names = z.namelist()
    assert 'manifest.json' in names
    assert 'luoka.pyi' not in names
    print(','.join(names))`,
          zipPath,
        ],
        { encoding: 'utf8' },
      );
      assert.ok(checkOut.includes('manifest.json'));
      assert.ok(checkOut.includes('main.py'));
    }
  } finally {
    fs.rmSync(base, { recursive: true, force: true });
  }
});

test('packager enforces 1 MiB compressed cap, manifest schema, and NUL rejection', () => {
  const base = tmpDir('luoka-script-err-');
  try {
    const dir = path.join(base, 'oversize');
    scaffoldTemplate('auto-trigger', dir);
    // Incompressible random blob > 1 MiB
    fs.writeFileSync(path.join(dir, 'blob.bin'), crypto.randomBytes(1050 * 1024));
    const pkg = packageScriptDirectory(dir);
    assert.equal(pkg.ok, false);
    assert.ok(pkg.diagnostics.some((d) => d.code === 'PACKAGE_TOO_LARGE'));

    // NUL byte inside Python source rejected
    const nulDir = path.join(base, 'nulpy');
    scaffoldTemplate('auto-trigger', nulDir);
    fs.writeFileSync(path.join(nulDir, 'main.py'), Buffer.from('x = 1\x00raise ValueError()\n'));
    const nulInsp = inspectScriptDirectory(nulDir);
    assert.equal(nulInsp.ok, false);
    assert.ok(nulInsp.diagnostics.some((d) => d.code === 'NUL_IN_PYTHON'));

    fs.writeFileSync(path.join(nulDir, 'main.py'), 'x'.repeat(2 * 1024 * 1024));
    assert.equal(inspectScriptDirectory(nulDir).ok, true);
    fs.appendFileSync(path.join(nulDir, 'main.py'), 'x');
    assert.ok(inspectScriptDirectory(nulDir).diagnostics.some((d) => d.code === 'SOURCE_TOO_LARGE'));

    // Bad manifest id
    const bad = validateManifestText(JSON.stringify({ manifest_version: 1, id: 'bad..id', name: 'X' }));
    assert.equal(bad.manifest, null);
    assert.ok(bad.diagnostics.some((d) => d.code === 'INVALID_ID'));
  } finally {
    fs.rmSync(base, { recursive: true, force: true });
  }
});

test('real native PocketPy runner executes Pixel IMS on_start + interactive UI Loop + on_user_close', async () => {
  const runnerBin = resolveRunnerBinary(studioRoot);
  assert.ok(runnerBin, 'luoka_studio_runner binary must be built before running tests');

  const dir = tmpDir('luoka-script-ims-');
  try {
    scaffoldTemplate('pixel-ims', dir);
    const mock = new StudioMockHost();
    mock.config.defaultDataSubId = 2;

    // 1. Trigger on_start()
    const startRes = await runOneShotHook(runnerBin, dir, 'main.py', 'io.example.pixel_ims', 'Pixel IMS', 'on_start', mock);
    assert.equal(startRes.ok, true, startRes.error);
    assert.deepEqual(mock.config.carrierOverrides['2'], {
      carrier_volte_available_bool: true,
      carrier_nr_availabilities_int_array: [1, 2],
      carrier_wfc_ims_available_bool: false,
    });
    assert.ok(mock.logs.some((l) => l.level === 'Notify' && l.message.includes('SIM 2')));

    // 2. Interactive on_user_open(view) UI Loop
    let latestSnap = null;
    const session = new PocketPyUiSession(
      runnerBin,
      dir,
      'main.py',
      'io.example.pixel_ims',
      'Pixel IMS',
      mock,
      (snap) => {
        latestSnap = snap;
      },
    );
    session.start();

    await waitFor(() => latestSnap?.hasCustomUi && latestSnap.nodes.length >= 6);
    assert.equal(latestSnap.running, true);
    assert.equal(latestSnap.nodes[0].type, 'Banner');
    assert.equal(latestSnap.nodes[0].icon, 'assets/icon.png');

    // Toggle VoWiFi switch ON
    session.sendEvent('change', 'vowifi', true);
    await waitFor(() => mock.kv['vowifi'] === true);

    // Click Apply button
    session.sendEvent('click', 'apply', null);
    await waitFor(() => mock.config.carrierOverrides['2']?.['carrier_wfc_ims_available_bool'] === true);

    // Graceful close must run on_user_close()
    session.close();
    await waitFor(() => mock.logs.some((l) => l.level === 'Info' && l.message === 'Pixel IMS UI closed'));
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('real native PocketPy runner supports callback-tool Session.loop() and auto-trigger hooks', async () => {
  const runnerBin = resolveRunnerBinary(studioRoot);
  assert.ok(runnerBin);

  const dir = tmpDir('luoka-script-cb-');
  try {
    // Callback mode + Input + ListItem + shell/settings
    const cbDir = path.join(dir, 'cb');
    scaffoldTemplate('callback-tool', cbDir);
    const mock = new StudioMockHost();
    let snap = null;
    const session = new PocketPyUiSession(
      runnerBin,
      cbDir,
      'main.py',
      'io.example.quick_tweaks',
      'Quick Tweaks',
      mock,
      (s) => { snap = s; },
    );
    session.start();
    await waitFor(() => snap?.hasCustomUi);

    session.sendEvent('submit', 'scale', '0.25');
    await waitFor(() => mock.config.settings.global['animator_duration_scale'] === '0.25');

    session.sendEvent('click', 'probe', null);
    await waitFor(() => snap?.nodes.some((n) => n.type === 'Output' && n.lines.join('\n').includes('Linux localhost')));

    session.close();
    await waitFor(() => snap && !snap.running);

    // Headless trigger hooks
    const trigDir = path.join(dir, 'trig');
    scaffoldTemplate('auto-trigger', trigDir);
    const trigMock = new StudioMockHost();
    assert.equal((await runOneShotHook(runnerBin, trigDir, 'main.py', 'io.example.unlock_ping', 'Unlock Ping', 'on_boot', trigMock)).ok, true);
    assert.equal((await runOneShotHook(runnerBin, trigDir, 'main.py', 'io.example.unlock_ping', 'Unlock Ping', 'on_unlock', trigMock)).ok, true);
    assert.equal((await runOneShotHook(runnerBin, trigDir, 'main.py', 'io.example.unlock_ping', 'Unlock Ping', 'on_unlock', trigMock)).ok, true);
    assert.equal(trigMock.kv['unlocks'], 2);
    assert.ok(trigMock.logs.some((l) => l.level === 'Notify' && l.message.includes('#2')));
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test('parseUiNodes mirrors ScriptUiModels bounds and safety rules', () => {
  const nodes = parseUiNodes([
    { type: 'Image', src: '../escape.png' },
    { type: 'Image', src: 'assets/chart..png', height_dp: 120 },
    { type: 'Link', label: 'Bad', url: 'javascript:alert(1)' },
    { type: 'Link', label: 'Good', url: 'https://example.com' },
  ]);
  assert.equal(nodes.length, 2);
  assert.equal(nodes[0].type, 'Image');
  assert.equal(nodes[0].src, 'assets/chart..png');
  assert.equal(nodes[1].type, 'Link');
  assert.equal(nodes[1].url, 'https://example.com');
});

test('the documented example reads the simulated Android setting and packs without overwriting', async () => {
  const dir = path.join(studioRoot, 'examples', 'animation-scale');
  const runner = resolveRunnerBinary(studioRoot);
  assert.ok(runner);
  const mock = new StudioMockHost();
  for (const scale of ['1.0', '0.5']) {
    mock.config.settings.global.animator_duration_scale = scale;
    const session = new PocketPyUiSession(runner, dir, 'main.py', 'io.example.animation_scale', '动画时长', mock, () => {});
    try {
      session.start();
      await waitFor(() => session.snapshot.hasCustomUi);
      assert.equal(session.snapshot.nodes[0].text, '动画时长缩放：' + scale + '×');
    } finally {
      session.close();
    }
  }
  const temp = tmpDir('luoka-script-export-');
  try {
    const output = path.join(temp, 'animation-scale.zip');
    const cli = (...args) => execFileSync(process.execPath, [path.join(studioRoot, 'scripts/script.mjs'), ...args],
      { encoding: 'utf8', stdio: 'pipe' });
    assert.equal(JSON.parse(cli('check', dir)).files, 2);
    assert.equal(JSON.parse(cli('pack', dir, output)).output, output);
    assert.throws(() => cli('pack', dir, output), /EEXIST/);
    assert.deepEqual(fs.readFileSync(output), packageScriptDirectory(dir).zipBuffer);
  } finally {
    fs.rmSync(temp, { recursive: true, force: true });
  }
});

test('example scripts render, respond to actions and produce valid packages', async () => {
  const runner = resolveRunnerBinary(studioRoot);
  const mock = new StudioMockHost();
  const open = async (folder, exercise) => {
    const dir = path.join(studioRoot, 'examples', folder);
    const pkg = packageScriptDirectory(dir);
    assert.ok(pkg.ok, JSON.stringify(pkg.diagnostics));
    const { entry, id, name } = pkg.manifest;
    const session = new PocketPyUiSession(runner, dir, entry, id, name, mock, () => {});
    const read = () => JSON.stringify(session.snapshot.nodes);
    const expect = async text => {
      await waitFor(() => session.snapshot.error || read().includes(text));
      assert.equal(session.snapshot.error, null);
    };
    try {
      session.start();
      await waitFor(() => session.snapshot.hasCustomUi || session.snapshot.error);
      assert.equal(session.snapshot.error, null, folder + ': ' + session.snapshot.error);
      await exercise(session, expect, dir, pkg.manifest);
    } finally {
      session.close();
    }
  };
  await open('water-log', async (session, expect) => {
    session.sendEvent('click', 'add');
    await expect('1 杯');
  });
  await open('water-log', async (session, expect) => {
    await expect('1 杯');
    session.sendEvent('click', 'clear');
    await expect('0 杯');
  });
  await open('kernel-report', async (session, expect) => {
    await expect('Linux localhost');
    session.sendEvent('click', 'save');
    await expect('已保存 kernel.txt');
    session.sendEvent('click', 'share');
    await expect('已请求分享');
  });
  await open('sim-status', async (session, expect, dir, m) => {
    await expect('默认数据卡');
    mock.config.activeSubIds = [];
    session.sendEvent('click', 'refresh');
    await expect('当前不可用');
    assert.ok((await runOneShotHook(runner, dir, m.entry, m.id, m.name, 'on_start', mock)).ok);
    assert.equal(mock.logs.at(-1).level, 'Warn');
  });
  await open('http-status', async (session, expect) => {
    session.sendEvent('click', 'get');
    await expect('HTTP 200');
    mock.config.httpRules[0].status = 503;
    session.sendEvent('click', 'get');
    await expect('HTTP 503');
  });
  mock.locale = 'en-US';
  await open('line-cleaner', async (session, expect) => {
    assert.equal(session.snapshot.title, 'Clean lines');
    session.sendEvent('change', 'source', ' A\nB\nA ');
    await expect('CopyButton');
    assert.equal(session.snapshot.nodes.at(-1).text, 'A\nB');
    session.sendEvent('change', 'unique', false);
    await waitFor(() => session.snapshot.nodes.at(-1).text === 'A\nB\nA');
  });
});

test('live preview runs unsaved imports and manifest changes without changing the ZIP', async () => {
  const { previewSource, samePreview } = await import('../out/preview.js');
  const dir = tmpDir('luoka-script-live-');
  const runner = resolveRunnerBinary(studioRoot);
  assert.ok(runner);
  let session;
  try {
    scaffoldTemplate('callback-tool', dir);
    fs.writeFileSync(path.join(dir, 'labels.py'), 'title = "Saved"\n');
    fs.writeFileSync(path.join(dir, 'other.py'), '# saved entry\n');
    const before = packageScriptDirectory(dir).zipBuffer;
    const inspection = inspectScriptDirectory(dir);
    const saved = previewSource(inspection, new Map());
    const drafts = new Map([
      ['manifest.json', JSON.stringify({ manifest_version: 1, name: '草稿', entry: 'other.py', id: 'test.live' })],
      ['other.py', 'from luoka import ui\nimport labels\ndef on_user_open(view):\n    view.loop(lambda: [ui.Text(labels.title)])\n'],
      ['labels.py', 'title = "未保存"\n'],
      ['../outside.py', 'raise ValueError()'],
    ]);
    const edited = previewSource(inspection, drafts);
    assert.ok(edited.hasDrafts);
    assert.equal(edited.manifest.name, '草稿');
    assert.ok(!edited.python.has('../outside.py'));
    assert.ok(!samePreview(saved, edited));
    assert.ok(samePreview(edited, previewSource(inspection, drafts)));
    session = new PocketPyUiSession(runner, dir, edited.manifest.entry, edited.manifest.id, edited.manifest.name,
      new StudioMockHost(), () => {});
    session.start(edited.drafts);
    await waitFor(() => !session.snapshot.loading);
    assert.equal(session.snapshot.error, null);
    assert.equal(session.snapshot.nodes[0].text, '未保存');
    assert.equal(session.snapshot.scriptDir, dir);
    assert.deepEqual(packageScriptDirectory(dir).zipBuffer, before);
    for (const [file, text] of drafts) {
      if (!file.startsWith('..')) fs.writeFileSync(path.join(dir, file), text);
    }
    const afterSave = previewSource(inspectScriptDirectory(dir), new Map());
    assert.ok(!afterSave.hasDrafts);
    assert.ok(samePreview(edited, afterSave));
    assert.throws(() => previewSource(inspection, new Map([['manifest.json', '{']])), /not valid JSON/);
    assert.throws(() => previewSource(inspection, new Map([['labels.py', 'bad\0source']])), /Invalid Python/);
  } finally {
    session?.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

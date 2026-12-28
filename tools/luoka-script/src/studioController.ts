import * as path from 'path';
import * as vscode from 'vscode';
import { DirectoryInspection, findNearestScriptDir, inspectScriptDirectory } from './manifest';
import { defaultMockConfig, StudioMockHost } from './mockRpc';
import { packageInspection, packageScriptDirectory } from './packager';
import { PreviewSource, previewSource, samePreview } from './preview';
import { PocketPyUiSession, resolveRunnerBinary, runOneShotHook, UiSessionSnapshot } from './runner';
import { buildStudioWebviewHtml } from './webview/studioHtml';

export class LuokaStudioController implements vscode.Disposable {
  private readonly mockHost = new StudioMockHost();
  private readonly inspected = new vscode.EventEmitter<void>();
  readonly onInspection = this.inspected.event;
  readonly logs = vscode.window.createOutputChannel('Luoka script');
  readonly trace = vscode.window.createOutputChannel('Luoka script · RPC');
  private logSeq = 0;
  private traceSeq = 0;
  get inspection() { return this.latestInspection; }
  get estimate() { return this.latestEstimate; }
  private editorPanel: vscode.WebviewPanel | null = null;
  private activeScriptDir: string | null = null;
  private activeSession: PocketPyUiSession | null = null;
  private previewEnabled = false;
  private watcher?: vscode.FileSystemWatcher;
  private pendingEdit?: NodeJS.Timeout;
  private diskChanged = false;
  private firstEdit = 0;
  private activeSource: PreviewSource | null = null;
  private previewError: string | null = null;
  private previewRevision = 0;
  private currentUiSnapshot: UiSessionSnapshot | null = null;
  private latestInspection: DirectoryInspection | null = null;
  private latestEstimate: { ok: boolean; compressedBytes: number; diagnostics: DirectoryInspection['diagnostics'] } | null = null;
  private readonly statusBar: vscode.StatusBarItem;
  private readonly disposables: vscode.Disposable[] = [];

  constructor(private readonly context: vscode.ExtensionContext) {
    this.statusBar = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 90);
    this.statusBar.command = 'luokaStudio.openPreview';
    this.disposables.push(this.statusBar, this.logs, this.trace, this.inspected);

    this.mockHost.config.allowRealHttp = Boolean(
      vscode.workspace.getConfiguration('luokaStudio').get<boolean>('allowRealHttp', false),
    );
    this.mockHost.onChange = () => {
      for (const log of this.mockHost.logs) {
        if (log.seq <= this.logSeq) continue;
        this.logSeq = log.seq;
        this.logs.appendLine(`[${log.time}] ${log.level} · ${log.source}  ${log.message}`);
      }
      for (const rpc of this.mockHost.rpcTrace) {
        if (rpc.seq <= this.traceSeq) continue;
        this.traceSeq = rpc.seq;
        this.trace.appendLine(`[${rpc.time}] ${rpc.method} ${JSON.stringify(rpc.payload)} → ${JSON.stringify(rpc.ok ? rpc.result : rpc.error)}`);
      }
    };
    this.mockHost.onNotify = entry => {
      void this.editorPanel?.webview.postMessage({ type: 'notify', entry });
    };

    this.disposables.push(
      vscode.window.onDidChangeActiveTextEditor((editor) => {
        if (!editor || editor.document.uri.scheme !== 'file') return;
        const found = this.detectDirFromPath(editor.document.uri.fsPath);
        if (found && found !== this.activeScriptDir) {
          this.setActiveScriptDir(found, this.previewEnabled || !this.activeScriptDir);
        }
      }),
      vscode.workspace.onDidChangeTextDocument(({ document, contentChanges }) => {
        if (contentChanges.length && this.isPreviewFile(document)) this.scheduleEdit();
      }),
      vscode.workspace.onDidCloseTextDocument(doc => {
        if (this.isPreviewFile(doc)) this.scheduleEdit();
      }),
      vscode.workspace.onDidSaveTextDocument(doc => {
        if (doc.uri.scheme !== 'file') return;
        const found = this.detectDirFromPath(doc.uri.fsPath);
        if (!found) return;
        if (!this.activeScriptDir) return this.setActiveScriptDir(found, true);
        if (found !== this.activeScriptDir) return;
        if (this.previewEnabled && this.livePreview() && this.isPreviewFile(doc)) {
          this.scheduleEdit(true);
          return;
        }
        this.refreshInspection();
        if (this.editorPanel && this.previewEnabled && this.autoReload()) {
          this.reloadPreview(this.isPreviewFile(doc) ? 'edit' : 'restart');
        }
      }),
      vscode.workspace.onDidChangeConfiguration(event => {
        if (!event.affectsConfiguration('luokaStudio')) return;
        const allowRealHttp = vscode.workspace.getConfiguration('luokaStudio').get<boolean>('allowRealHttp', false);
        if (allowRealHttp && !this.mockHost.config.allowRealHttp && this.activeSource?.hasDrafts) {
          // A running draft must never gain network access from a settings change.
          this.activeSession?.forceKill();
          this.closeUiSession();
        }
        this.mockHost.config.allowRealHttp = allowRealHttp;
        if (this.livePreview()) this.scheduleEdit();
        else this.cancelEdit();
      }),
    );

    // Try auto-detecting from currently open editor or workspace folders.
    const activeFile = vscode.window.activeTextEditor?.document.uri.fsPath;
    const detected = (activeFile && this.detectDirFromPath(activeFile)) || this.detectFromWorkspace();
    if (detected) {
      this.setActiveScriptDir(detected, false);
    }
  }

  openBesidePanel(restart = false): void {
    if (this.editorPanel) {
      this.editorPanel.reveal(this.editorPanel.viewColumn, true);
      if (this.activeScriptDir && (restart || !this.activeSession)) this.restartUiSession();
      return;
    }
    const panel = vscode.window.createWebviewPanel(
      'luokaStudio.previewPanel',
      this.latestInspection?.manifest?.name ?? 'Luoka script',
      { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true },
      {
        enableScripts: true,
        retainContextWhenHidden: true,
        localResourceRoots: this.localResourceRoots(),
      },
    );
    this.editorPanel = panel;
    this.configureWebview(panel.webview);
    panel.onDidDispose(() => {
      if (this.editorPanel === panel) this.editorPanel = null;
      this.closeUiSession();
    });
    if (this.activeScriptDir && !this.activeSession) {
      this.restartUiSession();
    }
  }

  setActiveScriptDir(scriptDir: string, startPreview: boolean): void {
    if (this.activeScriptDir !== path.resolve(scriptDir)) {
      this.closeUiSession();
      this.currentUiSnapshot = null;
      this.mockHost.kv = {};
    }
    this.activeScriptDir = path.resolve(scriptDir);
    void vscode.commands.executeCommand('setContext', 'luokaStudio.active', true);
    this.refreshInspection();
    // Reconfigure webview resource roots so package assets/ images load cleanly.
    if (this.editorPanel) {
      this.editorPanel.webview.options = {
        enableScripts: true,
        localResourceRoots: this.localResourceRoots(),
      };
    }
    if (startPreview && this.editorPanel) {
      this.previewEnabled = true;
      this.reloadPreview('restart');
    } else {
      this.broadcastState();
    }
  }

  getActiveScriptDir(): string | null {
    return this.activeScriptDir;
  }

  async runTriggerHook(hook: string): Promise<void> {
    if (!this.activeScriptDir) {
      void vscode.window.showWarningMessage('Select a Luoka script directory first.');
      return;
    }
    this.refreshInspection();
    const manifest = this.latestInspection?.manifest;
    if (!manifest) {
      void vscode.window.showErrorMessage('manifest.json has validation errors. See Package contents in the Luoka script sidebar.');
      return;
    }
    const bin = this.runnerBinary();
    if (!bin) {
      void vscode.window.showErrorMessage('luoka_studio_runner binary not found. Run tools/luoka-script/scripts/build.sh.');
      return;
    }
    const timeoutMs = hook === 'background' ? 3000 : 15000;
    this.logs.show(true);
    this.mockHost.appendLog('Info', 'Luoka', `Running ${hook}() on ${manifest.id}`, manifest.id);
    const result = await runOneShotHook(
      bin,
      this.activeScriptDir,
      manifest.entry,
      manifest.id,
      manifest.name,
      hook,
      this.mockHost,
      timeoutMs,
    );
    if (result.ok) {
      this.mockHost.appendLog('Info', 'Luoka', `${hook}() finished`, manifest.id);
    }
    this.broadcastState();
  }

  async exportZip(): Promise<void> {
    if (!this.activeScriptDir) {
      void vscode.window.showWarningMessage('Select a Luoka script directory first.');
      return;
    }
    const check = packageScriptDirectory(this.activeScriptDir);
    this.latestEstimate = {
      ok: check.ok,
      compressedBytes: check.compressedBytes,
      diagnostics: check.diagnostics,
    };
    this.broadcastState();
    if (!check.ok || !check.manifest || !check.zipBuffer) {
      const firstErr = check.diagnostics.find((d) => d.level === 'error')?.message ?? 'Validation failed';
      void vscode.window.showErrorMessage(`Cannot package script: ${firstErr}`);
      return;
    }
    const defaultName = `${check.manifest.id}-${check.manifest.version}.zip`;
    const saveUri = await vscode.window.showSaveDialog({
      defaultUri: vscode.Uri.file(path.join(path.dirname(this.activeScriptDir), defaultName)),
      filters: { 'Luoka Script Package': ['zip'] },
      saveLabel: 'Export Luoka Script (.zip)',
    });
    if (!saveUri) return;
    const out = packageScriptDirectory(this.activeScriptDir, saveUri.fsPath);
    if (out.ok && out.outputPath) {
      void vscode.window.showInformationMessage(
        `Packaged ${path.basename(out.outputPath)} (${(out.compressedBytes / 1024).toFixed(1)} KiB / 1 MiB, ${out.fileCount} files).`,
      );
    }
  }

  private autoReload(): boolean {
    return vscode.workspace.getConfiguration('luokaStudio').get('autoReloadOnSave', true);
  }

  private livePreview(): boolean {
    return !this.mockHost.config.allowRealHttp && this.autoReload() &&
      vscode.workspace.getConfiguration('luokaStudio').get('livePreview', true);
  }

  private isPreviewFile(doc: vscode.TextDocument): boolean {
    if (doc.uri.scheme !== 'file' || !this.activeScriptDir) return false;
    const file = path.relative(this.activeScriptDir, doc.uri.fsPath).split(path.sep).join('/');
    return file === 'manifest.json' || (file.endsWith('.py') &&
      !!this.latestInspection?.files.some(item => item.relPath === file));
  }

  private watchPreviewFiles(dir: string): void {
    if (this.watcher) return;
    const pattern = new vscode.RelativePattern(vscode.Uri.file(dir), '**/{*.py,manifest.json}');
    const watcher = vscode.workspace.createFileSystemWatcher(pattern);
    const changed = () => this.scheduleEdit(true);
    watcher.onDidChange(changed);
    watcher.onDidCreate(changed);
    watcher.onDidDelete(changed);
    this.watcher = watcher;
  }

  private scheduleEdit(fromDisk = false): void {
    if (!this.editorPanel || !this.previewEnabled || !this.livePreview()) return;
    this.diskChanged ||= fromDisk;
    if (this.pendingEdit) clearTimeout(this.pendingEdit);
    else this.firstEdit = Date.now();
    // Even a continuous burst gets a preview without waiting for typing to stop.
    const delay = Math.max(0, Math.min(90, this.firstEdit + 300 - Date.now()));
    this.pendingEdit = setTimeout(() => this.reloadPreview('edit'), delay);
  }

  private cancelEdit(): void {
    if (this.pendingEdit) clearTimeout(this.pendingEdit);
    this.pendingEdit = undefined;
    this.diskChanged = false;
  }

  restartUiSession(): void {
    this.refreshInspection();
    this.previewEnabled = true;
    this.reloadPreview('restart');
  }

  private reloadPreview(reason: 'edit' | 'restart' | 'simulation'): void {
    const reread = this.diskChanged && reason !== 'restart';
    this.cancelEdit();
    if (!this.activeScriptDir || !this.latestInspection || !this.editorPanel || !this.previewEnabled) return;
    const dir = this.activeScriptDir;
    this.watchPreviewFiles(dir);
    let source: PreviewSource;
    try {
      if (reread) this.refreshInspection();
      const drafts = new Map<string, string>();
      if (this.livePreview()) {
        for (const doc of vscode.workspace.textDocuments) {
          if (doc.isDirty && this.isPreviewFile(doc)) {
            drafts.set(path.relative(dir, doc.uri.fsPath).split(path.sep).join('/'), doc.getText());
          }
        }
      }
      source = previewSource(this.latestInspection, drafts);
    } catch (error) {
      this.reportPreviewError(error);
      return;
    }
    if (reason === 'edit' && this.activeSession && samePreview(this.activeSource, source)) {
      this.activeSource = source;
      this.editorPanel.title = source.manifest.name;
      return;
    }
    const bin = this.runnerBinary();
    if (reason === 'restart') this.activeSession?.close();
    else this.activeSession?.forceKill();
    this.activeSession = null;
    if (!bin) {
      this.previewError = null;
      this.currentUiSnapshot = null;
      this.broadcastState();
      return;
    }
    const { manifest } = source;
    let firstFrame = true;
    const session = new PocketPyUiSession(bin, dir, manifest.entry, manifest.id, manifest.name, this.mockHost, snap => {
      if (this.activeSession !== session) return;
      if (snap.loading && this.currentUiSnapshot?.hasCustomUi) return;
      if (snap.error) {
        this.reportPreviewError(snap.error);
        return;
      }
      if (firstFrame && !snap.loading) {
        this.previewRevision++;
        firstFrame = false;
      }
      this.previewError = null;
      this.currentUiSnapshot = snap;
      if (this.editorPanel) this.editorPanel.title = manifest.name;
      this.broadcastState();
    });
    this.activeSession = session;
    this.activeSource = source;
    try {
      session.start(source.drafts);
    } catch (error) {
      this.activeSession = null;
      this.reportPreviewError(error);
    }
  }

  private reportPreviewError(error: unknown): void {
    this.activeSession?.forceKill();
    this.activeSession = null;
    const message = error instanceof Error ? error.message : String(error);
    if (this.previewError !== message && this.mockHost.logs.at(-1)?.message !== message) {
      this.logs.appendLine('[Error] ' + message);
    }
    this.previewError = message;
    this.broadcastState();
  }

  closeUiSession(): void {
    this.watcher?.dispose();
    this.watcher = undefined;
    this.cancelEdit();
    this.previewEnabled = false;
    this.previewError = null;
    this.activeSource = null;
    const old = this.activeSession;
    this.activeSession = null;
    old?.close();
    if (this.currentUiSnapshot) {
      this.currentUiSnapshot = { ...this.currentUiSnapshot, running: false, loading: false };
    }
    this.broadcastState();
  }

  private configureWebview(webview: vscode.Webview): void {
    webview.options = {
      enableScripts: true,
      localResourceRoots: this.localResourceRoots(),
    };
    webview.html = buildStudioWebviewHtml(webview.cspSource);
    webview.onDidReceiveMessage((msg: Record<string, unknown>) => {
      switch (msg['type']) {
        case 'ready':
          this.broadcastState();
          break;
        case 'reloadUi':
          this.restartUiSession();
          break;
        case 'closeUi':
          this.closeUiSession();
          break;
        case 'uiEvent':
          if (this.activeSession?.snapshot.loading) break;
          this.activeSession?.sendEvent(
            String(msg['eventType'] ?? ''),
            String(msg['id'] ?? ''),
            msg['value'] ?? null,
          );
          break;
        case 'triggerHook':
          void this.runTriggerHook(String(msg['hook'] ?? 'on_start'));
          break;
        case 'packageZip':
          void this.exportZip();
          break;
        case 'selectDir':
          void vscode.commands.executeCommand('luokaStudio.selectScriptDir');
          break;
        case 'newScript':
          void vscode.commands.executeCommand('luokaStudio.newScript');
          break;
        case 'openUrl': {
          const url = String(msg['url'] ?? '');
          if (url.startsWith('http://') || url.startsWith('https://')) {
            void vscode.env.openExternal(vscode.Uri.parse(url));
          }
          break;
        }
        case 'locale':
          this.mockHost.locale = msg.locale === 'en' ? 'en-US' : 'zh-CN';
          this.restartUiSession();
          break;
        case 'copy':
          this.mockHost.clipboard = String(msg.text ?? '').slice(0, 4096);
          this.logs.appendLine('Copied to the simulated clipboard.');
          this.activeSession?.sendEvent('click', String(msg.id), null);
          break;
        case 'logs':
          this.logs.show(true);
          break;
        case 'details':
          if (this.activeScriptDir) void vscode.window.showTextDocument(
            vscode.Uri.file(path.join(this.activeScriptDir, 'manifest.json')), { viewColumn: vscode.ViewColumn.One });
          break;
      }
    });
  }

  private refreshInspection(): void {
    if (!this.activeScriptDir) {
      this.latestInspection = null;
      this.latestEstimate = null;
      this.statusBar.hide();
      return;
    }
    this.latestInspection = inspectScriptDirectory(this.activeScriptDir);
    const pkg = packageInspection(this.latestInspection);
    this.latestEstimate = {
      ok: pkg.ok,
      compressedBytes: pkg.compressedBytes,
      diagnostics: pkg.diagnostics,
    };
    this.inspected.fire();
    if (this.editorPanel && !this.previewEnabled) this.editorPanel.title = this.latestInspection.manifest?.name ?? 'Luoka script';
    const kb = (pkg.compressedBytes / 1024).toFixed(1);
    const label = this.latestInspection.manifest?.name ?? path.basename(this.activeScriptDir);
    this.statusBar.text = `$(device-mobile) Luoka: ${label} (${kb} KiB)`;
    this.statusBar.tooltip = pkg.ok
      ? 'Click to open Luoka script preview'
      : pkg.diagnostics.map((d) => d.message).join('\n');
    this.statusBar.show();
  }

  private broadcastState(): void {
    if (!this.editorPanel) return;
    const runnerAvailable = this.runnerBinary() !== null;
    const insp = this.latestInspection;
    const assetUris: Record<string, string> = {};
    if (this.activeScriptDir && insp) {
      for (const f of insp.files) {
        if (/\.(png|jpg|jpeg|webp|gif|svg)$/i.test(f.relPath)) {
          assetUris[f.relPath] = this.editorPanel.webview
            .asWebviewUri(vscode.Uri.file(path.join(this.activeScriptDir, f.relPath)))
            .toString();
        }
      }
    }
    void this.editorPanel.webview.postMessage({
      type: 'state',
      payload: {
        locale: this.mockHost.locale.startsWith('en') ? 'en' : 'zh',
        scriptDir: this.activeScriptDir,
        runnerAvailable,
        inspection: { manifest: this.activeSource?.manifest ?? insp?.manifest },
        previewError: this.previewError,
        revision: this.previewRevision,
        ui: this.currentUiSnapshot,
        assetUris,
      },
    });
  }

  private runnerBinary(): string | null {
    const configured = vscode.workspace.getConfiguration('luokaStudio').get<string>('runnerPath', '');
    return resolveRunnerBinary(this.context.extensionPath, configured);
  }

  private localResourceRoots(): vscode.Uri[] {
    const roots = [vscode.Uri.file(this.context.extensionPath)];
    if (this.activeScriptDir) roots.push(vscode.Uri.file(this.activeScriptDir));
    for (const folder of vscode.workspace.workspaceFolders ?? []) {
      roots.push(folder.uri);
    }
    return roots;
  }

  async editStorage(): Promise<void> {
    const value = await vscode.window.showInputBox({
      title: 'Script storage (JSON)', value: JSON.stringify(this.mockHost.kv),
      validateInput: validateObject,
    });
    if (value !== undefined) {
      this.mockHost.kv = JSON.parse(value);
      if (this.livePreview()) this.reloadPreview('simulation');
    }
  }

  async editMocks(): Promise<void> {
    const keys = ['settings', 'shellRules', 'httpRules', 'defaultDataSubId', 'carrierOverrides', 'uiDumpXml'] as const;
    const selection = await vscode.window.showQuickPick(keys.map(label => ({ label })),
      { title: 'Edit simulated Android data' });
    if (!selection) return;
    const key = selection.label;
    const config = this.mockHost.config;
    const value = await vscode.window.showInputBox({
      title: key + ' (JSON)', value: JSON.stringify(config[key]),
      validateInput: text => {
        try {
          const data = JSON.parse(text);
          if (key === 'uiDumpXml') return typeof data === 'string' ? undefined : 'Enter a JSON string.';
          if (key === 'defaultDataSubId') return Number.isInteger(data) ? undefined : 'Enter a SIM number.';
          if (key === 'shellRules' || key === 'httpRules') {
            return Array.isArray(data) && data.every(rule => typeof rule?.match === 'string' &&
              (key === 'httpRules' ? Number.isInteger(rule.status) && typeof rule.body === 'string' :
                Number.isInteger(rule.exit_code) && typeof rule.stdout === 'string' && typeof rule.stderr === 'string'))
              ? undefined : 'Enter a list of matching rules with responses.';
          }
          if (key === 'settings' && !['system', 'secure', 'global'].every(ns =>
            data?.[ns] && typeof data[ns] === 'object' && !Array.isArray(data[ns]))) {
            return 'Include system, secure and global objects.';
          }
          return validateObject(text);
        } catch { return 'Enter valid JSON.'; }
      },
    });
    if (value !== undefined) {
      this.mockHost.config = { ...this.mockHost.config, [key]: JSON.parse(value) };
      if (this.livePreview()) this.reloadPreview('simulation');
    }
  }

  resetMocks(): void {
    this.mockHost.config = { ...defaultMockConfig(), allowRealHttp: this.mockHost.config.allowRealHttp };
    this.mockHost.kv = {};
    this.mockHost.inputActions = [];
    this.mockHost.clipboard = '';
    if (this.previewEnabled) this.reloadPreview('simulation');
  }

  private detectDirFromPath(fsPath: string): string | null {
    const wsFolder = vscode.workspace.getWorkspaceFolder(vscode.Uri.file(fsPath));
    return findNearestScriptDir(fsPath, wsFolder?.uri.fsPath);
  }

  private detectFromWorkspace(): string | null {
    for (const folder of vscode.workspace.workspaceFolders ?? []) {
      const root = folder.uri.fsPath;
      const direct = findNearestScriptDir(root, root);
      if (direct) return direct;
    }
    return null;
  }

  dispose(): void {
    this.watcher?.dispose();
    this.cancelEdit();
    this.activeSession?.forceKill();
    this.editorPanel?.dispose();
    this.activeSession = null;
    for (const d of this.disposables) d.dispose();
  }
}

function validateObject(text: string): string | undefined {
  try {
    const value = JSON.parse(text);
    if (value && typeof value === 'object' && !Array.isArray(value)) return undefined;
  } catch { /* Show the same prompt for malformed and non-object JSON. */ }
  return 'Enter a JSON object.';
}

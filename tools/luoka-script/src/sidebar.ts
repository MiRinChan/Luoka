import * as path from 'path';
import * as vscode from 'vscode';
import { LuokaStudioController } from './studioController';

class Item extends vscode.TreeItem {
  constructor(label: string, icon: string, command?: string, args: unknown[] = [], readonly children?: Item[]) {
    super(label, children ? vscode.TreeItemCollapsibleState.Collapsed : vscode.TreeItemCollapsibleState.None);
    this.iconPath = new vscode.ThemeIcon(icon);
    if (command) this.command = { command, title: label, arguments: args };
  }
}

export class ScriptSidebar implements vscode.TreeDataProvider<Item>, vscode.Disposable {
  private readonly changed = new vscode.EventEmitter<void>();
  readonly onDidChangeTreeData = this.changed.event;
  private readonly subscriptions: vscode.Disposable[] = [this.changed];
  private folders: string[] = [];
  private scan = 0;

  constructor(private readonly controller: LuokaStudioController) {
    const watcher = vscode.workspace.createFileSystemWatcher('**/manifest.json');
    this.subscriptions.push(watcher, watcher.onDidCreate(() => this.refresh()),
      watcher.onDidDelete(() => this.refresh()), watcher.onDidChange(() => this.refresh()),
      vscode.workspace.onDidChangeWorkspaceFolders(() => this.refresh()),
      controller.onInspection(() => this.changed.fire()));
    void this.refresh();
  }

  async refresh(): Promise<void> {
    const scan = ++this.scan;
    const manifests = await vscode.workspace.findFiles('**/manifest.json', '**/{node_modules,.git,build,out}/**');
    const dirs: string[] = [];
    for (const file of manifests) {
      if (file.scheme !== 'file') continue;
      try {
        const manifest = JSON.parse(Buffer.from(await vscode.workspace.fs.readFile(file)).toString());
        if (manifest.manifest_version === 1 && manifest.id && (manifest.entry ?? 'main.py').endsWith('.py')) {
          dirs.push(path.dirname(file.fsPath));
        }
      } catch { /* The active script still shows its validation errors. */ }
    }
    if (scan !== this.scan) return;
    this.folders = dirs.sort();
    this.changed.fire();
  }

  getTreeItem(item: Item): vscode.TreeItem { return item; }

  getChildren(parent?: Item): Item[] {
    if (parent) return parent.children ?? [];
    const active = this.controller.getActiveScriptDir();
    const result: Item[] = [];
    for (const dir of new Set(active ? [active, ...this.folders] : this.folders)) {
      const item = new Item(path.basename(dir), dir === active ? 'folder-active' : 'folder',
        'luokaStudio.activateFolder', [dir]);
      item.tooltip = dir;
      item.description = dir === active ? 'Active' : vscode.workspace.asRelativePath(path.dirname(dir));
      result.push(item);
    }
    if (!active) return result;
    const inspection = this.controller.inspection;
    const files = inspection?.files.map(file => {
      const item = new Item(file.relPath, 'file', 'vscode.open', [vscode.Uri.file(path.join(active, file.relPath))]);
      item.description = file.data.length + ' B';
      return item;
    }) ?? [];
    const estimate = this.controller.estimate;
    const diagnostics = (estimate?.diagnostics ?? []).map(d => new Item(d.message, d.level));
    const contents = new Item('Package contents', 'files', undefined, [], [...diagnostics, ...files]);
    contents.description = files.length + ' files · ' + ((estimate?.compressedBytes ?? 0) / 1024).toFixed(1) + ' KiB';
    result.push(
      new Item('Open preview', 'open-preview', 'luokaStudio.openPreviewBeside'),
      new Item('Restart preview', 'debug-restart', 'luokaStudio.restart'),
      new Item('Stop preview', 'debug-stop', 'luokaStudio.stop'),
      new Item('Show logs', 'output', 'luokaStudio.logs'),
      new Item('Export ZIP', 'package', 'luokaStudio.packageZip'),
      contents,
      new Item('Triggers', 'play', undefined, [], ['on_start', 'on_unlock', 'on_boot', 'on_activate', 'on_deactivate', 'background']
        .map(hook => new Item(hook, 'run', 'luokaStudio.runHook', [hook]))),
      new Item('Simulation', 'beaker', undefined, [], [
        new Item('Edit mocks', 'settings-gear', 'luokaStudio.editMocks'),
        new Item('Edit storage', 'database', 'luokaStudio.editStorage'),
        new Item('Show RPC calls', 'list-tree', 'luokaStudio.trace'),
        new Item('Reset simulation', 'clear-all', 'luokaStudio.resetMocks'),
      ]),
      new Item('Add Python type hints', 'symbol-class', 'luokaStudio.addTypeHints'),
    );
    return result;
  }

  dispose(): void { for (const d of this.subscriptions) d.dispose(); }
}

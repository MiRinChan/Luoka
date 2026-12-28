import { ScriptSidebar } from './sidebar';
import * as path from 'path';
import * as vscode from 'vscode';
import { LuokaStudioController } from './studioController';
import { addTypeHints, scaffoldTemplate, SCRIPT_TEMPLATES } from './templates';

export function activate(context: vscode.ExtensionContext): void {
  const controller = new LuokaStudioController(context);
  const sidebar = new ScriptSidebar(controller);
  context.subscriptions.push(
    sidebar,
    controller,
    vscode.window.registerTreeDataProvider('luokaStudio.sidebar', sidebar),
    vscode.commands.registerCommand('luokaStudio.refresh', () => sidebar.refresh()),
    vscode.commands.registerCommand('luokaStudio.activateFolder', async (dir: string) => {
      controller.setActiveScriptDir(dir, true);
      const entry = controller.inspection?.manifest?.entry ?? 'manifest.json';
      await vscode.window.showTextDocument(vscode.Uri.file(path.join(dir, entry)), { viewColumn: vscode.ViewColumn.One });
    }),
    vscode.commands.registerCommand('luokaStudio.runHook', (hook: string) => controller.runTriggerHook(hook)),
    vscode.commands.registerCommand('luokaStudio.logs', () => controller.logs.show(true)),
    vscode.commands.registerCommand('luokaStudio.trace', () => controller.trace.show(true)),
    vscode.commands.registerCommand('luokaStudio.editMocks', () => controller.editMocks()),
    vscode.commands.registerCommand('luokaStudio.editStorage', () => controller.editStorage()),
    vscode.commands.registerCommand('luokaStudio.resetMocks', () => controller.resetMocks()),
    vscode.commands.registerCommand('luokaStudio.restart', () => controller.openBesidePanel(true)),
    vscode.commands.registerCommand('luokaStudio.stop', () => controller.closeUiSession()),
    vscode.commands.registerCommand('luokaStudio.openPreview', () => controller.openBesidePanel()),
    vscode.commands.registerCommand('luokaStudio.openPreviewBeside', () => {
      controller.openBesidePanel();
    }),
    vscode.commands.registerCommand('luokaStudio.packageZip', async () => {
      await controller.exportZip();
    }),
    vscode.commands.registerCommand('luokaStudio.selectScriptDir', async () => {
      const picked = await vscode.window.showOpenDialog({
        canSelectFiles: false,
        canSelectFolders: true,
        canSelectMany: false,
        openLabel: 'Use Script Folder',
      });
      if (picked && picked[0]) {
        controller.setActiveScriptDir(picked[0].fsPath, true);
      }
    }),
    vscode.commands.registerCommand('luokaStudio.triggerHook', async () => {
      const hook = await vscode.window.showQuickPick(
        [
          { label: 'on_start', description: 'Service start trigger (Root boot or manual start)' },
          { label: 'on_unlock', description: 'Device unlock trigger (ACTION_USER_PRESENT)' },
          { label: 'on_boot', description: 'Once-per-boot trigger' },
          { label: 'on_activate', description: 'Script enabled switch turned ON' },
          { label: 'on_deactivate', description: 'Script enabled switch turned OFF' },
          { label: 'background', description: 'Background watcher (bounded 3s simulation)' },
        ],
        { placeHolder: 'Select lifecycle hook to simulate' },
      );
      if (hook) {
        await controller.runTriggerHook(hook.label);
      }
    }),
    vscode.commands.registerCommand('luokaStudio.addTypeHints', async () => {
      const dir = controller.getActiveScriptDir();
      if (!dir) return vscode.window.showWarningMessage('Select a Luoka script folder first.');
      try {
        addTypeHints(dir);
        return vscode.window.showInformationMessage('Added luoka.pyi to the script folder.');
      } catch (err) {
        const exists = (err as NodeJS.ErrnoException).code === 'EEXIST';
        return vscode.window.showErrorMessage(exists ? 'Kept your existing luoka.pyi.' : String(err));
      }
    }),
    vscode.commands.registerCommand('luokaStudio.newScript', async () => {
      const template = await vscode.window.showQuickPick(
        SCRIPT_TEMPLATES.map((t) => ({
          label: t.label,
          description: t.id,
          detail: t.description,
          template: t,
        })),
        { placeHolder: 'Choose a Luoka Python script template' },
      );
      if (!template) return;

      const parentPicked = await vscode.window.showOpenDialog({
        canSelectFiles: false,
        canSelectFolders: true,
        canSelectMany: false,
        openLabel: 'Choose Parent Folder',
        defaultUri: vscode.workspace.workspaceFolders?.[0]?.uri,
      });
      if (!parentPicked || !parentPicked[0]) return;

      const folderName = await vscode.window.showInputBox({
        prompt: 'New script folder name',
        value: template.template.defaultFolder,
        validateInput: (val) => (!val.trim() || /[\\/]/.test(val) ? 'Enter a valid folder name' : null),
      });
      if (!folderName) return;

      const targetDir = path.join(parentPicked[0].fsPath, folderName.trim());
      try {
        scaffoldTemplate(template.template.id, targetDir);
        controller.setActiveScriptDir(targetDir, true);
        const mainDoc = await vscode.workspace.openTextDocument(path.join(targetDir, 'main.py'));
        await vscode.window.showTextDocument(mainDoc, vscode.ViewColumn.One);
        await vscode.commands.executeCommand('workbench.view.extension.luokaStudio');
        controller.openBesidePanel();
        void vscode.window.showInformationMessage(`Created Luoka script "${folderName.trim()}" from ${template.template.id}.`);
      } catch (err) {
        void vscode.window.showErrorMessage(`Failed to create script: ${err instanceof Error ? err.message : String(err)}`);
      }
    }),
  );
}

export function deactivate(): void {
  // Handled via controller.dispose().
}

import { ChildProcessWithoutNullStreams, spawn } from 'child_process';
import * as fs from 'fs';
import * as path from 'path';
import * as readline from 'readline';
import { parseUiNodes, ScriptUiNode, StudioMockHost } from './mockRpc';

export interface UiSessionSnapshot {
  scriptId: string;
  scriptName: string;
  scriptDir: string;
  loading: boolean;
  running: boolean;
  hasCustomUi: boolean;
  title?: string;
  nodes: ScriptUiNode[];
  error: string | null;
}

export interface HookRunResult {
  ok: boolean;
  error: string;
  stdout: string;
}

interface RunnerRpcMsg {
  kind: 'rpc';
  id: number;
  method: string;
  payload: string;
}

interface RunnerDoneMsg {
  kind: 'done';
  ok: boolean;
  error: string;
  stdout: string;
}

type RunnerMsg = RunnerRpcMsg | RunnerDoneMsg;

interface QueuedUiEvent {
  type: string;
  id: string;
  value: unknown;
}

export function resolveRunnerBinary(extensionRoot: string, configuredPath?: string): string | null {
  const candidates: string[] = [];
  if (configuredPath && configuredPath.trim()) {
    candidates.push(path.resolve(configuredPath.trim()));
  }
  candidates.push(
    path.join(extensionRoot, 'bin', 'luoka_studio_runner'),
    path.join(extensionRoot, 'build', 'native', 'luoka_studio_runner'),
  );
  for (const c of candidates) {
    if (fs.existsSync(c)) {
      try {
        fs.accessSync(c, fs.constants.X_OK);
        return c;
      } catch {
        // VSIX extraction may clear +x on bundled binaries; restore it once.
        try {
          fs.chmodSync(c, 0o755);
          fs.accessSync(c, fs.constants.X_OK);
          return c;
        } catch {
          // continue
        }
      }
    }
  }
  return null;
}

export class PocketPyUiSession {
  private proc: ChildProcessWithoutNullStreams | null = null;
  private closing = false;
  private closed = false;
  private eventQueue: QueuedUiEvent[] = [];
  private waitingRpc: { rpcId: number; timer?: NodeJS.Timeout } | null = null;
  private closeTimer: NodeJS.Timeout | null = null;

  snapshot: UiSessionSnapshot;

  constructor(
    private readonly runnerBin: string,
    private readonly scriptDir: string,
    private readonly entry: string,
    private readonly scriptId: string,
    private readonly scriptName: string,
    private readonly mockHost: StudioMockHost,
    private readonly onSnapshot: (snap: UiSessionSnapshot) => void,
  ) {
    this.snapshot = {
      scriptId,
      scriptName,
      scriptDir,
      loading: true,
      running: false,
      hasCustomUi: false,
      nodes: [],
      error: null,
    };
  }

  start(drafts?: ReadonlyMap<string, string>): void {
    this.emit(this.snapshot);
    const context = JSON.stringify({ id: this.scriptId, hook: 'on_user_open' });
    const args = [this.scriptDir, this.entry, 'on_user_open', context];
    if (drafts?.size) args.push('--drafts');
    const proc = spawn(this.runnerBin, args, { stdio: ['pipe', 'pipe', 'pipe'] });
    // A superseded runner can exit while the cancel message is in flight.
    proc.stdin.on('error', err => {
      if (!this.closing && !this.closed) this.mockHost.appendLog('Warn', this.scriptName, err.message, this.scriptId);
    });
    this.proc = proc;
    if (drafts?.size) {
      for (const pair of drafts) proc.stdin.write(JSON.stringify(pair) + '\n');
      proc.stdin.write('\n');
    }

    let stderrBuf = '';
    proc.stderr.on('data', (chunk: Buffer) => {
      stderrBuf += chunk.toString('utf8');
    });

    const rl = readline.createInterface({ input: proc.stdout });
    rl.on('line', (line) => {
      if (this.closed || !line.trim()) return;
      let msg: RunnerMsg;
      try {
        msg = JSON.parse(line) as RunnerMsg;
      } catch {
        return;
      }
      if (msg.kind === 'rpc') {
        void this.handleRpc(msg);
      } else if (msg.kind === 'done') {
        this.clearTimers();
        rl.close();
        try { proc.stdin.end(); } catch { /* ignore */ }
        if (msg.stdout.trim()) {
          this.mockHost.appendLog('Info', this.scriptName, msg.stdout.trimEnd(), this.scriptId);
        }
        if (!msg.ok && !this.closing) {
          this.mockHost.appendLog('Error', this.scriptName, msg.error || 'Script failed', this.scriptId);
        }
        this.snapshot = {
          ...this.snapshot,
          loading: false,
          running: false,
          error: !msg.ok && !this.closing ? (msg.error || 'Script execution failed') : this.snapshot.error,
        };
        this.emit(this.snapshot);
      }
    });

    proc.on('error', (err) => {
      this.clearTimers();
      this.closed = true;
      this.snapshot = { ...this.snapshot, loading: false, running: false, error: err.message };
      if (!this.closing) this.emit(this.snapshot);
    });

    // Wait for stdout to drain so a short-lived syntax error reaches the preview.
    proc.on('close', (code) => {
      this.clearTimers();
      rl.close();
      try { proc.stdin.end(); } catch { /* ignore */ }
      this.closed = true;
      if (this.snapshot.loading || this.snapshot.running) {
        const errText = code && code !== 0 && !this.closing ? (stderrBuf.trim() || `Runner exited with code ${code}`) : this.snapshot.error;
        this.snapshot = { ...this.snapshot, loading: false, running: false, error: errText };
        this.emit(this.snapshot);
      }
    });
  }

  sendEvent(type: string, id: string, value: unknown = null): void {
    if (this.closing || this.closed) return;
    const ev: QueuedUiEvent = { type, id, value };
    if (this.waitingRpc) {
      const pending = this.waitingRpc;
      this.waitingRpc = null;
      if (pending.timer) clearTimeout(pending.timer);
      this.replyRpc(pending.rpcId, JSON.stringify({ ok: true, result: ev }));
      return;
    }
    if (type === 'change' && this.eventQueue.length > 0) {
      const last = this.eventQueue[this.eventQueue.length - 1];
      if (last.type === 'change' && last.id === id) {
        this.eventQueue[this.eventQueue.length - 1] = ev;
        return;
      }
    }
    if (this.eventQueue.length >= 64) {
      // Preserve discrete click/submit actions by evicting oldest change if present.
      const idx = this.eventQueue.findIndex((e) => e.type === 'change');
      if (idx >= 0) this.eventQueue.splice(idx, 1);
      else this.eventQueue.shift();
    }
    this.eventQueue.push(ev);
  }

  close(): void {
    if (this.closing || this.closed) return;
    this.closing = true;
    const closeEv: QueuedUiEvent = { type: 'close', id: '', value: null };
    if (this.waitingRpc) {
      const pending = this.waitingRpc;
      this.waitingRpc = null;
      if (pending.timer) clearTimeout(pending.timer);
      this.replyRpc(pending.rpcId, JSON.stringify({ ok: true, result: closeEv }));
    } else {
      this.eventQueue = [closeEv];
    }
    // 2s graceful cleanup window so on_user_close() can persist storage/logs.
    this.closeTimer = setTimeout(() => {
      this.forceKill();
    }, 2000);
    this.closeTimer.unref();
  }

  forceKill(): void {
    if (this.closed) return;
    this.clearTimers();
    this.closing = true;
    this.closed = true;
    if (this.proc && !this.proc.killed && this.proc.exitCode === null && !this.proc.stdin.writableEnded) {
      try {
        this.proc.stdin.write(JSON.stringify({ kind: 'cancel' }) + '\n');
      } catch {
        // ignore
      }
      setTimeout(() => {
        if (this.proc && this.proc.exitCode === null) {
          this.proc.kill('SIGKILL');
        }
      }, 150);
    }
  }

  private async handleRpc(msg: RunnerRpcMsg): Promise<void> {
    if (msg.method === 'ui.render') {
      if (this.closing) {
        this.replyRpc(msg.id, JSON.stringify({ ok: true, result: null }));
        return;
      }
      try {
        const parsed = JSON.parse(msg.payload) as Record<string, unknown>;
        const nodes = parseUiNodes(parsed['nodes']);
        this.snapshot = {
          ...this.snapshot,
          loading: false,
          running: true,
          hasCustomUi: true,
          title: typeof parsed.title === 'string' && parsed.title.trim() ? parsed.title.trim().slice(0, 80) : this.snapshot.title,
          nodes,
          error: null,
        };
        this.emit(this.snapshot);
        this.replyRpc(msg.id, JSON.stringify({ ok: true, result: null }));
      } catch (err) {
        this.replyRpc(msg.id, JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
      }
      return;
    }

    if (msg.method === 'ui.wait_event') {
      if (this.closing) {
        this.replyRpc(msg.id, JSON.stringify({ ok: true, result: { type: 'close', id: '', value: null } }));
        return;
      }
      if (this.eventQueue.length > 0) {
        const next = this.eventQueue.shift()!;
        this.replyRpc(msg.id, JSON.stringify({ ok: true, result: next }));
        return;
      }
      let timeoutSec: number | null = null;
      try {
        const parsed = JSON.parse(msg.payload) as Record<string, unknown>;
        if (typeof parsed['timeout'] === 'number' && Number.isFinite(parsed['timeout'])) {
          timeoutSec = Math.max(0.05, Math.min(30, parsed['timeout']));
        }
      } catch {
        // ignore
      }
      let timer: NodeJS.Timeout | undefined;
      if (timeoutSec !== null) {
        timer = setTimeout(() => {
          if (this.waitingRpc?.rpcId === msg.id) {
            this.waitingRpc = null;
            this.replyRpc(msg.id, JSON.stringify({ ok: true, result: { type: 'timeout', id: '', value: null } }));
          }
        }, Math.round(timeoutSec * 1000));
      }
      this.waitingRpc = { rpcId: msg.id, timer };
      return;
    }

    const resp = await this.mockHost.handleRpc(this.scriptId, this.scriptName, msg.method, msg.payload);
    this.replyRpc(msg.id, resp);
  }

  private replyRpc(id: number, response: string): void {
    if (!this.proc || this.proc.killed || this.proc.exitCode !== null) return;
    try {
      this.proc.stdin.write(JSON.stringify({ kind: 'rpc_reply', id, response }) + '\n');
    } catch {
      // process already closed
    }
  }

  private emit(snap: UiSessionSnapshot): void {
    this.onSnapshot({ ...snap });
  }

  private clearTimers(): void {
    if (this.waitingRpc?.timer) clearTimeout(this.waitingRpc.timer);
    this.waitingRpc = null;
    if (this.closeTimer) clearTimeout(this.closeTimer);
    this.closeTimer = null;
  }
}

export function runOneShotHook(
  runnerBin: string,
  scriptDir: string,
  entry: string,
  scriptId: string,
  scriptName: string,
  hook: string,
  mockHost: StudioMockHost,
  timeoutMs = 15000,
): Promise<HookRunResult> {
  return new Promise((resolve) => {
    const context = JSON.stringify({ id: scriptId, hook });
    const proc = spawn(runnerBin, [scriptDir, entry, hook, context], {
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    let done = false;
    let stderrBuf = '';

    const rl = readline.createInterface({ input: proc.stdout });
    const finish = (res: HookRunResult) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      rl.close();
      try { proc.stdin.end(); } catch { /* ignore */ }
      if (res.stdout.trim()) {
        mockHost.appendLog('Info', scriptName, res.stdout.trimEnd(), scriptId);
      }
      if (!res.ok) {
        mockHost.appendLog('Error', scriptName, res.error || `${hook} failed`, scriptId);
      }
      resolve(res);
    };

    const timer = setTimeout(() => {
      try {
        proc.stdin.write(JSON.stringify({ kind: 'cancel' }) + '\n');
      } catch {
        // ignore
      }
      setTimeout(() => {
        if (proc.exitCode === null) proc.kill('SIGKILL');
      }, 150).unref();
      finish({ ok: false, error: `Hook "${hook}" timed out after ${timeoutMs}ms`, stdout: '' });
    }, timeoutMs);

    proc.stderr.on('data', (chunk: Buffer) => {
      stderrBuf += chunk.toString('utf8');
    });

    rl.on('line', (line) => {
      if (!line.trim()) return;
      let msg: RunnerMsg;
      try {
        msg = JSON.parse(line) as RunnerMsg;
      } catch {
        return;
      }
      if (msg.kind === 'rpc') {
        void (async () => {
          const resp =
            msg.method.startsWith('ui.') || msg.method.startsWith('files.') || msg.method === 'clipboard.set'
              ? JSON.stringify({ ok: false, error: 'UI session is unavailable in background hook' })
              : await mockHost.handleRpc(scriptId, scriptName, msg.method, msg.payload);
          if (proc.exitCode === null && !proc.killed) {
            try {
              proc.stdin.write(JSON.stringify({ kind: 'rpc_reply', id: msg.id, response: resp }) + '\n');
            } catch {
              // ignore
            }
          }
        })();
      } else if (msg.kind === 'done') {
        finish({ ok: msg.ok, error: msg.error, stdout: msg.stdout });
      }
    });

    proc.on('error', (err) => finish({ ok: false, error: err.message, stdout: '' }));
    proc.on('exit', (code) => {
      if (!done) {
        finish({
          ok: code === 0,
          error: code === 0 ? '' : stderrBuf.trim() || `Runner exited with code ${code}`,
          stdout: '',
        });
      }
    });
  });
}

import { safePath } from './manifest';

export type LogLevel = 'Info' | 'Warn' | 'Error' | 'Notify';

export interface StudioLogEntry {
  seq: number;
  time: string;
  level: LogLevel;
  source: string;
  message: string;
  scriptId?: string;
}

export interface RpcTraceEntry {
  seq: number;
  time: string;
  method: string;
  payload: unknown;
  ok: boolean;
  result?: unknown;
  error?: string;
}

export interface ShellMockRule {
  match: string;
  exit_code: number;
  stdout: string;
  stderr: string;
}

export interface HttpMockRule {
  match: string;
  status: number;
  body: string;
  headers?: Record<string, string>;
}

export interface MockConfig {
  defaultDataSubId: number;
  activeSubIds: number[];
  carrierOverrides: Record<string, Record<string, unknown>>;
  settings: {
    system: Record<string, string>;
    secure: Record<string, string>;
    global: Record<string, string>;
  };
  shellRules: ShellMockRule[];
  httpRules: HttpMockRule[];
  allowRealHttp: boolean;
  uiDumpXml: string;
}

export type ScriptUiNode =
  | { type: 'Card'; children: ScriptUiNode[] }
  | { type: 'CardHeader'; title: string; icon: string | null }
  | { type: 'CodeBlock'; text: string }
  | { type: 'CopyButton'; id: string; label: string; text: string }
  | { type: 'StatusBanner'; text: string; title: string; isError: boolean }
  | { type: 'Banner'; title: string; subtitle: string; icon: string | null }
  | { type: 'Image'; src: string; caption: string; heightDp: number }
  | { type: 'Section'; title: string }
  | { type: 'Text'; text: string; style: string; mono: boolean }
  | { type: 'Switch'; id: string; title: string; checked: boolean; subtitle: string; enabled: boolean }
  | { type: 'Button'; icon: string | null; id: string; label: string; primary: boolean; destructive: boolean; enabled: boolean }
  | { type: 'Row'; children: ScriptUiNode[] }
  | { type: 'ListItem'; id: string; title: string; subtitle: string; trailing: string; clickable: boolean }
  | { type: 'Link'; label: string; url: string }
  | { type: 'Input'; id: string; label: string; value: string; placeholder: string; submitLabel: string | null }
  | { type: 'Divider' }
  | { type: 'Output'; lines: string[] };

export function defaultMockConfig(): MockConfig {
  return {
    defaultDataSubId: 1,
    activeSubIds: [1, 2],
    carrierOverrides: {},
    settings: {
      system: { font_scale: '1.0' },
      secure: {},
      global: { animator_duration_scale: '1.0' },
    },
    shellRules: [
      { match: 'uname', exit_code: 0, stdout: 'Linux localhost 6.6.0-android16 #1 SMP PREEMPT arm64\n', stderr: '' },
      { match: 'id', exit_code: 0, stdout: 'uid=0(root) gid=0(root) context=u:r:su:s0\n', stderr: '' },
    ],
    httpRules: [
      { match: 'https://example.com', status: 200, body: '{"status":"ok"}', headers: { 'content-type': 'application/json' } },
    ],
    allowRealHttp: false,
    uiDumpXml: '<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0"><node text="Skip" bounds="[860,120][1040,220]"/></hierarchy>',
  };
}

export function safeUrl(url: string): boolean {
  if (url.length > 2048) return false;
  try {
    const parsed = new URL(url);
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') && parsed.hostname.length > 0;
  } catch {
    return false;
  }
}

/**
 * Mirrors ScriptUiNodeParser in naruru/scripts/ScriptUiModels.kt (17 widgets,
 * 200-node cap, depth <= 6, safe asset paths, http(s) links).
 */
export function parseUiNodes(raw: unknown): ScriptUiNode[] {
  let remaining = 200;
  const parse = (items: unknown, depth: number): ScriptUiNode[] => {
    if (!Array.isArray(items) || depth > 6) return [];
    const out: ScriptUiNode[] = [];
    for (const item of items) {
      if (remaining <= 0) break;
      if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
      const rec = item as Record<string, unknown>;
      const str = (key: string) => (typeof rec[key] === 'string' ? (rec[key] as string).slice(0, 4096) : '');
      const flag = (key: string) => rec[key] === true;
      const id = str('id');
      const title = str('title');
      const label = str('label');
      const subtitle = str('subtitle');
      const enabled = rec['enabled'] !== false;
      const type = rec['type'];

      if ((type === 'Switch' || type === 'Button' || type === 'CopyButton' || type === 'ListItem' || type === 'Input') && (id.length < 1 || id.length > 128)) {
        continue;
      }
      if ((type === 'Banner' || type === 'CardHeader' || type === 'Section' || type === 'Switch' || type === 'ListItem') && title.trim().length === 0) {
        continue;
      }
      if ((type === 'Button' || type === 'CopyButton' || type === 'Input' || type === 'Link') && label.trim().length === 0) {
        continue;
      }

      const validAsset = (p: string): string | null => (p.length > 0 && p.length <= 256 && safePath(p) ? p : null);

      switch (type) {
        case 'CardHeader':
          out.push({ type, title, icon: str('icon') || null });
          remaining--;
          break;
        case 'StatusBanner':
          if (!str('text')) continue;
          out.push({ type, title, text: str('text'), isError: flag('is_error') });
          remaining--;
          break;
        case 'CodeBlock':
          if (!str('text')) continue;
          out.push({ type, text: str('text') });
          remaining--;
          break;
        case 'CopyButton':
          if (!str('text') || str('text') !== rec['text']) continue;
          out.push({ type, id, label, text: str('text') });
          remaining--;
          break;
        case 'Banner':
          out.push({ type: 'Banner', title, subtitle, icon: validAsset(str('icon')) });
          remaining--;
          break;
        case 'Image': {
          const src = validAsset(str('src'));
          if (!src) continue;
          const rawH = typeof rec['height_dp'] === 'number' && Number.isFinite(rec['height_dp']) ? Math.trunc(rec['height_dp']) : 160;
          out.push({ type: 'Image', src, caption: str('caption'), heightDp: Math.max(32, Math.min(480, rawH)) });
          remaining--;
          break;
        }
        case 'Section':
          out.push({ type: 'Section', title });
          remaining--;
          break;
        case 'Text': {
          const text = str('text');
          if (!text) continue;
          out.push({ type: 'Text', text, style: str('style') || 'body', mono: flag('mono') });
          remaining--;
          break;
        }
        case 'Switch':
          out.push({ type: 'Switch', id, title, checked: flag('checked'), subtitle, enabled });
          remaining--;
          break;
        case 'Button':
          out.push({ type: 'Button', icon: str('icon') || null, id, label, primary: flag('primary'), destructive: flag('destructive'), enabled });
          remaining--;
          break;
        case 'Card':
        case 'Row':
          if (!Array.isArray(rec['children'])) continue;
          remaining--;
          out.push({ type, children: parse(rec['children'], depth + 1) });
          break;
        case 'ListItem':
          out.push({ type: 'ListItem', id, title, subtitle, trailing: str('trailing'), clickable: flag('clickable') });
          remaining--;
          break;
        case 'Link': {
          const url = str('url');
          if (!safeUrl(url)) continue;
          out.push({ type: 'Link', label, url });
          remaining--;
          break;
        }
        case 'Input': {
          const sub = str('submit_label');
          out.push({ type: 'Input', id, label, value: str('value'), placeholder: str('placeholder'), submitLabel: sub.trim() ? sub : null });
          remaining--;
          break;
        }
        case 'Divider':
          out.push({ type: 'Divider' });
          remaining--;
          break;
        case 'Output': {
          const rawLines = rec['lines'];
          let lines: string[] | null = null;
          if (typeof rawLines === 'string') {
            lines = [rawLines.slice(0, 16384)];
          } else if (Array.isArray(rawLines)) {
            lines = rawLines.slice(0, 128).filter((l): l is string => typeof l === 'string').map((l) => l.slice(0, 1024));
          }
          if (!lines) continue;
          out.push({ type: 'Output', lines });
          remaining--;
          break;
        }
        default:
          continue;
      }
    }
    return out;
  };
  return parse(raw, 1);
}

function nowStamp(): string {
  const d = new Date();
  const pad = (n: number, len = 2) => String(n).padStart(len, '0');
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
}

export class StudioMockHost {
  config: MockConfig = defaultMockConfig();
  kv: Record<string, unknown> = {};
  locale = 'zh-CN';
  clipboard = '';
  logs: StudioLogEntry[] = [];
  rpcTrace: RpcTraceEntry[] = [];
  inputActions: string[] = [];

  private logSeq = 1;
  private traceSeq = 1;
  private handleSeq = 1;
  private handles = new Map<string, { kind: string; name: string }>();

  onChange?: () => void;
  onNotify?: (entry: StudioLogEntry) => void;

  appendLog(level: LogLevel, source: string, message: string, scriptId?: string): StudioLogEntry {
    const entry: StudioLogEntry = {
      seq: this.logSeq++,
      time: nowStamp(),
      level,
      source,
      message: message.slice(0, 8192),
      scriptId,
    };
    this.logs.push(entry);
    if (this.logs.length > 200) this.logs.shift();
    if (level === 'Notify') this.onNotify?.(entry);
    this.onChange?.();
    return entry;
  }

  clearLogs(): void {
    this.logs = [];
    this.onChange?.();
  }

  clearRpcTrace(): void {
    this.rpcTrace = [];
    this.onChange?.();
  }

  private recordTrace(method: string, payload: unknown, ok: boolean, result?: unknown, error?: string): void {
    this.rpcTrace.push({
      seq: this.traceSeq++,
      time: nowStamp(),
      method,
      payload,
      ok,
      result,
      error,
    });
    if (this.rpcTrace.length > 200) this.rpcTrace.shift();
    this.onChange?.();
  }

  async handleRpc(
    scriptId: string,
    scriptName: string,
    method: string,
    payloadJson: string,
  ): Promise<string> {
    let args: Record<string, unknown>;
    try {
      const parsed = JSON.parse(payloadJson);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('RPC payload must be a JSON object');
      }
      args = parsed as Record<string, unknown>;
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      this.recordTrace(method, payloadJson, false, undefined, msg);
      return JSON.stringify({ ok: false, error: msg });
    }

    try {
      const result = await this.dispatch(scriptId, scriptName, method, args);
      this.recordTrace(method, args, true, result);
      return JSON.stringify({ ok: true, result });
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      this.recordTrace(method, args, false, undefined, msg);
      return JSON.stringify({ ok: false, error: msg });
    }
  }

  private async dispatch(
    scriptId: string,
    scriptName: string,
    method: string,
    args: Record<string, unknown>,
  ): Promise<unknown> {
    switch (method) {
      case 'host.locale':
        return this.locale;
      case 'clipboard.set':
        this.clipboard = String(args.text ?? '').slice(0, 65536);
        return null;
      case 'files.export_dir':
      case 'files.share_zip': {
        if (!Array.isArray(args.files) || !args.files.length || args.files.length > 16) throw new Error('Expected 1–16 files');
        const names = new Set<string>();
        for (const file of args.files) {
          if (!file || typeof file.name !== 'string' || !safePath(file.name) || file.name.includes('/') ||
              file.name.length > 128 || names.has(file.name) ||
              (typeof file.asset === 'string') === (typeof file.text === 'string')) throw new Error('Invalid export entry');
          names.add(file.name);
        }
        if (method === 'files.export_dir') return { cancelled: false, exported: [...names] };
        if (typeof args.archive_name !== 'string' || !/\.zip$/i.test(args.archive_name)) throw new Error('Expected a ZIP name');
        return { shared: true };
      }
      case 'log.warn':
        this.appendLog('Warn', scriptName, String(args.message ?? ''), scriptId);
        return null;
      case 'log.info':
        this.appendLog('Info', scriptName, String(args['message'] ?? ''), scriptId);
        return null;
      case 'log.error':
        this.appendLog('Error', scriptName, String(args['message'] ?? ''), scriptId);
        return null;
      case 'log.notify':
        this.appendLog('Notify', scriptName, String(args['message'] ?? ''), scriptId);
        return null;

      case 'storage.get': {
        const key = String(args['key'] ?? '');
        return Object.prototype.hasOwnProperty.call(this.kv, key) ? this.kv[key] : (args['default'] ?? null);
      }
      case 'storage.set': {
        const key = String(args['key'] ?? '');
        this.kv[key] = args['value'] ?? null;
        this.onChange?.();
        return null;
      }
      case 'storage.delete': {
        const key = String(args['key'] ?? '');
        delete this.kv[key];
        this.onChange?.();
        return null;
      }

      case 'radio.default_data_sub_id':
        return this.config.defaultDataSubId;
      case 'radio.active_sub_ids':
        return [...this.config.activeSubIds];
      case 'radio.override_carrier_config': {
        const subId = Number(args['sub_id']);
        if (!Number.isInteger(subId)) throw new Error('Expected integer sub_id');
        const overrides = args['overrides'];
        if (!overrides || typeof overrides !== 'object' || Array.isArray(overrides)) {
          throw new Error('overrides must be a dict');
        }
        const key = String(subId);
        this.config.carrierOverrides[key] = {
          ...(this.config.carrierOverrides[key] ?? {}),
          ...(overrides as Record<string, unknown>),
        };
        this.onChange?.();
        return null;
      }
      case 'radio.reset_carrier_config': {
        const subId = Number(args['sub_id']);
        if (!Number.isInteger(subId)) throw new Error('Expected integer sub_id');
        delete this.config.carrierOverrides[String(subId)];
        this.onChange?.();
        return null;
      }

      case 'settings.get': {
        const ns = String(args['namespace'] ?? '');
        const key = String(args['key'] ?? '');
        if (ns !== 'system' && ns !== 'secure' && ns !== 'global') throw new Error(`Invalid namespace: ${ns}`);
        if (!key || key.startsWith('-')) throw new Error(`Invalid key: ${key}`);
        return this.config.settings[ns][key] ?? 'null';
      }
      case 'settings.put': {
        const ns = String(args['namespace'] ?? '');
        const key = String(args['key'] ?? '');
        const value = String(args['value'] ?? '');
        if (ns !== 'system' && ns !== 'secure' && ns !== 'global') throw new Error(`Invalid namespace: ${ns}`);
        if (!key || key.startsWith('-')) throw new Error(`Invalid key: ${key}`);
        if (value === '--user' || value === '--lineage' || value === '--cmddesc') {
          throw new Error(`Unsupported settings flag token in value: ${value}`);
        }
        this.config.settings[ns][key] = value;
        this.onChange?.();
        return '';
      }

      case 'shell.run': {
        const cmd = String(args['cmd'] ?? '');
        const rule = this.config.shellRules.find((r) => r.match && cmd.includes(r.match));
        if (rule) {
          return { exit_code: rule.exit_code, stdout: rule.stdout, stderr: rule.stderr, truncated: false };
        }
        return {
          exit_code: 0,
          stdout: `[mock shell] ${cmd}\n`,
          stderr: '',
          truncated: false,
        };
      }

      case 'input.tap': {
        const rec = `tap(${args['x']}, ${args['y']})`;
        this.inputActions.push(rec);
        this.onChange?.();
        return '';
      }
      case 'input.swipe': {
        const rec = `swipe(${args['x1']}, ${args['y1']} -> ${args['x2']}, ${args['y2']}, ${args['duration_ms'] ?? 300}ms)`;
        this.inputActions.push(rec);
        this.onChange?.();
        return '';
      }
      case 'input.text': {
        const value = String(args['value'] ?? '');
        if (value.includes('%s')) throw new Error("input.text does not support literal '%s'");
        this.inputActions.push(`text("${value}")`);
        this.onChange?.();
        return '';
      }
      case 'input.key': {
        const code = String(args['keycode'] ?? '');
        if (!/^[A-Za-z0-9_]+$/.test(code)) throw new Error(`Invalid keycode: ${code}`);
        this.inputActions.push(`key(${code})`);
        this.onChange?.();
        return '';
      }
      case 'input.dump_ui':
        return this.config.uiDumpXml;

      case 'http.request': {
        const url = String(args['url'] ?? '');
        if (!safeUrl(url)) throw new Error(`Unsupported URL: ${url}`);
        const httpMethod = String(args['method'] ?? 'GET').toUpperCase();
        const rule = this.config.httpRules.find((r) => r.match && url.includes(r.match));
        if (rule) {
          return {
            status: rule.status,
            headers: rule.headers ?? { 'content-type': 'text/plain' },
            body: rule.body,
          };
        }
        if (this.config.allowRealHttp) {
          const timeoutMs = Math.max(1, Math.min(30000, Number(args['timeout_ms'] ?? 10000)));
          const ctrl = new AbortController();
          const timer = setTimeout(() => ctrl.abort(), timeoutMs);
          try {
            const headers = (args['headers'] && typeof args['headers'] === 'object' ? args['headers'] : {}) as Record<string, string>;
            const resp = await fetch(url, {
              method: httpMethod,
              headers,
              body: typeof args['body'] === 'string' ? args['body'] : undefined,
              signal: ctrl.signal,
            });
            const body = await resp.text();
            if (Buffer.byteLength(body, 'utf8') > 262144) throw new Error('HTTP body exceeds 256 KiB');
            const respHeaders: Record<string, string> = {};
            resp.headers.forEach((v, k) => {
              respHeaders[k] = v;
            });
            return { status: resp.status, headers: respHeaders, body };
          } finally {
            clearTimeout(timer);
          }
        }
        return {
          status: 200,
          headers: { 'x-luoka-mock': '1' },
          body: JSON.stringify({ mock: true, method: httpMethod, url }),
        };
      }

      case 'binder.service': {
        const name = String(args['name'] ?? '');
        const id = `mock-binder-${this.handleSeq++}`;
        this.handles.set(id, { kind: 'binder', name });
        return { handle: id };
      }
      case 'java.class': {
        const name = String(args['name'] ?? '');
        const id = `mock-class-${this.handleSeq++}`;
        this.handles.set(id, { kind: 'class', name });
        return { handle: id };
      }
      case 'java.field': {
        const h = this.handles.get(String(args['handle'] ?? ''));
        if (!h) throw new Error('Invalid or expired handle');
        return `[mock ${h.name}.${String(args['name'] ?? '')}]`;
      }
      case 'java.invoke': {
        const h = this.handles.get(String(args['handle'] ?? ''));
        if (!h) throw new Error('Invalid or expired handle');
        return `[mock ${h.name}.${String(args['method'] ?? '')}()]`;
      }
      case 'java.release': {
        this.handles.delete(String(args['handle'] ?? ''));
        return null;
      }
      default:
        throw new Error(`Unknown RPC method: ${method}`);
    }
  }
}

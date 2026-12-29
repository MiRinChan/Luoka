import * as crypto from 'crypto';

export function buildStudioWebviewHtml(cspSource: string): string {
  const nonce = crypto.randomBytes(16).toString('base64');
  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src ${cspSource} data:; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}';" />
<title>Luoka script</title>
<style nonce="${nonce}">
  * { box-sizing: border-box; margin: 0; padding: 0; }
  :root {
    --vsc-bg: var(--vscode-editor-background, #18191e);
    --vsc-fg: var(--vscode-foreground, #e3e2e8);
    --vsc-muted: var(--vscode-descriptionForeground, #9ea0ab);
    --vsc-border: var(--vscode-panel-border, rgba(128,128,128,0.22));
    --vsc-btn-bg: var(--vscode-button-background, #3355cc);
    --vsc-btn-fg: var(--vscode-button-foreground, #ffffff);
    --vsc-btn-sec: var(--vscode-button-secondaryBackground, rgba(128,128,128,0.18));
    --vsc-btn-sec-fg: var(--vscode-button-secondaryForeground, #e3e2e8);
    --mono: var(--vscode-editor-font-family, "Noto Sans Mono CJK SC", ui-monospace, monospace);
    --sans: var(--vscode-font-family, "Noto Sans CJK SC", system-ui, sans-serif);
  }
  body {
    background: var(--vsc-bg);
    color: var(--vsc-fg);
    font-family: var(--sans);
    font-size: var(--vscode-font-size, 13px);
    line-height: 1.45;
    display: flex;
    flex-direction: column;
    height: 100vh;
    overflow: hidden;
  }

  [hidden] { display: none !important; }
  button, select, input { font: inherit; }
  button, select { cursor: pointer; }
  :focus-visible { outline: 1px solid var(--vscode-focusBorder, Highlight); outline-offset: -1px; }
  .header-row, .preview-toolbar { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
  .btn {
    background: var(--vsc-btn-sec);
    color: var(--vsc-btn-sec-fg);
    border: 1px solid var(--vscode-button-border, transparent);
    border-radius: 2px;
    padding: 3px 7px;
  }
  .btn:hover { background: var(--vscode-button-secondaryHoverBackground, var(--vsc-border)); }
  .btn.primary { background: var(--vsc-btn-bg); color: var(--vsc-btn-fg); }
  .btn.primary:hover { background: var(--vscode-button-hoverBackground, var(--vsc-btn-bg)); }
  .body-scroll { height: 100%; min-height: 0; display: flex; flex-direction: column; overflow: auto; }
  .preview-toolbar {
    flex: none;
    justify-content: center;
    max-width: none;
    gap: 2px;
    padding: 4px;
    margin: 0;
    background: var(--vscode-editorGroupHeader-tabsBackground, var(--vsc-bg));
    border-bottom: 1px solid var(--vsc-border);
  }
  .tool {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 5px;
    height: 27px;
    padding: 0 7px;
    border: 0;
    border-radius: 3px;
    color: var(--vsc-fg);
    background: transparent;
    font-size: 12px;
  }
  .tool:hover { background: var(--vscode-toolbar-hoverBackground, var(--vsc-border)); }
  .tool svg { width: 16px; height: 16px; }
  .tool + .tool { margin-left: 2px; }
  .tone { width: 12px; height: 12px; border-radius: 50%; border: 1px solid var(--vsc-border); }
  .tone.blue { background: #668aff; }
  .tone.violet { background: #ad8ce7; }
  .tone.teal { background: #39b7ab; }
  .tone.slate { background: #91aab8; }
  .screen svg { flex: none; width: 20px; height: 20px; vertical-align: middle; }
  @media (max-width: 325px) {
    .tool { padding: 0 5px; }
    .tool .wide { display: none; }
  }
  .screen {
    align-self: center;
    width: min(100%, 390px);
    max-height: 820px;
    min-height: 0;
    container-type: inline-size;
    font-family: Roboto, "Noto Sans", system-ui, sans-serif;
    overflow-wrap: anywhere;
    --m-primary: #3355CC;
    --m-on-primary: #FFFFFF;
    --m-primary-container: #E7EBF7;
    --m-on-primary-container: #1A1B20;
    --m-secondary-container: #E5E7F0;
    --m-error: #BA1A1A;
    --m-on-error: #FFFFFF;
    --m-error-container: #FFDAD6;
    --m-on-error-container: #410002;
    --m-surface: #FAF9FD;
    --m-on-surface: #1A1B20;
    --m-on-surface-variant: #44464F;
    --m-surface-low: #F4F3F8;
    --m-surface-container: #EEEDF3;
    --m-surface-high: #E8E7ED;
    --m-outline: #757780;
    --m-outline-variant: #DADCE6;
    --m-notify-bg: #F1F3FA;
    --m-scale: 1;

    flex: 1;
    min-width: 0;
    background: var(--m-surface);
    color: var(--m-on-surface);
    display: flex;
    flex-direction: column;
    overflow: hidden;
    position: relative;
    font-size: calc(14px * var(--m-scale));
  }
  .screen[data-theme="dark"] {
    --m-primary: #B3C5FF;
    --m-on-primary: #002A77;
    --m-primary-container: #222B43;
    --m-on-primary-container: #E3E2E8;
    --m-secondary-container: #2A2E3B;
    --m-error: #FFB4AB;
    --m-on-error: #690005;
    --m-error-container: #93000A;
    --m-on-error-container: #FFDAD6;
    --m-surface: #121318;
    --m-on-surface: #E3E2E8;
    --m-on-surface-variant: #C5C6D0;
    --m-surface-low: #1A1B20;
    --m-surface-container: #1E1F25;
    --m-surface-high: #282A30;
    --m-outline: #8F909A;
    --m-outline-variant: #383A42;
    --m-notify-bg: #1B2030;
  }
  .screen[data-accent="teal"] { --m-primary: #006A60; --m-primary-container: #DFEEEC; --m-notify-bg: #EDF5F4; }
  .screen[data-theme="dark"][data-accent="teal"] { --m-primary: #80D5C8; --m-on-primary: #003731; --m-primary-container: #19312E; --m-notify-bg: #172726; }
  .screen[data-accent="violet"] { --m-primary: #6750A4; --m-primary-container: #ECE7F8; --m-notify-bg: #F3EFFA; }
  .screen[data-theme="dark"][data-accent="violet"] { --m-primary: #D0BCFF; --m-on-primary: #381E72; --m-primary-container: #2D2542; --m-notify-bg: #231E33; }
  .screen[data-accent="slate"] { --m-primary: #455A64; --m-primary-container: #E5ECEF; --m-notify-bg: #EEF2F4; }
  .screen[data-theme="dark"][data-accent="slate"] { --m-primary: #B0BEC5; --m-on-primary: #1C313A; --m-primary-container: #262E33; --m-notify-bg: #1E2428; }

  .screen[data-scale="1.3"] { --m-scale: 1.3; }
  .preview-content[inert] { opacity: 0.55; }

  .notify-toast {
    position: absolute;
    top: 4px;
    left: 10px;
    right: 10px;
    background: var(--m-surface-high);
    color: var(--m-on-surface);
    border: 1px solid var(--m-outline-variant);
    border-radius: 18px;
    padding: 10px 12px;
    box-shadow: 0 8px 20px rgba(0,0,0,0.22);
    z-index: 20;
    cursor: pointer;
    display: none;
  }
  .notify-toast.show { display: block; }
  .notify-toast-meta {
    font-size: 11px;
    color: var(--m-on-surface-variant);
    margin-bottom: 2px;
  }
  .notify-toast-title {
    font-size: 13px;
    font-weight: 700;
  }
  .notify-toast-body {
    font-size: 12px;
    color: var(--m-on-surface-variant);
  }

  .app-bar {
    min-height: 48px;
    padding: 6px 10px 6px 8px;
    display: flex;
    align-items: center;
    gap: 8px;
    flex-shrink: 0;
  }
  .app-bar-title {
    flex: 1;
    font-size: calc(17px * var(--m-scale));
    font-weight: 600;
    overflow-wrap: anywhere;
  }
  @media (max-width: 320px) {
    .app-bar { gap: 0; padding-inline: 2px; }
  }
  .m-icon-btn {
    width: 34px;
    height: 34px;
    border-radius: 50%;
    border: none;
    background: transparent;
    color: var(--m-on-surface-variant);
    cursor: pointer;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    font-size: 15px;
  }
  .m-icon-btn:hover { background: var(--m-surface-container); }

  .preview-content {
    flex: 1;
    min-height: 0;
    overflow-y: auto;
    scrollbar-width: none;
    padding: 8px clamp(10px, 4cqw, 18px) 16px;
    display: flex;
    flex-direction: column;
    gap: 11px;
  }

  .preview-content::-webkit-scrollbar { display: none; }
  .preview-content > * { flex-shrink: 0; }
  .w-card { display: flex; flex-direction: column; gap: 14px; background: var(--m-surface-container); padding: 16px; border-radius: 24px; }
  .w-heading { display: flex; align-items: center; gap: 10px; font-size: calc(19px * var(--m-scale)); font-weight: 500; }
  .w-heading svg { color: var(--m-primary); }
  .w-code { padding: 12px; border-radius: 12px; background: var(--m-surface-high); font: 13px/1.5 var(--mono); white-space: pre-wrap; user-select: text; }
  .w-status { padding: 12px 16px; border-radius: 16px; background: var(--m-primary-container); color: var(--m-on-primary-container); }
  .w-status.error { background: var(--m-error-container); color: var(--m-on-error-container); }
  .w-text.title_large { font-size: calc(22px * var(--m-scale)); }
  .w-text.title_small { font-weight: 600; }
  .w-text.muted { color: var(--m-on-surface-variant); }
  .w-btn svg { margin-right: 6px; }
  .w-btn:active, .m-icon-btn:active { opacity: .72; }
  .w-listitem-trailing { max-width: 42%; }
  .preview-content .w-row { grid-template-columns: repeat(auto-fit, minmax(min(100%, 104px), 1fr)); }
  .w-banner {
    background: var(--m-surface-container);
    border-radius: 24px;
    padding: 16px;
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .w-banner-icon {
    width: 40px;
    height: 40px;
    border-radius: 12px;
    object-fit: cover;
    flex-shrink: 0;
  }
  .w-image-wrap {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  .w-image {
    width: 100%;
    object-fit: cover;
    border-radius: 16px;
    background: var(--m-surface-container);
  }
  .w-section {
    font-size: calc(12.5px * var(--m-scale));
    font-weight: 600;
    color: var(--m-primary);
    padding-top: 4px;
  }
  .w-text { font-size: calc(14px * var(--m-scale)); }
  .w-text.title { font-size: calc(16px * var(--m-scale)); font-weight: 600; }
  .w-text.caption { font-size: calc(12px * var(--m-scale)); color: var(--m-on-surface-variant); }
  .w-text.error { color: var(--m-error); }
  .w-text.mono { font-family: var(--mono); font-size: calc(12.5px * var(--m-scale)); }

  .w-switch-row {
    min-height: 48px;
    display: flex;
    align-items: center;
    gap: 12px;
    cursor: pointer;
    user-select: none;
  }
  .w-switch-row.disabled { opacity: 0.45; cursor: default; }
  .w-labels { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
  .w-label-title { font-size: calc(15px * var(--m-scale)); font-weight: 600; }
  .w-label-sub { font-size: calc(12px * var(--m-scale)); color: var(--m-on-surface-variant); }

  .luoka-switch {
    width: 48px;
    height: 28px;
    border-radius: 14px;
    padding: 3px;
    display: inline-flex;
    align-items: center;
    flex-shrink: 0;
    transition: background 140ms ease;
    border: 1.5px solid var(--m-outline);
    background: var(--m-surface-high);
  }
  .luoka-switch.on {
    background: var(--m-primary);
    border-color: var(--m-primary);
    justify-content: flex-end;
  }
  .luoka-switch-thumb {
    width: 16px;
    height: 16px;
    border-radius: 50%;
    background: var(--m-outline);
    display: flex;
    align-items: center;
    justify-content: center;
    font-size: 11px;
    font-weight: 800;
  }
  .luoka-switch.on .luoka-switch-thumb {
    width: 22px;
    height: 22px;
    background: var(--m-on-primary);
    color: var(--m-primary);
  }

  .w-btn {
    width: 100%;
    min-height: 44px;
    border-radius: 16px;
    border: none;
    padding: 8px 14px;
    font-size: calc(13.5px * var(--m-scale));
    font-weight: 600;
    cursor: pointer;
    background: var(--m-secondary-container);
    color: var(--m-on-surface);
  }
  .w-btn.primary { background: var(--m-primary); color: var(--m-on-primary); }
  .w-btn.destructive { background: var(--m-error); color: var(--m-on-error); }
  .w-btn:disabled { opacity: 0.45; cursor: default; }

  .w-row {
    display: grid;
    grid-template-columns: repeat(auto-fit, minmax(115px, 1fr));
    gap: 10px;
  }

  .w-listitem {
    min-height: 48px;
    display: flex;
    align-items: center;
    gap: 8px;
  }
  .w-listitem.clickable { cursor: pointer; }
  .w-listitem-trailing {
    font-size: calc(13px * var(--m-scale));
    color: var(--m-on-surface-variant);
    flex-shrink: 0;
  }

  .w-link {
    min-height: 44px;
    display: flex;
    align-items: center;
    justify-content: space-between;
    color: var(--m-primary);
    font-weight: 600;
    cursor: pointer;
    text-decoration: none;
  }

  .w-input-group {
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .w-input-label {
    font-size: calc(12px * var(--m-scale));
    color: var(--m-on-surface-variant);
    margin-bottom: -4px;
  }
  .w-input {
    field-sizing: content;
    max-height: 160px;
    resize: none;
    width: 100%;
    min-height: 44px;
    border-radius: 12px;
    border: 1px solid var(--m-outline);
    background: transparent;
    color: var(--m-on-surface);
    padding: 8px 12px;
    font-size: calc(14px * var(--m-scale));
    font-family: inherit;
  }
  .w-input:focus { outline: 2px solid var(--m-primary); border-color: transparent; }

  .w-divider {
    height: 1px;
    background: var(--m-outline-variant);
    opacity: 0.7;
  }

  .w-output {
    background: var(--m-surface-low);
    border-radius: 18px;
    padding: 12px 14px;
    font-family: var(--mono);
    font-size: calc(12px * var(--m-scale));
    line-height: 1.5;
    white-space: pre-wrap;
    word-break: break-word;
    user-select: text;
  }

  .w-error-banner {
    background: var(--m-error-container);
    color: var(--m-on-error-container);
    border-radius: 16px;
    padding: 12px 14px;
    font-family: var(--mono);
    font-size: 11.5px;
    white-space: pre-wrap;
    word-break: break-word;
  }

  .preview-error {
    position: absolute;
    z-index: 3;
    bottom: 0;
    left: 0;
    width: 100%;
    border: 0;
    border-top: 1px solid var(--vscode-inputValidation-errorBorder, var(--vsc-border));
    background: var(--vscode-inputValidation-errorBackground, var(--vsc-bg));
    color: var(--vscode-inputValidation-errorForeground, var(--vsc-fg));
    text-align: left;
    padding: 5px 10px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .preview-error:hover { text-decoration: underline; }
  .diag { overflow-wrap: anywhere; color: var(--vscode-errorForeground); }
  .empty-box {
    padding: 18px 12px;
    text-align: center;
    color: var(--vsc-muted);
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 10px;
  }
</style>
</head>
<body>
  <div class="body-scroll" id="view-root"></div>

<script nonce="${nonce}">
(function () {
  const vscode = acquireVsCodeApi();
  const state = {
    theme: 'light',
    accent: 'blue',
    scale: '1.0',
    locale: 'zh',
    scriptDir: null,
    runnerAvailable: false,
    inspection: null,
    ui: null,
    previewError: null,
    assetUris: {},
    notifyToast: null,
    inputDrafts: {},
  };

  let toastTimer = null;

  function post(type, payload) {
    vscode.postMessage({ type, ...(payload || {}) });
  }

  function esc(text) {
    return String(text ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function t(zh, en) {
    return state.locale === 'zh' ? zh : en;
  }

  window.addEventListener('message', (event) => {
    const msg = event.data;
    if (!msg) return;
    if (msg.type === 'state') {
      const previousDir = state.scriptDir;
      const previousRevision = state.revision;
      Object.assign(state, msg.payload);
      if (state.scriptDir !== previousDir || state.revision !== previousRevision || state.ui?.loading) state.inputDrafts = {};
      render();
    } else if (msg.type === 'notify') {
      state.notifyToast = msg.entry;
      renderToast();
      if (toastTimer) clearTimeout(toastTimer);
      toastTimer = setTimeout(() => {
        state.notifyToast = null;
        renderToast();
      }, 4500);
    }
  });

  function renderToast() {
    const el = document.getElementById('preview-toast');
    if (!el) return;
    if (!state.notifyToast) {
      el.classList.remove('show');
      return;
    }
    el.innerHTML =
      '<div class="notify-toast-meta">Luoka · ' + esc(t('脚本通知 · 刚刚', 'Script notification · now')) + '</div>' +
      '<div class="notify-toast-title">' + esc(state.notifyToast.source) + '</div>' +
      '<div class="notify-toast-body">' + esc(state.notifyToast.message) + '</div>';
    el.classList.add('show');
  }

  function icon(name) {
    const paths = {
      back: '20 12H4m7-7-7 7 7 7', terminal: '4 6l6 6-6 6m9-1h7',
      info: '12 11v6m0-10v.5M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0',
      theme: '12 3a9 9 0 1 0 9 9 7 7 0 0 1-9-9',
      type: '3 18 9 5l6 13M5 14h8m3-3h6m-3 0v7',
      language: '3 5h11M8 2v3m4 0c-1 6-4 9-9 12m2-9c1 3 3 5 6 7m2 6 4-11 4 11m-6-4h5',
      copy: '9 8h11v13H9zM5 16H3V3h11v2', check: '4 12l5 5L20 6',
      play: '6 4l13 8-13 8z', refresh: '20 5v6h-6m6 0a8 8 0 1 0-1 6',
      folder_open: '2 18V5h7l2 3h9v3M3 19l3-8h16l-3 8z',
      share: '12 15V3m-4 4 4-4 4 4M5 11H3v10h18V11h-2',
      download: '12 3v12m-5-5 5 5 5-5M4 17v4h16v-4',
      upload: '12 15V3m-5 5 5-5 5 5M4 17v4h16v-4',
      delete: '4 6h16M9 3h6M6 6l1 15h10l1-15M10 10v7m4-7v7',
      settings: '3 7h4m4 0h10M3 17h10m4 0h4M7 5h4v4H7zM13 15h4v4h-4z',
    };
    if (!Object.hasOwn(paths, name)) return '';
    return '<svg viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M' + paths[name] + '"/></svg>';
  }

  function renderWidget(node) {
    const running = state.ui && state.ui.running;
    switch (node.type) {
      case 'Card':
        return '<div class="w-card">' + node.children.map(renderWidget).join('') + '</div>';
      case 'CardHeader':
        return '<h2 class="w-heading">' + icon(node.icon) + esc(node.title) + '</h2>';
      case 'StatusBanner':
        return '<div class="w-status' + (node.isError ? ' error' : '') + '"' +
          (node.isError ? ' role="alert"' : ' role="status" aria-live="polite"') + '>' +
          (node.title ? '<strong>' + esc(node.title) + '</strong><br>' : '') + esc(node.text) + '</div>';
      case 'CodeBlock':
        return '<pre class="w-code">' + esc(node.text) + '</pre>';
      case 'CopyButton':
        return '<button class="w-btn" data-act="copy" data-id="' + esc(node.id) + '" data-copy="' + esc(node.text) + '"' +
          (running ? '' : ' disabled') + '>' + icon('copy') + esc(node.label) + '</button>';
      case 'Banner': {
        const uri = node.icon && state.assetUris[node.icon];
        return '<div class="w-banner">' +
          (uri ? '<img class="w-banner-icon" src="' + esc(uri) + '" alt="" />' : '') +
          '<div class="w-labels"><div class="w-label-title">' + esc(node.title) + '</div>' +
          (node.subtitle ? '<div class="w-label-sub">' + esc(node.subtitle) + '</div>' : '') +
          '</div></div>';
      }
      case 'Image': {
        const uri = state.assetUris[node.src];
        return '<div class="w-image-wrap">' +
          (uri ? '<img class="w-image" height="' + Number(node.heightDp) + '" src="' + esc(uri) + '" alt="" />'
               : '<div class="w-output">Missing asset: ' + esc(node.src) + '</div>') +
          (node.caption ? '<div class="w-text caption">' + esc(node.caption) + '</div>' : '') +
          '</div>';
      }
      case 'Section':
        return '<h3 class="w-section">' + esc(node.title) + '</h3>';
      case 'Text':
        return '<div class="w-text ' + esc(node.style) + (node.mono ? ' mono' : '') + '">' + esc(node.text) + '</div>';
      case 'Switch': {
        const dis = !node.enabled || !running;
        return '<div class="w-switch-row' + (dis ? ' disabled' : '') + '" data-act="switch" data-id="' + esc(node.id) + '" data-val="' + (node.checked ? '1' : '0') + '">' +
          '<div class="w-labels"><div class="w-label-title">' + esc(node.title) + '</div>' +
          (node.subtitle ? '<div class="w-label-sub">' + esc(node.subtitle) + '</div>' : '') +
          '</div><div class="luoka-switch' + (node.checked ? ' on' : '') + '"><div class="luoka-switch-thumb">' + (node.checked ? '✓' : '') + '</div></div></div>';
      }
      case 'Button': {
        const dis = !node.enabled || !running;
        const cls = node.destructive ? ' destructive' : node.primary ? ' primary' : '';
        return '<button class="w-btn' + cls + '"' + (dis ? ' disabled' : '') + ' data-act="click" data-id="' + esc(node.id) + '">' + icon(node.icon) + esc(node.label) + '</button>';
      }
      case 'Row':
        return '<div class="w-row">' + (node.children || []).map(renderWidget).join('') + '</div>';
      case 'ListItem':
        return '<div class="w-listitem' + (node.clickable && running ? ' clickable' : '') + '"' +
          (node.clickable ? ' data-act="click" data-id="' + esc(node.id) + '"' : '') + '>' +
          '<div class="w-labels"><div class="w-label-title">' + esc(node.title) + '</div>' +
          (node.subtitle ? '<div class="w-label-sub">' + esc(node.subtitle) + '</div>' : '') + '</div>' +
          (node.trailing ? '<div class="w-listitem-trailing">' + esc(node.trailing) + '</div>' : '') +
          (node.clickable ? '<span class="w-listitem-trailing">›</span>' : '') + '</div>';
      case 'Link':
        return '<a class="w-link" data-act="link" data-url="' + esc(node.url) + '"><span>' + esc(node.label) + '</span><span>↗</span></a>';
      case 'Input': {
        const draft = Object.prototype.hasOwnProperty.call(state.inputDrafts, node.id) ? state.inputDrafts[node.id] : node.value;
        const inputId = 'w-input-' + esc(node.id);
        return '<div class="w-input-group">' +
          '<label class="w-input-label" for="' + inputId + '">' + esc(node.label) + '</label>' +
          '<textarea id="' + inputId + '" class="w-input" rows="1" maxlength="4096" data-act="input" data-id="' + esc(node.id) + '" placeholder="' + esc(node.placeholder) + '"' + (!running ? ' disabled' : '') + '>' + esc(draft) + '</textarea>' +
          (node.submitLabel ? '<button class="w-btn" data-act="submit" data-id="' + esc(node.id) + '"' + (!running ? ' disabled' : '') + '>' + esc(node.submitLabel) + '</button>' : '') +
          '</div>';
      }
      case 'Divider':
        return '<div class="w-divider"></div>';
      case 'Output':
        return '<div class="w-output">' + esc((node.lines || []).join('\\n')) + '</div>';
      default:
        return '';
    }
  }

  function renderPreview(root) {
    if (state.previewError && !state.ui?.hasCustomUi) {
      root.innerHTML = '<div class="empty-box"><div class="diag" role="alert">' + esc(state.previewError) +
        '</div><button class="btn" id="error-logs">' + esc(t('查看日志', 'Show logs')) + '</button></div>';
      document.getElementById('error-logs').onclick = () => post('logs');
      return;
    }
    if (!state.scriptDir || !state.inspection || !state.inspection.manifest) {
      root.innerHTML =
        '<div class="empty-box">' +
        '<div>' + esc(t('未检测到 Luoka 脚本目录（需包含 manifest.json）', 'No Luoka script directory detected (requires manifest.json)')) + '</div>' +
        '<div class="header-row">' +
        '<button class="btn primary" id="empty-new">' + esc(t('从模板新建脚本', 'New Script from Template')) + '</button>' +
        '<button class="btn" id="empty-pick">' + esc(t('选择目录…', 'Select Folder…')) + '</button>' +
        '</div></div>';
      document.getElementById('empty-new').onclick = () => post('newScript');
      document.getElementById('empty-pick').onclick = () => post('selectDir');
      return;
    }

    if (!state.runnerAvailable) {
      root.innerHTML =
        '<div class="empty-box">' +
        '<div class="diag error" role="alert">' + esc(t('尚未构建原生 PocketPy 运行器，请先运行 ', 'Native PocketPy runner not built yet. Run ')) +
        '<code>bash tools/luoka-script/scripts/build.sh</code>.</div>' +
        '<button class="btn primary" id="btn-retry-runner">' + esc(t('重试', 'Retry')) + '</button></div>';
      document.getElementById('btn-retry-runner').onclick = () => post('reloadUi');
      return;
    }

    const ui = state.ui;
    const manifest = state.inspection.manifest;
    let bodyHtml = '';
    if (!ui || ui.loading) {
      bodyHtml = '<div class="w-text caption" role="status" aria-live="polite">' + esc(t('正在启动 PocketPy 脚本…', 'Starting PocketPy script…')) + '</div>';
    } else if (ui.error) {
      bodyHtml =
        '<div class="w-error-banner" role="alert">' + esc(ui.error) + '</div>' +
        '<button class="w-btn primary" data-act="retry">' + esc(t('重试', 'Retry')) + '</button>';
    } else if (ui.hasCustomUi && !ui.running) {
      bodyHtml = '<button class="w-btn primary" data-act="retry">' + esc(t('重新运行', 'Restart preview')) + '</button>';
    } else if (ui.hasCustomUi) {
      bodyHtml = ui.nodes.map(renderWidget).join('');
    } else {
      bodyHtml =
        '<h2 class="w-text title">' + esc(t('此脚本没有界面', 'This script has no UI')) + '</h2>' +
        '<button class="w-btn primary" data-act="run-start">' + esc(t('运行 on_start', 'Run on_start')) + '</button>' +
        '<button class="w-btn" data-act="goto-logs">' + esc(t('查看日志', 'Show logs')) + '</button>';
    }

    const allowedAccents = ['blue', 'teal', 'violet', 'slate'];
    const safeAccent = allowedAccents.includes(state.accent) ? state.accent : 'blue';
    const safeAccentLabel = esc(safeAccent[0].toUpperCase() + safeAccent.slice(1));
    const themeLabel = esc(state.theme === 'light' ? t('浅色', 'Light') : t('深色', 'Dark'));
    const switchThemeLabel = esc(t('切换主题', 'Switch theme'));
    const accentLabel = esc(t('强调色', 'Accent color'));
    const fontScaleLabel = esc(t('字体缩放', 'Font scale'));
    const langLabel = esc(t('切换语言并重启', 'Switch language and restart'));
    const closeUiLabel = esc(t('关闭界面', 'Close UI'));
    const logsLabel = esc(t('日志', 'Logs'));
    const detailsLabel = esc(t('详情', 'Details'));

    root.innerHTML =
      '<div class="preview-toolbar" role="group" aria-label="' + esc(t('预览设置', 'Preview settings')) + '">' +
      '<button class="tool" id="ctl-theme" title="' + switchThemeLabel + '" aria-label="' + switchThemeLabel + '">' + icon('theme') + '<span class="wide">' + themeLabel + '</span></button>' +
      '<button class="tool" id="ctl-accent" aria-label="' + accentLabel + '" title="' + accentLabel + ': ' + esc(safeAccent) + '"><span class="tone ' + esc(safeAccent) + '"></span><span class="wide">' + safeAccentLabel + '</span></button>' +
      '<button class="tool" id="ctl-scale" title="' + fontScaleLabel + '" aria-label="' + fontScaleLabel + '">' + icon('type') + (state.scale === '1.0' ? '100%' : '130%') + '</button>' +
      '<button class="tool" id="ctl-locale" title="' + langLabel + '" aria-label="' + langLabel + '">' + icon('language') + (state.locale === 'zh' ? '中文' : 'EN') + '</button></div>' +
      (state.previewError ? '<button class="preview-error" id="error-logs" role="alert" title="' + esc(state.previewError) + '">' +
        esc(t('上次预览 · 查看日志', 'Last preview · Show logs')) + ' — ' + esc(state.previewError.trim().split('\\n').pop()) + '</button>' : '') +
      '<div class="screen" data-theme="' + esc(state.theme) + '" data-accent="' + esc(safeAccent) + '" data-scale="' + esc(state.scale) + '">' +
      '<div class="notify-toast" id="preview-toast" role="status" aria-live="polite" tabindex="0"></div>' +
      '<header class="app-bar">' +
      '<button class="m-icon-btn" data-act="back" title="' + closeUiLabel + '" aria-label="' + closeUiLabel + '">' + icon('back') + '</button>' +
      '<h1 class="app-bar-title">' + esc(ui?.title || manifest.name) + '</h1>' +
      '<button class="m-icon-btn" data-act="goto-logs" title="' + logsLabel + '" aria-label="' + logsLabel + '">' + icon('terminal') + '</button>' +
      '<button class="m-icon-btn" data-act="goto-pkg" title="' + detailsLabel + '" aria-label="' + detailsLabel + '">' + icon('info') + '</button>' +
      '</header>' +
      '<main class="preview-content" tabindex="0">' + bodyHtml + '</main>' +
      '</div>';

    if (state.previewError) {
      root.querySelector('.preview-content').inert = true;
      document.getElementById('error-logs').onclick = () => post('logs');
    }
    renderToast();

    function cycle(key, choices) {
      const id = 'ctl-' + key;
      document.getElementById(id).onclick = () => {
        state[key] = choices[(choices.indexOf(state[key]) + 1) % choices.length];
        if (key === 'locale') post('locale', { locale: state.locale });
        render();
        document.getElementById(id).focus();
      };
    }
    cycle('theme', ['light', 'dark']);
    cycle('accent', ['blue', 'teal', 'violet', 'slate']);
    cycle('scale', ['1.0', '1.3']);
    cycle('locale', ['zh', 'en']);
    root.querySelectorAll('[data-act="copy"]').forEach(el => {
      el.onclick = () => post('copy', { id: el.dataset.id, text: el.dataset.copy });
    });

    const toastEl = document.getElementById('preview-toast');
    if (toastEl) {
      toastEl.onclick = () => { state.notifyToast = null; renderToast(); post('reloadUi'); };
      toastEl.onkeydown = e => {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toastEl.click(); }
      };
    }

    root.querySelectorAll('div[data-act], a[data-act]').forEach(el => {
      const role = el.dataset.act === 'switch' ? 'switch' : el.dataset.act === 'link' ? 'link' : 'button';
      el.setAttribute('role', role);
      if (el.dataset.act === 'switch') el.setAttribute('aria-checked', String(el.dataset.val === '1'));
      if (el.classList.contains('disabled')) {
        el.setAttribute('aria-disabled', 'true');
        return;
      }
      el.tabIndex = 0;
      el.onkeydown = e => {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); el.click(); }
      };
    });
    root.querySelectorAll('[data-act="switch"]').forEach((el) => {
      if (el.classList.contains('disabled')) return;
      el.onclick = () => post('uiEvent', { eventType: 'change', id: el.dataset.id, value: el.dataset.val !== '1' });
    });
    root.querySelectorAll('[data-act="click"]').forEach((el) => {
      el.onclick = () => post('uiEvent', { eventType: 'click', id: el.dataset.id, value: null });
    });
    root.querySelectorAll('[data-act="input"]').forEach((el) => {
      el.oninput = (e) => {
        state.inputDrafts[el.dataset.id] = e.target.value;
        post('uiEvent', { eventType: 'change', id: el.dataset.id, value: e.target.value });
      };
    });
    root.querySelectorAll('[data-act="submit"]').forEach((el) => {
      el.onclick = () => {
        const id = el.dataset.id;
        const inputEl = root.querySelector('.w-input[data-id="' + CSS.escape(id) + '"]');
        const val = inputEl ? inputEl.value : (state.inputDrafts[id] ?? '');
        post('uiEvent', { eventType: 'submit', id, value: val });
      };
    });
    root.querySelectorAll('[data-act="link"]').forEach((el) => {
      el.onclick = () => post('openUrl', { url: el.dataset.url });
    });
    root.querySelectorAll('[data-act="retry"]').forEach((el) => {
      el.onclick = () => post('reloadUi');
    });
    root.querySelectorAll('[data-act="run-start"]').forEach((el) => {
      el.onclick = () => post('triggerHook', { hook: 'on_start' });
    });
    root.querySelectorAll('[data-act="back"]').forEach((el) => {
      el.onclick = () => post('closeUi');
    });
    root.querySelectorAll('[data-act="goto-logs"]').forEach(el => el.onclick = () => post('logs'));
    root.querySelectorAll('[data-act="goto-pkg"]').forEach(el => el.onclick = () => post('details'));
  }

  function render() {
    document.documentElement.lang = state.locale === 'zh' ? 'zh-CN' : 'en';
    const root = document.getElementById('view-root');
    const focused = document.activeElement;
    const focusById = focused && focused.id ? focused.id : null;
    const focusAct = focused?.dataset?.act || null;
    const focusDataId = focused?.dataset?.id || null;
    const field = focused?.matches('.w-input') ? focused.dataset.id : null;
    const start = field ? focused.selectionStart : null;
    const end = field ? focused.selectionEnd : null;
    const scroll = root.querySelector('.preview-content')?.scrollTop || 0;
    renderPreview(root);
    if (field) {
      const input = root.querySelector('.w-input[data-id="' + CSS.escape(field) + '"]');
      input?.focus({ preventScroll: true });
      input?.setSelectionRange(start, end);
    } else if (focusById) {
      document.getElementById(focusById)?.focus({ preventScroll: true });
    } else if (focusAct && focusDataId) {
      root.querySelector('[data-act="' + CSS.escape(focusAct) + '"][data-id="' + CSS.escape(focusDataId) + '"]')?.focus({ preventScroll: true });
    }
    const content = root.querySelector('.preview-content');
    if (content) content.scrollTop = scroll;
  }

  post('ready');
})();
</script>
</body>
</html>`;
}

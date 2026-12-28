import * as fs from 'fs';
import * as path from 'path';

export interface ScriptTemplate {
  id: string;
  label: string;
  description: string;
  defaultFolder: string;
  files: Record<string, string | Buffer>;
}

// Valid minimal 16x16 cool-blue Luoka badge PNG (zero external dependencies).
const SAMPLE_ICON_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAYAAAAf8/9hAAAAWUlEQVR42mP8z8Dw/z8D' +
    'AwMDIxAGsP///x9Iwxj//v1jYGRkZGBgYGD4jw6w4dE4GgZg8P//fwZGRkYGBgYGhv' +
    '///zEwMjIyMDAwMDD8x8XAAO5GBgYGBob/+JgAAP8jGRl7V4zDAAAAAElFTkSuQmCC',
  'base64',
);

function example(folder: string): ScriptTemplate {
  const root = path.join(__dirname, '..', 'examples', folder);
  const manifest = fs.readFileSync(path.join(root, 'manifest.json'), 'utf8');
  const { name, description } = JSON.parse(manifest);
  return {
    id: folder, label: name, description: description ?? 'Read the Android animation scale.',
    defaultFolder: folder,
    files: { 'manifest.json': manifest, 'main.py': fs.readFileSync(path.join(root, 'main.py'), 'utf8') },
  };
}

export const SCRIPT_TEMPLATES: readonly ScriptTemplate[] = [
  ...['animation-scale', 'water-log', 'kernel-report', 'sim-status', 'http-status', 'line-cleaner'].map(example),
  {
    id: 'pixel-ims',
    label: 'Pixel IMS (UI Loop + Radio Override)',
    description: 'Uses onStart + explicit while view.running() UI Loop, radio.override_carrier_config, storage, and Notify logs.',
    defaultFolder: 'pixel-ims',
    files: {
      'manifest.json': JSON.stringify(
        {
          manifest_version: 1,
          id: 'io.example.pixel_ims',
          name: 'Pixel IMS',
          version: '1.0.0',
          description: 'Override carrier config on service start to enable VoLTE and 5G SA.',
          entry: 'main.py',
          icon: 'assets/icon.png',
          min_luoka_api: 1,
          triggers: ['onStart'],
        },
        null,
        2,
      ) + '\n',
      'assets/icon.png': SAMPLE_ICON_PNG,
      'main.py': `from luoka import log, radio, storage, ui

def load_state() -> dict[str, object]:
    return {
        "volte": bool(storage.get("volte", True)),
        "nr_sa": bool(storage.get("nr_sa", True)),
        "vowifi": bool(storage.get("vowifi", False)),
        "last": storage.get("last", "Not applied yet"),
    }

def save_state(state: dict[str, object]):
    storage.set("volte", state["volte"])
    storage.set("nr_sa", state["nr_sa"])
    storage.set("vowifi", state["vowifi"])
    storage.set("last", state["last"])

def apply_ims(state: dict[str, object]):
    sub = radio.default_data_sub_id()
    radio.override_carrier_config(sub, {
        "carrier_volte_available_bool": state["volte"],
        "carrier_nr_availabilities_int_array": [1, 2] if state["nr_sa"] else [1],
        "carrier_wfc_ims_available_bool": state["vowifi"],
    })
    state["last"] = f"Applied to SIM {sub}"
    save_state(state)
    log.notify(f"VoLTE/5G overrides applied for SIM {sub}")
    return sub

def on_start():
    state = load_state()
    apply_ims(state)

def on_user_open(view: ui.Session):
    state = load_state()
    lines = [f"Ready · {state['last']}"]
    while view.running():
        view.render([
            ui.Banner("Pixel IMS", state["last"], icon="assets/icon.png"),
            ui.Section("Radio Parameters"),
            ui.Switch("volte", "Force VoLTE", state["volte"], "Bypass carrier whitelist"),
            ui.Switch("nr_sa", "Enable 5G SA", state["nr_sa"], "carrier_nr_availabilities"),
            ui.Switch("vowifi", "Unlock VoWiFi", state["vowifi"], "Allow Wi-Fi calling option"),
            ui.Row([
                ui.Button("apply", "Apply now", primary=True),
                ui.Button("reset", "Reset defaults"),
            ]),
            ui.Link("Android CarrierConfig docs", "https://developer.android.com/reference/android/telephony/CarrierConfigManager"),
            ui.Output(lines),
        ])
        ev = view.wait_event()
        if ev.type == "change" and ev.id in ("volte", "nr_sa", "vowifi"):
            state[ev.id] = bool(ev.value)
            save_state(state)
            lines = [f"Updated {ev.id} = {state[ev.id]}"]
        elif ev.type == "click" and ev.id == "apply":
            sub = apply_ims(state)
            lines = [f"> override_carrier_config(sub={sub})", "OK · 3 parameters written"]
        elif ev.type == "click" and ev.id == "reset":
            sub = radio.default_data_sub_id()
            radio.reset_carrier_config(sub)
            state["last"] = f"Reset SIM {sub}"
            save_state(state)
            log.info(f"Carrier config reset for SIM {sub}")
            lines = [f"> reset_carrier_config(sub={sub})", "OK · Restored defaults"]

def on_user_close():
    log.info("Pixel IMS UI closed")
`,
    },
  },
  {
    id: 'callback-tool',
    label: 'Interactive Tool (Callbacks + Input + Settings)',
    description: 'Uses Session.loop() with on_click/on_change/on_submit callbacks, Input, ListItem, settings, and shell.',
    defaultFolder: 'quick-tweaks',
    files: {
      'manifest.json': JSON.stringify(
        {
          manifest_version: 1,
          id: 'io.example.quick_tweaks',
          name: 'Quick Tweaks',
          version: '1.0.0',
          description: 'Interactive system setting tweaks and shell probe.',
          entry: 'main.py',
          min_luoka_api: 1,
          triggers: [],
        },
        null,
        2,
      ) + '\n',
      'main.py': `from luoka import log, settings, shell, storage, ui

def on_user_open(view: ui.Session):
    state = {
        "scale": str(storage.get("scale", "0.5")),
        "output": ["Tap Apply or Run Probe to inspect output."],
    }

    def on_scale_change(val: str):
        state["scale"] = str(val)

    def on_apply_scale(val: str):
        state["scale"] = str(val)
        storage.set("scale", state["scale"])
        settings.put("global", "animator_duration_scale", state["scale"])
        log.notify(f"Animation scale set to {state['scale']}x")
        state["output"] = [f"> settings put global animator_duration_scale {state['scale']}", "OK"]

    def on_probe():
        res = shell.run("uname -a")
        state["output"] = [f"exit={res['exit_code']}", res["stdout"].strip() or "(empty)"]

    def build():
        current = settings.get("global", "animator_duration_scale")
        return [
            ui.Section(f"Animation ({current or '1.0'}×)"),
            ui.Input(
                "scale",
                "Animator duration scale",
                value=state["scale"],
                placeholder="e.g. 0.5",
                submit_label="Apply scale",
                on_change=on_scale_change,
                on_submit=on_apply_scale,
            ),
            ui.Divider(),
            ui.ListItem("probe", "Run shell probe", "Execute uname -a via privileged server", "Run", on_click=on_probe),
            ui.Output(state["output"]),
        ]

    view.loop(build)
`,
    },
  },
  {
    id: 'auto-trigger',
    label: 'Minimal Trigger Script (onStart / onUnlock)',
    description: 'Headless automation script demonstrating on_start, on_unlock, and Notify logs with zero UI overhead.',
    defaultFolder: 'unlock-ping',
    files: {
      'manifest.json': JSON.stringify(
        {
          manifest_version: 1,
          id: 'io.example.unlock_ping',
          name: 'Unlock Ping',
          version: '1.0.0',
          description: 'Counts unlocks and records a Notify entry.',
          entry: 'main.py',
          min_luoka_api: 1,
          triggers: ['onStart', 'onUnlock', 'onBoot'],
        },
        null,
        2,
      ) + '\n',
      'main.py': `from luoka import log, storage

def on_boot():
    storage.set("unlocks", 0)
    log.info("Boot counter reset")

def on_start():
    log.notify("Unlock Ping armed on service start")

def on_unlock():
    count = int(storage.get("unlocks", 0)) + 1
    storage.set("unlocks", count)
    log.notify(f"Device unlocked #{count}")
`,
    },
  },
];

export function addTypeHints(targetDir: string): string {
  const file = path.join(targetDir, 'luoka.pyi');
  fs.copyFileSync(path.join(__dirname, '..', 'luoka.pyi'), file, fs.constants.COPYFILE_EXCL);
  return file;
}

export function scaffoldTemplate(templateId: string, targetDir: string): string[] {
  const tpl = SCRIPT_TEMPLATES.find((t) => t.id === templateId);
  if (!tpl) {
    throw new Error(`Unknown template: ${templateId}`);
  }
  const written: string[] = [];
  fs.mkdirSync(targetDir, { recursive: true });
  if (fs.readdirSync(targetDir).length) throw new Error('Choose an empty script folder.');
  written.push(addTypeHints(targetDir));
  for (const [relPath, content] of Object.entries(tpl.files)) {
    const abs = path.join(targetDir, relPath);
    fs.mkdirSync(path.dirname(abs), { recursive: true });
    if (typeof content === 'string') {
      fs.writeFileSync(abs, content, 'utf8');
    } else {
      fs.writeFileSync(abs, content);
    }
    written.push(abs);
  }
  return written;
}

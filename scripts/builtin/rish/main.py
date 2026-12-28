import luoka

DEX_NAME = "rish_shizuku.dex"
DEX_ASSET = "assets/rish_shizuku.dex"
USAGE_SNIPPET = "RISH_APPLICATION_ID=com.termux sh rish"

SHELL_SCRIPT = "\n".join([
    "#!/system/bin/sh",
    "set -eu",
    'case "$0" in */*) BASEDIR=${0%/*} ;; *) BASEDIR=. ;; esac',
    'BASEDIR=$(cd "$BASEDIR" && pwd)',
    'DEX="$BASEDIR/' + DEX_NAME + '"',
    'if [ ! -f "$DEX" ]; then',
    '  echo "rish: missing $DEX" >&2',
    "  exit 1",
    "fi",
    'if [ -w "$DEX" ]; then',
    '  chmod 400 "$DEX" 2>/dev/null || true',
    "fi",
    'if [ -w "$DEX" ]; then',
    '  echo "rish: $DEX must be read-only for app_process; run: chmod 400 \\"$DEX\\"" >&2',
    "  exit 1",
    "fi",
    '# Replace "PKG" with your terminal app\'s package name if auto-detection fails.',
    '[ -n "${RISH_APPLICATION_ID:-}" ] || export RISH_APPLICATION_ID="PKG"',
    'export CLASSPATH="$DEX"',
    'exec /system/bin/app_process /system/bin io.github.libreluoka.rish.RishMain "$@"',
]) + "\n"

STRINGS_ZH = {
    "screen_title": "在终端应用中使用",
    "export_heading": "导出 rish 文件",
    "export_desc": "将两个文件导出到终端应用（如Termux）可访问的目录。终端首次请求访问Luoka时，请选择“允许”。",
    "export_button": "导出文件",
    "share_button": "分享压缩包",
    "share_title": "导出 Luoka rish",
    "export_success": "已导出 rish 和 rish_shizuku.dex",
    "export_failed": "无法导出 rish：",
    "env_title": "终端使用方式",
    "env_desc": "将 RISH_APPLICATION_ID 设置为终端应用的包名（若当前 UID 仅包含一个应用可省略），然后运行 rish：",
    "copy_button": "复制命令",
}

STRINGS_EN = {
    "screen_title": "Use in terminal apps",
    "export_heading": "Export rish files",
    "export_desc": "Export both files to a folder your terminal app (such as Termux) can access. When the app first requests access to Luoka, choose Allow.",
    "export_button": "Export files",
    "share_button": "Share zip archive",
    "share_title": "Export Luoka rish",
    "export_success": "Exported rish and rish_shizuku.dex",
    "export_failed": "Could not export rish: ",
    "env_title": "Usage in terminal apps",
    "env_desc": "Set RISH_APPLICATION_ID to your terminal app package name (or leave it unset when the UID owns only one app), then run rish:",
    "copy_button": "Copy command",
}


def export_entries():
    return [
        {"name": "rish", "mime": "application/octet-stream", "text": SHELL_SCRIPT},
        {"name": DEX_NAME, "mime": "application/octet-stream", "asset": DEX_ASSET},
    ]


def pick_strings():
    try:
        tag = str(luoka.host.locale() or "").lower()
    except Exception:
        tag = ""
    return STRINGS_ZH if tag.startswith("zh") else STRINGS_EN


def on_user_open(ctx):
    ui = luoka.ui
    s = pick_strings()
    state = {"status": "", "error": False}

    def do_export():
        try:
            res = luoka.files.export_dir(export_entries())
            if res and not res.get("cancelled", False):
                state["status"] = s["export_success"]
                state["error"] = False
                luoka.log.info(state["status"])
        except Exception as err:
            state["status"] = s["export_failed"] + str(err)
            state["error"] = True
            luoka.log.error(state["status"])

    def do_share():
        try:
            luoka.files.share_zip("libreluoka-rish.zip", export_entries(), s["share_title"])
            state["status"] = ""
            state["error"] = False
        except Exception as err:
            state["status"] = s["export_failed"] + str(err)
            state["error"] = True
            luoka.log.error(state["status"])

    def build():
        export_card = [
            ui.CardHeader(s["export_heading"], icon="terminal"),
            ui.Text(s["export_desc"], style="muted"),
            ui.CodeBlock("rish\n" + DEX_NAME),
        ]
        if state["status"]:
            export_card.append(ui.StatusBanner(state["status"], is_error=state["error"]))
        export_card.append(
            ui.Button("export_dir", s["export_button"], primary=True, icon="folder_open", on_click=do_export)
        )
        export_card.append(
            ui.Button("share_zip", s["share_button"], icon="share", on_click=do_share)
        )

        usage_card = [
            ui.Text(s["env_title"], style="title_small"),
            ui.Text(s["env_desc"], style="muted"),
            ui.CodeBlock(USAGE_SNIPPET),
            ui.CopyButton("copy_cmd", s["copy_button"], USAGE_SNIPPET),
        ]
        return [
            ui.Card(export_card),
            ui.Card(usage_card),
        ]

    ui.Session().loop(build, title=s["screen_title"])

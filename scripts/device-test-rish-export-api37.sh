#!/usr/bin/env bash
set -euo pipefail
# Shared with the Termux test. Both callers run preflight before using these helpers.
share_root=cache/script-share/io.github.libreluoka.rish
staged_dir=
chooser_created=0

rish_ui_target() {
  adb -s "$device" shell '
    dump=$(mktemp /data/local/tmp/rish-ui.XXXXXXXX) || exit 1
    trap "rm -f $dump" EXIT
    uiautomator dump "$dump" >/dev/null && cat "$dump"
  ' >"$evidence/ui.dump" || return 1
  python3 - "$evidence/ui.dump" "$manager" "$1" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

path, manager, step = sys.argv[1:]
xml = Path(path).read_bytes().partition(b"</hierarchy>")[0]
try:
    root = ET.fromstring(xml + b"</hierarchy>")
except ET.ParseError:
    sys.exit(1)

nodes = []
for node in root.iter("node"):
    if node.get("package") != manager or node.get("enabled") == "false":
        continue
    bounds = re.findall(r"-?\d+", node.get("bounds", ""))
    if len(bounds) != 4:
        continue
    left, top, right, bottom = map(int, bounds)
    if left >= right or top >= bottom:
        continue
    for key in ("text", "content-desc"):
        label = node.get(key, "").replace("\u200b", "").strip().lower()
        if label:
            nodes.append((label, (left + right) // 2, (top + bottom) // 2))

def target(action, x, y):
    print(action, x, y)
    sys.exit(0)

if step in ("home", "open"):
    nodes.sort(key=lambda n: (n[2], n[1]))
    for label, _, row_y in nodes:
        if label != "io.github.libreluoka.rish":
            continue
        # ItemRow places the action strip immediately below the package name.
        for text, x, y in nodes:
            if y <= row_y:
                continue
            if re.fullmatch(r"[\w-]+(?:\.[\w-]+)+", text):
                break
            if text in ("open", "打开"):
                target("open", x, y)
        sys.exit(1)
    if step == "home":
        for label, x, y in reversed(nodes):
            if ("scripts & apps" in label or "脚本与应用" in label
                    or re.fullmatch(r"\d+\s+items", label)
                    or re.fullmatch(r"\d+\s*项", label)
                    or label in ("apps", "应用")):
                target("home", x, y)
else:
    if step == "allow" and not any(label == "com.termux" for label, _, _ in nodes):
        sys.exit(1)
    labels = ("share zip archive", "分享压缩包") if step == "share" else ("allow", "允许")
    for label, x, y in nodes:
        if label in labels:
            target(step, x, y)
sys.exit(1)
PY
}

share_snapshot() {
  adb -s "$device" shell "run-as '$manager' sh -c '
    for dir in cache/script-share $share_root; do
      if test -d \"\$dir\"; then echo \"\$dir\"; fi
    done
    if test -d $share_root; then find $share_root -mindepth 1 -maxdepth 1; fi'" | tr -d '\r'
}

cleanup_rish_share() {
  [[ -n "$staged_dir" ]] || return 0
  adb -s "$device" shell run-as "$manager" rm -f "$staged_dir/libreluoka-rish.zip" || return 1
  adb -s "$device" shell run-as "$manager" rmdir "$staged_dir" || return 1
  local dir
  for dir in "$share_root" cache/script-share; do
    if ! grep -Fxq "$dir" "$evidence/share-before.txt"; then
      adb -s "$device" shell "run-as '$manager' sh -c '
        if test -d $dir && test -z \"\$(ls -A $dir)\"; then rmdir $dir; fi'" || return 1
    fi
  done
}

export_rish() {
  local step=home action x y dir candidate
  share_snapshot >"$evidence/share-before.txt"
  adb -s "$device" shell am start -S -W -n "$manager/io.github.libreluoka.naruru.NaruruActivity" \
    >"$evidence/export-activity.txt"
  for _ in $(seq 1 30); do
    if read -r action x y < <(rish_ui_target "$step"); then
      adb -s "$device" shell input tap "$x" "$y"
      case "$action" in
        home) step=open ;;
        open) step=share ;;
        share) chooser_created=1; break ;;
      esac
    fi
    sleep 1
  done
  [[ "$chooser_created" == 1 ]] || fail "rish UI timed out at $step"
  for _ in $(seq 1 30); do
    share_snapshot >"$evidence/share-after.txt"
    candidate=
    while IFS= read -r dir; do
      [[ "$dir" == "$share_root/"* && "${dir##*/}" =~ ^[0-9a-f-]{36}$ ]] || continue
      if grep -Fxq "$dir" "$evidence/share-before.txt"; then continue; fi
      if adb -s "$device" shell run-as "$manager" test -s "$dir/libreluoka-rish.zip"; then
        [[ -z "$candidate" ]] || fail "ambiguous new rish archives"
        candidate="$dir"
      fi
    done <"$evidence/share-after.txt"
    staged_dir="$candidate"
    adb -s "$device" shell dumpsys activity activities >"$evidence/activities.txt"
    if [[ -n "$staged_dir" ]] && grep -E '(topResumedActivity|mResumedActivity).*(ResolverActivity|ChooserActivity|android.intent.action.CHOOSER)' \
        "$evidence/activities.txt" >/dev/null; then
      adb -s "$device" exec-out run-as "$manager" cat "$staged_dir/libreluoka-rish.zip" >"$temporary_zip"
      dismiss_created_chooser
      return
    fi
    sleep 1
  done
  fail "missing new rish archive or foreground share chooser"
}

verify_rish_export() {
  python3 - "$temporary_zip" naruru/build/outputs/apk/debug/naruru-debug.apk \
      >"$evidence/payload-identity.txt" <<'PY'
import hashlib
import io
import sys
import zipfile

with zipfile.ZipFile(sys.argv[1]) as archive, zipfile.ZipFile(sys.argv[2]) as apk:
    if sorted(archive.namelist()) != ["rish", "rish_shizuku.dex"]:
        sys.exit("Unexpected rish export entries")
    script = archive.read("rish").decode()
    for command in ('DEX="$BASEDIR/rish_shizuku.dex"', 'chmod 400 "$DEX"',
                    'export CLASSPATH="$DEX"',
                    'exec /system/bin/app_process /system/bin io.github.libreluoka.rish.RishMain "$@"'):
        if command not in script:
            sys.exit("Missing launcher command: " + command)
    if "LIBRELUOKA_RISH_CAPABILITY" in script:
        sys.exit("Unexpected embedded capability")
    payload = archive.read("rish_shizuku.dex")
    with zipfile.ZipFile(io.BytesIO(apk.read("assets/builtin_scripts/rish.zip"))) as builtin:
        if payload != builtin.read("assets/rish_shizuku.dex"):
            sys.exit("Export differs from built-in rish payload")
with zipfile.ZipFile(io.BytesIO(payload)) as bundle:
    if bundle.getinfo("classes.dex").compress_type != zipfile.ZIP_STORED:
        sys.exit("Compressed classes.dex")
    lib_abis = sorted({
        parts[1]
        for name in bundle.namelist()
        if (parts := name.split("/"))
        and len(parts) == 3
        and parts[0] == "lib"
        and parts[2] == "liblibreluoka_rish.so"
    })
    if not lib_abis:
        sys.exit("No rish native libraries in bundle")
    unexpected_abis = [abi for abi in lib_abis if abi not in ("arm64-v8a", "x86_64")]
    if unexpected_abis:
        sys.exit("Unexpected rish ABIs: " + ", ".join(unexpected_abis))
print(hashlib.sha256(payload).hexdigest(), "rish_shizuku.dex", ",".join(lib_abis))
PY
}

manager_chooser_task() {
  adb -s "$device" shell dumpsys activity activities |
    grep -E '(topResumedActivity|mResumedActivity).*(ResolverActivity|ChooserActivity|android.intent.action.CHOOSER)' || true
}

dismiss_created_chooser() {
  [[ "$chooser_created" == 1 ]] || return 0
  if [[ -n "$(manager_chooser_task)" ]]; then
    adb -s "$device" shell input keyevent BACK || return 1
  fi
  chooser_created=0
}

if [[ "${BASH_SOURCE[0]}" != "$0" ]]; then return 0; fi

trap 'echo "FAIL: line $LINENO: $BASH_COMMAND" >&2' ERR

if [[ $# -ne 1 ]]; then
  echo "usage: $0 DEVICE" >&2
  exit 2
fi
device="$1"
source scripts/device-test-lib.sh
device_test_preflight "$device"

manager=moe.shizuku.privileged.api
evidence="build/device-evidence/rish-export-$(date -u +%Y%m%dT%H%M%SZ)"
temporary_zip="$(mktemp /tmp/libreluoka-rish-export.XXXXXXXX.zip)"
mkdir -p "$evidence"

fail() { echo "FAIL: $*" >&2; exit 1; }

cleanup() {
  local status=$?
  local cleanup_failed=0
  trap - EXIT INT TERM
  dismiss_created_chooser || { status=1; cleanup_failed=1; }
  adb -s "$device" shell am force-stop "$manager" || { status=1; cleanup_failed=1; }
  cleanup_rish_share || { status=1; cleanup_failed=1; }
  rm -f "$temporary_zip"
  if ! device_state_restore 0 "$cleanup_failed" defer; then { status=1; cleanup_failed=1; }; fi
  adb -s "$device" shell pm list packages | sort >"$evidence/packages-after.txt" || { status=1; cleanup_failed=1; }
  diff -u "$evidence/packages-before.txt" "$evidence/packages-after.txt" \
    >"$evidence/package-diff.txt" || { status=1; cleanup_failed=1; }
  printf '%s\n' "$status" >"$evidence/exit-code.txt"
  echo "rish export evidence: $evidence (exit=$status)"
  device_state_finish_restore "$status" "$cleanup_failed" || status=1
  exit "$status"
}

[[ "$(adb -s "$device" shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]] \
  || fail "API 37 device required"
[[ "$(adb -s "$device" shell getprop ro.boot.qemu.avd_name | tr -d '\r')" \
    == LibreLuoka_R1_Debug ]] || fail "dedicated LibreLuoka_R1_Debug AVD required"
[[ -z "$(hybrid_server_pids "$device")" ]] || fail "refusing to test beside a running server"
[[ -z "$(manager_chooser_task)" ]] || fail "refusing to replace an existing Naruru share chooser"

adb -s "$device" shell pm list packages | sort >"$evidence/packages-before.txt"
adb -s "$device" shell getprop ro.build.fingerprint >"$evidence/fingerprint.txt"
device_state_begin "$device"
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
device_state_snapshot_package "$device" "$manager"
install_replace_or_reinstall "$device" "$manager" \
  naruru/build/outputs/apk/debug/naruru-debug.apk >"$evidence/install.txt"

export_rish
verify_rish_export
unzip -t "$temporary_zip" >"$evidence/zip-test.txt"
unzip -l "$temporary_zip" >"$evidence/zip-list.txt"
sha256sum "$temporary_zip" >"$evidence/archive-sha256.txt"

echo "PASS: rish launcher, APK payload identity, 64-bit ABIs and Android share chooser"

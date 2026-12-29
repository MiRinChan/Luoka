#!/usr/bin/env bash
set -euo pipefail

fail() {
  echo "$1" >&2
  exit 1
}

source_file="src/server/starter.cpp"
ui_file="naruru/src/main/java/io/github/libreluoka/naruru/ui/NaruruUiState.kt"
bridge_file="naruru/src/main/java/io/github/libreluoka/naruru/NaruruBridge.java"
legacy_script="naruru/src/main/assets/start.sh"

[[ ! -e "$legacy_script" ]] || fail "deprecated start.sh must remain removed: $legacy_script"
rg -Fq 'libluoka_starter.so' "$ui_file" || fail "ADB_START_COMMAND must reference libluoka_starter.so"
rg -Fq 'NaruruAssets.getStarterFile' "$bridge_file" || fail "startRootServer must use NaruruAssets.getStarterFile"

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

starter="$tmp_dir/luoka_starter"
cxx="${CXX:-c++}"
zlib_cflags=()
zlib_ldflags=(-lz)
if [[ -n "${ZLIB_INCLUDE_DIR:-}" ]]; then
  zlib_cflags+=(-I"$ZLIB_INCLUDE_DIR")
fi
if [[ -n "${ZLIB_LIB_DIR:-}" ]]; then
  zlib_ldflags=(-L"$ZLIB_LIB_DIR" "-Wl,-rpath,$ZLIB_LIB_DIR" -lz)
elif command -v pkg-config >/dev/null 2>&1 && pkg-config --exists zlib 2>/dev/null; then
  read -r -a zlib_cflags <<<"$(pkg-config --cflags zlib)"
  read -r -a zlib_ldflags <<<"$(pkg-config --libs zlib)"
elif [[ ! -f /usr/include/zlib.h ]] && compgen -G '/nix/store/*-zlib-*-dev/include/zlib.h' >/dev/null; then
  zdev="$(ls -d /nix/store/*-zlib-*-dev 2>/dev/null | head -n 1)"
  for zlib_so in /nix/store/*-zlib-*/lib/libz.so; do
    [[ -f "$zlib_so" ]] || continue
    if readelf -h "$zlib_so" 2>/dev/null | grep -q 'ELF64'; then
      zdir="$(dirname "$zlib_so")"
      zlib_cflags+=(-I"$zdev/include")
      zlib_ldflags=(-L"$zdir" "-Wl,-rpath,$zdir" -lz)
      break
    fi
  done
fi
"$cxx" -std=c++20 -Wall -Wextra -Werror -DLIBRELUOKA_ABI='"x86_64"' "${zlib_cflags[@]}" "$source_file" "${zlib_ldflags[@]}" -o "$starter"

# Fake app_process that logs ready and stays alive briefly or exits with 99.
mkdir -p "$tmp_dir/bin"
cat > "$tmp_dir/bin/app_process" <<'EOF'
#!/bin/sh
echo "server running; pid=$$"
sleep 2
EOF
chmod +x "$tmp_dir/bin/app_process"

run_starter() {
  env \
    PATH="$tmp_dir/bin:$PATH" \
    LUOKA_STARTER_HYBRID_DEX="$tmp_dir/hybrid.dex" \
    LUOKA_STARTER_HYBRID_SO="$tmp_dir/libserver.so" \
    LUOKA_STARTER_PROCESS_LAUNCHER="$tmp_dir/launcher" \
    LUOKA_STARTER_LOG_FILE="$tmp_dir/server.log" \
    LUOKA_STARTER_PID_FILE="$tmp_dir/server.pid" \
    LUOKA_STARTER_LOCK_DIR="$tmp_dir/server.lock" \
    LUOKA_STARTER_TIMEOUT_TICKS=30 \
    "$starter" "$@"
}

# 1. Unknown option and invalid flag combinations rejected.
set +e
out="$(run_starter --bogus 2>&1)"; st=$?
set -e
[[ "$st" -eq 1 && "$out" == *"Unknown option"* ]] || fail "expected unknown option failure, got $st: $out"

set +e
out="$(run_starter --if-stopped --stop 2>&1)"; st=$?
set -e
[[ "$st" -eq 1 && "$out" == *"cannot be combined"* ]] || fail "expected flag conflict failure, got $st: $out"

# 2. Invalid ABI marker rejected.
mkdir -p "$tmp_dir/app-files"
printf '../evil\n' > "$tmp_dir/app-files/hybrid_abi"
set +e
out="$(run_starter --app-files="$tmp_dir/app-files" 2>&1)"; st=$?
set -e
[[ "$st" -eq 3 && "$out" == *"invalid ABI marker"* ]] || fail "expected invalid ABI failure, got $st: $out"

# 3. Missing artifacts rejected with exit 2.
rm -rf "$tmp_dir/app-files"
set +e
out="$(run_starter 2>&1)"; st=$?
set -e
[[ "$st" -eq 2 && "$out" == *"canonical hybrid artifacts missing"* ]] || fail "expected missing artifacts failure, got $st: $out"

# 4. Symlink at LOG_FILE must NOT truncate or overwrite the target file!
victim="$tmp_dir/victim.txt"
printf 'SAFE_CONTENT\n' > "$victim"
ln -sf "$victim" "$tmp_dir/server.log"
printf 'dex' > "$tmp_dir/hybrid.dex"
printf 'so' > "$tmp_dir/libserver.so"
printf '#!/bin/sh\n' > "$tmp_dir/launcher"
chmod 0555 "$tmp_dir/launcher"

out="$(run_starter --background --all 2>&1)"
[[ "$out" == *"Server ready in background"* ]] || fail "starter failed background launch: $out"
[[ "$(cat "$victim")" == "SAFE_CONTENT" ]] || fail "symlink target was clobbered!"
[[ ! -L "$tmp_dir/server.log" ]] || fail "server.log remained a symlink!"

# 5. --if-stopped retains running server; --stop terminates it cleanly.
out="$(run_starter --if-stopped 2>&1)"
[[ "$out" == *"retained existing service"* ]] || fail "--if-stopped did not retain running server: $out"

out="$(run_starter --stop 2>&1)"
[[ "$out" == *"Server stopped"* ]] || fail "--stop did not stop server: $out"

# 6. Direct APK ZIP extraction (deflated & stored entries).
chmod 0644 "$tmp_dir/hybrid.dex" "$tmp_dir/libserver.so" "$tmp_dir/launcher"
rm -f "$tmp_dir/hybrid.dex" "$tmp_dir/libserver.so" "$tmp_dir/launcher"
python3 - "$tmp_dir/fake-base.apk" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'w') as zf:
    zf.writestr('assets/libreluoka_hybrid.dex', b'DEXBYTES', compress_type=zipfile.ZIP_DEFLATED)
    zf.writestr('assets/server/x86_64/liblibreluoka_server_jni.so', b'SOBYTES', compress_type=zipfile.ZIP_STORED)
    zf.writestr('assets/server/x86_64/libreluoka_process_launcher', b'LAUNCHERBYTES', compress_type=zipfile.ZIP_DEFLATED)
PY

out="$(run_starter --apk="$tmp_dir/fake-base.apk" --background --all 2>&1)"
[[ "$out" == *"Server ready in background"* ]] || fail "APK extraction launch failed: $out"
[[ "$(cat "$tmp_dir/hybrid.dex")" == "DEXBYTES" ]] || fail "extracted dex mismatch"
[[ "$(cat "$tmp_dir/libserver.so")" == "SOBYTES" ]] || fail "extracted so mismatch"
[[ "$(cat "$tmp_dir/launcher")" == "LAUNCHERBYTES" ]] || fail "extracted launcher mismatch"
[[ "$(stat -c %a "$tmp_dir/hybrid.dex")" == "444" ]] || fail "dex not read-only"
[[ "$(stat -c %a "$tmp_dir/launcher")" == "555" ]] || fail "launcher not 0555"
run_starter --stop >/dev/null

# A ready log alone must not leave an untracked service running.
mkdir "$tmp_dir/server.pid"
set +e
out="$(run_starter --background 2>&1)"; st=$?
set -e
[[ "$st" -eq 3 && "$out" == *"could not record background process identity"* ]] ||
  fail "starter accepted missing process metadata: $st: $out"
pid="$(sed -n 's/^server running; pid=//p' "$tmp_dir/server.log")"
[[ "$pid" =~ ^[0-9]+$ ]] && ! kill -0 "$pid" 2>/dev/null ||
  fail "untracked server still running or missing test PID"
rmdir "$tmp_dir/server.pid"

echo "native starter binary tests passed"

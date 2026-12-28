#!/usr/bin/env bash
set -euo pipefail

source_file="naruru/src/main/assets/start.sh"
bridge_file="naruru/src/main/java/io/github/libreluoka/naruru/NaruruBridge.java"
ui_file="naruru/src/main/java/io/github/libreluoka/naruru/ui/NaruruUiState.kt"
legacy_server_file="naruru/src/main/java/io/github/libreluoka/naruru/server/ShizukuServer.java"

fail() {
  echo "$1" >&2
  exit 1
}

required_script_patterns=(
  'BACKGROUND=1'
  '--foreground'
  '--background'
  '--stop'
  '--handoff-shell'
  '--all'
  '--grants=*'
  '--authority=*|--redeliver-ms=*'
  'HYBRID_DEX="/data/local/tmp/libreluoka_hybrid.dex"'
  'HYBRID_SO="/data/local/tmp/liblibreluoka_server_jni.so"'
  'PROCESS_LAUNCHER="/data/local/tmp/libreluoka_process_launcher"'
  'HYBRID_SERVER_CLASS="io.github.libreluoka.server.LibreLuokaHybridServer"'
  'run_background'
  '"$@" >> "$LOG_FILE" 2>&1 &'
  'PID_FILE="/data/local/tmp/libreluoka_server.pid"'
  'LOCK_DIR="/data/local/tmp/libreluoka_server.lock"'
  'PROC_ROOT="/proc"'
  'process_start_time'
  'write_pid_metadata'
  'server running; pid=$pid'
  'server exited before ready'
  'stop_existing_for_mode_switch'
  'APP_FILES="/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files"'
  'deploy_artifact'
  'chmod 0444 "$HYBRID_DEX" "$HYBRID_SO"'
  'chmod 0555 "$PROCESS_LAUNCHER"'
  'Canonical server already running'
  'canonical hybrid artifacts missing'
  'exit 2'
)

for pattern in "${required_script_patterns[@]}"; do
  if ! rg -Fq -- "$pattern" "$source_file"; then
    echo "missing start.sh background pattern: $pattern" >&2
    exit 1
  fi
done

for forbidden_pattern in \
  'PROBE_SERVER_CLASS' \
  'USE_PROBE' \
  'APK_PATH' \
  '-Djava.class.path=' \
  'Falling back to probe-only server' \
  'Third-party compatibility is limited.'; do
  if rg -Fq -- "$forbidden_pattern" "$source_file"; then
    echo "default start must not silently fall back to probe-only: $forbidden_pattern" >&2
    exit 1
  fi
done

if [[ -e "$legacy_server_file" ]]; then
  fail "legacy Naruru probe server still exists: $legacy_server_file"
fi

mapfile -t launch_lines < <(
  rg '^[[:space:]]*(run_background|exec).*app_process' "$source_file"
)
if ((${#launch_lines[@]} != 2)); then
  fail "start.sh must have exactly one foreground and one background canonical launch"
fi
for launch_line in "${launch_lines[@]}"; do
  if [[ "$launch_line" != *'"$HYBRID_SERVER_CLASS"'* ]]; then
    fail "start.sh contains a non-canonical app_process launch: $launch_line"
  fi
done

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT
marker="$tmp_dir/app-process-invoked"
test_script="$tmp_dir/start.sh"
mkdir -p "$tmp_dir/bin"
sed \
  -e "s|^HYBRID_DEX=.*|HYBRID_DEX=\"$tmp_dir/missing-hybrid.dex\"|" \
  -e "s|^HYBRID_SO=.*|HYBRID_SO=\"$tmp_dir/missing-hybrid.so\"|" \
  -e "s|^PROCESS_LAUNCHER=.*|PROCESS_LAUNCHER=\"$tmp_dir/missing-launcher\"|" \
  -e "s|^LOG_FILE=.*|LOG_FILE=\"$tmp_dir/server.log\"|" \
  -e "s|^PID_FILE=.*|PID_FILE=\"$tmp_dir/server.pid\"|" \
  -e "s|^PROC_ROOT=.*|PROC_ROOT=\"$tmp_dir/proc\"|" \
  -e "s|^APP_FILES=.*|APP_FILES=\"$tmp_dir/app-files\"|" \
  -e "s|^LOCK_DIR=.*|LOCK_DIR=\"$tmp_dir/server.lock\"|" \
  -e 's|^START_TIMEOUT_TICKS=.*|START_TIMEOUT_TICKS=5|' \
  "$source_file" > "$test_script"
printf '%s\n' \
  '#!/bin/sh' \
  ': > "$APP_PROCESS_MARKER"' \
  'exit 99' > "$tmp_dir/bin/app_process"
chmod +x "$tmp_dir/bin/app_process"

assert_prelaunch_failure() {
  local expected_status="$1"
  local expected_message="$2"
  shift 2
  local output
  local status

  rm -f "$marker"
  set +e
  output="$(
    PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
      /bin/sh "$test_script" "$@" 2>&1
  )"
  status=$?
  set -e

  if [[ "$status" -ne "$expected_status" ]]; then
    printf '%s\n' "$output" >&2
    fail "start.sh returned $status, expected $expected_status for: $*"
  fi
  if [[ "$output" != *"$expected_message"* ]]; then
    printf '%s\n' "$output" >&2
    fail "start.sh did not report '$expected_message' for: $*"
  fi
  if [[ -e "$marker" ]]; then
    fail "start.sh invoked app_process before rejecting: $*"
  fi
}

assert_prelaunch_failure 1 'Unknown option' --probe
assert_prelaunch_failure 1 'Unknown option' --not-supported
assert_prelaunch_failure 1 'app-files must be absolute' --app-files=relative
assert_prelaunch_failure 1 'cannot be combined' --if-stopped --stop
assert_prelaunch_failure 1 'cannot be combined' --handoff-shell --if-stopped
if [[ "$(id -u)" -ne 0 ]]; then
  assert_prelaunch_failure 5 'shell handoff requires uid=0' --handoff-shell
fi
assert_prelaunch_failure 2 'canonical hybrid artifacts missing' --foreground

mkdir -p "$tmp_dir/proc/4242"
printf '/system/bin/app_process\0/system/bin\0LibreLuokaHybridServer\0--all\0' \
  > "$tmp_dir/proc/4242/cmdline"
printf '4242 (app_process) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 777\n' \
  > "$tmp_dir/proc/4242/stat"
printf 'Uid:\t%s\t%s\t%s\t%s\n' "$(id -u)" "$(id -u)" "$(id -u)" "$(id -u)" \
  > "$tmp_dir/proc/4242/status"
printf '4242 777 %s\n' "$(id -u)" > "$tmp_dir/server.pid"
rm -f "$marker"
# An explicit start stops an existing server of the same UID and relaunches.
set +e
already_running_output="$(
  PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
    /bin/sh "$test_script" --background 2>&1
)"
set -e
if [[ "$already_running_output" != *'Restarting canonical server: pid=4242'* ]]; then
  printf '%s\n' "$already_running_output" >&2
  fail "start.sh did not restart the existing canonical process"
fi

# Restore fake server metadata for the automatic (--if-stopped) test.
mkdir -p "$tmp_dir/proc/4242"
printf '/system/bin/app_process\0/system/bin\0LibreLuokaHybridServer\0--all\0' \
  > "$tmp_dir/proc/4242/cmdline"
printf '4242 (app_process) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 777\n' \
  > "$tmp_dir/proc/4242/stat"
rm -f "$marker"

# An automatic root attempt must preserve an existing server of another UID.
printf 'Uid:\t2000\t2000\t2000\t2000\n' > "$tmp_dir/proc/4242/status"
printf '4242 777 2000\n' > "$tmp_dir/server.pid"
automatic_output="$(PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
  /bin/sh "$test_script" --if-stopped --background 2>&1)"
[[ "$automatic_output" == *'Automatic startup retained existing service'* ]] \
  || fail "automatic startup attempted a mode switch"
[[ ! -e "$marker" && "$(cat "$tmp_dir/server.pid")" == '4242 777 2000' ]] \
  || fail "automatic startup changed the existing service"

mkdir -p "$tmp_dir/proc/4243"
printf '/system/bin/app_process\0/system/bin\0SomeOtherServer\0' \
  > "$tmp_dir/proc/4243/cmdline"
printf '4243\n' > "$tmp_dir/server.pid"
assert_prelaunch_failure 2 'canonical hybrid artifacts missing' --foreground
if [[ -e "$tmp_dir/server.pid" ]]; then
  fail "start.sh did not remove a stale PID file"
fi

rm -f "$tmp_dir/server.pid"
mkdir "$tmp_dir/server.lock"
printf '4242 777\n' > "$tmp_dir/server.lock/owner"
lock_output="$(PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" /bin/sh "$test_script" --background 2>&1 || true)"
if [[ "$lock_output" != *"another startup is in progress"* ]]; then
  fail "start.sh did not reject a competing startup lock"
fi
rm -f "$tmp_dir/server.lock/owner"
rmdir "$tmp_dir/server.lock"

mkdir "$tmp_dir/server.lock"
printf '4242 778\n' > "$tmp_dir/server.lock/owner"
assert_prelaunch_failure 2 'canonical hybrid artifacts missing' --background
if [[ -e "$tmp_dir/server.lock" ]]; then
  fail "start.sh did not recover and clean a stale lock"
fi


touch "$tmp_dir/missing-hybrid.dex" "$tmp_dir/missing-hybrid.so" \
  "$tmp_dir/missing-launcher"
chmod +x "$tmp_dir/missing-launcher"
rm -f "$marker"
set +e
PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
  /bin/sh "$test_script" --foreground >/dev/null 2>&1
launch_status=$?
set -e
if [[ "$launch_status" -ne 99 || ! -e "$marker" ]]; then
  fail "start.sh did not launch after every canonical artifact became ready"
fi

rm -f "$marker" "$tmp_dir/server.pid"
rm -f "$tmp_dir/server.lock/owner"
rmdir "$tmp_dir/server.lock" 2>/dev/null || true
set +e
background_output="$(
  PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
    /bin/sh "$test_script" --background 2>&1
)"
background_status=$?
set -e
if [[ "$background_status" -eq 0 ]] ||
    [[ "$background_output" != *'server exited before'* ]]; then
  printf '%s\n' "$background_output" >&2
  fail "start.sh reported success for an immediately exiting background child"
fi
if [[ "$(stat -c '%a' "$tmp_dir/missing-hybrid.dex")" != 444 ]] ||
    [[ "$(stat -c '%a' "$tmp_dir/missing-hybrid.so")" != 444 ]] ||
    [[ "$(stat -c '%a' "$tmp_dir/missing-launcher")" != 555 ]]; then
  fail "start.sh did not make every dynamic artifact read-only"
fi

rm -f "$tmp_dir/missing-hybrid.dex" "$tmp_dir/missing-hybrid.so" \
  "$tmp_dir/missing-launcher" "$marker"
private_files="$tmp_dir/device protected files"
mkdir -p "$private_files/server/x86_64"
printf 'x86_64\n' > "$private_files/hybrid_abi"
printf 'fresh-dex\n' > "$private_files/libreluoka_hybrid.dex"
printf 'fresh-so\n' > "$private_files/server/x86_64/liblibreluoka_server_jni.so"
printf 'fresh-launcher\n' > "$private_files/server/x86_64/libreluoka_process_launcher"
set +e
PATH="$tmp_dir/bin:$PATH" APP_PROCESS_MARKER="$marker" \
  /bin/sh "$test_script" --foreground --app-files="$private_files" >/dev/null 2>&1
deploy_status=$?
set -e
if [[ "$deploy_status" -ne 99 ]] ||
    [[ "$(sed -n '1p' "$tmp_dir/missing-hybrid.dex")" != 'fresh-dex' ]] ||
    [[ "$(sed -n '1p' "$tmp_dir/missing-hybrid.so")" != 'fresh-so' ]] ||
    [[ "$(sed -n '1p' "$tmp_dir/missing-launcher")" != 'fresh-launcher' ]]; then
  fail "start.sh did not atomically refresh artifacts from app files"
fi

if ! rg -Fq '"sh '\''" + startScript.getAbsolutePath() + "'\'' --background --all"' \
    "$bridge_file"; then
  fail "root start does not reuse the canonical start.sh path"
fi
if rg -Fq 'CLASSPATH=' "$bridge_file"; then
  fail "root start still contains a second direct app_process launch path"
fi

if ! rg -Fq 'start.sh --background --all' "$ui_file"; then
  echo "UI start command does not advertise background --all start" >&2
  exit 1
fi

echo "naruru start checks passed"

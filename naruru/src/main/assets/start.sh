#!/system/bin/sh
# LibreLuoka server start script
# Usage:
#   adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/start.sh
#   adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/start.sh --foreground

HYBRID_SERVER_CLASS="io.github.libreluoka.server.LibreLuokaHybridServer"
HYBRID_SERVER_LEGACY_CLASS="LibreLuokaHybridServer"
HYBRID_DEX="/data/local/tmp/libreluoka_hybrid.dex"
HYBRID_SO="/data/local/tmp/liblibreluoka_server_jni.so"
PROCESS_LAUNCHER="/data/local/tmp/libreluoka_process_launcher"
LOG_FILE="/data/local/tmp/libreluoka_server.log"
PID_FILE="/data/local/tmp/libreluoka_server.pid"
LOCK_DIR="/data/local/tmp/libreluoka_server.lock"
GRANTS_FILE="/data/local/tmp/libreluoka_grants_persist.txt"
PROC_ROOT="/proc"
DEFAULT_APP_FILES="/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files"
APP_FILES="/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files"
APP_FILES_EXPLICIT=0
BACKGROUND=1
STOP_ONLY=0
HANDOFF_SHELL=0
IF_STOPPED=0
SERVER_ARGS="--all"
START_TIMEOUT_TICKS=100

echo "[Luoka] Starting server..."

while [ "$#" -gt 0 ]; do
    case "$1" in
        --foreground)
            BACKGROUND=0
            ;;
        --background)
            BACKGROUND=1
            ;;
        --stop)
            STOP_ONLY=1
            ;;
        --handoff-shell)
            STOP_ONLY=1
            HANDOFF_SHELL=1
            ;;
        --all)
            # Enabled by default; accept the option for explicit callers.
            ;;
        --if-stopped)
            IF_STOPPED=1
            ;;
        --app-files=*)
            APP_FILES="${1#--app-files=}"
            APP_FILES_EXPLICIT=1
            case "$APP_FILES" in
                /*) ;;
                *) echo "[Luoka] ERROR: app-files must be absolute"; exit 1 ;;
            esac
            ;;
        --grants=*)
            GRANTS_FILE="${1#--grants=}"
            SERVER_ARGS="$SERVER_ARGS $1"
            ;;
        --authority=*|--redeliver-ms=*)
            SERVER_ARGS="$SERVER_ARGS $1"
            ;;
        *)
            echo "[Luoka] ERROR: Unknown option: $1"
            exit 1
            ;;
    esac
    shift
done

if [ "$IF_STOPPED" -eq 1 ] && [ "$STOP_ONLY" -eq 1 ]; then
    echo "[Luoka] ERROR: --if-stopped cannot be combined with a stop operation"
    exit 1
fi

if [ "$APP_FILES_EXPLICIT" -eq 0 ] && [ "$APP_FILES" = "$DEFAULT_APP_FILES" ]; then
    # Auto-detect when invoked from either .../files/start.sh or the mirrored .../start.sh.
    case "$0" in
        */*)
            SCRIPT_DIR="${0%/*}"
            SCRIPT_DIR="$(cd "$SCRIPT_DIR" 2>/dev/null && pwd || printf '%s' "$SCRIPT_DIR")"
            if [ -f "$SCRIPT_DIR/hybrid_abi" ]; then
                APP_FILES="$SCRIPT_DIR"
            elif [ -f "$SCRIPT_DIR/files/hybrid_abi" ]; then
                APP_FILES="$SCRIPT_DIR/files"
            fi
            ;;
    esac
fi

echo "[Luoka] UID: $(id -u), PID: $$"

deploy_artifact() {
    source_path="$1"
    target_path="$2"
    target_mode="$3"
    temporary_path="${target_path}.new.$$"
    rm -f "$temporary_path"
    if ! cp "$source_path" "$temporary_path" ||
            ! chmod "$target_mode" "$temporary_path" ||
            ! mv -f "$temporary_path" "$target_path"; then
        rm -f "$temporary_path"
        return 1
    fi
}

process_start_time() {
    process_pid="$1"
    [ -r "$PROC_ROOT/$process_pid/stat" ] || return 1
    sed 's/^[^)]*) //' "$PROC_ROOT/$process_pid/stat" 2>/dev/null |
        awk '{print $20}'
}

process_uid() {
    process_pid="$1"
    [ -r "$PROC_ROOT/$process_pid/status" ] || return 1
    sed -n 's/^Uid:[[:space:]]*\([0-9][0-9]*\).*/\1/p' \
        "$PROC_ROOT/$process_pid/status" 2>/dev/null
}

canonical_process_running() {
    [ -f "$PID_FILE" ] || return 1
    set -- $(sed -n '1p' "$PID_FILE" 2>/dev/null)
    existing_pid="${1:-}"
    saved_start_time="${2:-}"
    saved_uid="${3:-}"
    case "$existing_pid" in
        ''|*[!0-9]*)
            return 1
            ;;
    esac
    [ -r "$PROC_ROOT/$existing_pid/cmdline" ] || return 1
    existing_cmdline="$(tr '\000' ' ' < "$PROC_ROOT/$existing_pid/cmdline" 2>/dev/null)" ||
        return 1
    case "$existing_cmdline" in
        *"$HYBRID_SERVER_CLASS"*|*"$HYBRID_SERVER_LEGACY_CLASS"*)
            current_start_time="$(process_start_time "$existing_pid")" || return 1
            current_uid="$(process_uid "$existing_pid")" || return 1
            if [ -n "$saved_start_time" ] && [ "$saved_start_time" != "$current_start_time" ]; then
                return 1
            fi
            if [ -n "$saved_uid" ] && [ "$saved_uid" != "$current_uid" ]; then
                return 1
            fi
            EXISTING_PID="$existing_pid"
            EXISTING_START_TIME="$current_start_time"
            EXISTING_UID="$current_uid"
            echo "[Luoka] Canonical server already running: pid=$existing_pid uid=$current_uid"
            return 0
            ;;
    esac
    return 1
}

stop_existing_server() {
    echo "$1"
    if ! kill "$EXISTING_PID" 2>/dev/null; then
        echo "[Luoka] ERROR: cannot stop existing server pid=$EXISTING_PID uid=$EXISTING_UID"
        return 1
    fi
    stop_tick=0
    while kill -0 "$EXISTING_PID" 2>/dev/null; do
        stop_tick=$((stop_tick + 1))
        if [ "$stop_tick" -ge 50 ]; then
            echo "[Luoka] ERROR: existing server did not stop"
            return 1
        fi
        sleep 0.1
    done
    rm -f "$PID_FILE"
}

stop_existing_for_mode_switch() {
    stop_existing_server \
        "[Luoka] Switching server uid from $EXISTING_UID to $CURRENT_UID"
}

stop_existing_on_request() {
    if [ "$CURRENT_UID" != 0 ] && [ "$CURRENT_UID" != "$EXISTING_UID" ]; then
        echo "[Luoka] ERROR: uid=$CURRENT_UID cannot stop server uid=$EXISTING_UID"
        return 1
    fi
    stop_existing_server \
        "[Luoka] Stopping canonical server: pid=$EXISTING_PID uid=$EXISTING_UID"
}

prepare_shell_handoff() {
    [ "$HANDOFF_SHELL" -eq 1 ] || return 0
    if [ "$CURRENT_UID" != 0 ]; then
        echo "[Luoka] ERROR: shell handoff requires uid=0"
        return 1
    fi
    if ! rm -f "$HYBRID_DEX" "$HYBRID_SO" "$PROCESS_LAUNCHER" "$LOG_FILE"; then
        echo "[Luoka] ERROR: could not clear root-owned deployment files"
        return 1
    fi
    if [ -e "$GRANTS_FILE" ] &&
            { ! chown 2000:2000 "$GRANTS_FILE" || ! chmod 0600 "$GRANTS_FILE"; }; then
        echo "[Luoka] ERROR: could not hand grant state to uid=2000"
        return 1
    fi
    echo "[Luoka] Deployment state prepared for uid=2000"
}

lock_dir_recent() {
    lock_now="$(date +%s 2>/dev/null || true)"
    lock_mtime="$(stat -c %Y "$LOCK_DIR" 2>/dev/null || true)"
    case "$lock_now:$lock_mtime" in
        *[!0-9:]*|:|*:)
            return 0
            ;;
    esac
    [ $((lock_now - lock_mtime)) -lt 30 ]
}

lock_owner_active() {
    [ -f "$LOCK_DIR/owner" ] || { lock_dir_recent; return $?; }
    set -- $(sed -n '1p' "$LOCK_DIR/owner" 2>/dev/null)
    lock_pid="${1:-}"
    lock_start_time="${2:-}"
    case "$lock_pid:$lock_start_time" in
        *[!0-9:]*|:|*:)
            lock_dir_recent
            return $?
            ;;
    esac
    current_lock_start="$(process_start_time "$lock_pid")" || return 1
    [ "$current_lock_start" = "$lock_start_time" ]
}

cleanup_lock() {
    rm -f "${PID_FILE}.new.$$"
    rm -f "$LOCK_DIR/owner"
    rmdir "$LOCK_DIR" 2>/dev/null || true
}

acquire_lock() {
    if mkdir "$LOCK_DIR" 2>/dev/null; then
        lock_self_start="$(process_start_time $$ 2>/dev/null || true)"
        echo "$$ $lock_self_start" > "$LOCK_DIR/owner"
        return 0
    fi
    if lock_owner_active; then
        return 1
    fi
    stale_lock="${LOCK_DIR}.stale.$$"
    if ! mv "$LOCK_DIR" "$stale_lock" 2>/dev/null; then
        return 1
    fi
    rm -f "$stale_lock/owner"
    rmdir "$stale_lock" 2>/dev/null || return 1
    mkdir "$LOCK_DIR" 2>/dev/null || return 1
    lock_self_start="$(process_start_time $$ 2>/dev/null || true)"
    echo "$$ $lock_self_start" > "$LOCK_DIR/owner"
}

write_pid_metadata() {
    metadata_pid="$1"
    metadata_start="$(process_start_time "$metadata_pid" 2>/dev/null || true)"
    [ -n "$metadata_start" ] || metadata_start=0
    metadata_uid="$(process_uid "$metadata_pid")" || metadata_uid="$CURRENT_UID"
    metadata_file="${PID_FILE}.new.$$"
    echo "$metadata_pid $metadata_start $metadata_uid" > "$metadata_file"
    mv "$metadata_file" "$PID_FILE"
}

run_background() {
    : > "$LOG_FILE"
    "$@" >> "$LOG_FILE" 2>&1 &
    pid=$!
    pid_tick=0
    until write_pid_metadata "$pid"; do
        if ! kill -0 "$pid" 2>/dev/null; then
            wait "$pid"
            child_status=$?
            rm -f "$PID_FILE"
            echo "[Luoka] ERROR: server exited before startup (code=$child_status)"
            return 6
        fi
        pid_tick=$((pid_tick + 1))
        [ "$pid_tick" -lt 20 ] || break
        sleep 0.05
    done
    ready_tick=0
    while [ "$ready_tick" -lt "$START_TIMEOUT_TICKS" ]; do
        if ! kill -0 "$pid" 2>/dev/null; then
            wait "$pid"
            child_status=$?
            rm -f "$PID_FILE"
            echo "[Luoka] ERROR: server exited before ready (code=$child_status)"
            return 6
        fi
        if grep -Fq "server running; pid=$pid" "$LOG_FILE" 2>/dev/null; then
            echo "[Luoka] Server ready in background: pid=$pid log=$LOG_FILE"
            return 0
        fi
        ready_tick=$((ready_tick + 1))
        sleep 0.1
    done
    kill "$pid" 2>/dev/null || true
    rm -f "$PID_FILE"
    echo "[Luoka] ERROR: server readiness timed out; see $LOG_FILE"
    return 7
}

CURRENT_UID="$(id -u)"
EXISTING_PID=""
EXISTING_START_TIME=""
EXISTING_UID=""

if canonical_process_running; then
    if [ "$IF_STOPPED" -eq 1 ]; then
        echo "[Luoka] Automatic startup retained existing service"
        exit 0
    fi
    if [ "$STOP_ONLY" -eq 1 ]; then
        stop_existing_on_request || exit 5
        prepare_shell_handoff || exit 5
        rm -f "$LOCK_DIR/owner"
        rmdir "$LOCK_DIR" 2>/dev/null || true
        echo "[Luoka] Server stopped"
        exit 0
    fi
fi

if ! acquire_lock; then
    echo "[Luoka] ERROR: another startup is in progress"
    exit 4
fi
trap cleanup_lock EXIT INT TERM

# Recheck only after owning the lock. A concurrent starter may have completed
# between the optimistic check and mkdir above.
if canonical_process_running; then
    if [ "$IF_STOPPED" -eq 1 ]; then
        echo "[Luoka] Automatic startup retained existing service"
        exit 0
    fi
    if [ "$STOP_ONLY" -eq 1 ]; then
        stop_existing_on_request || exit 5
        prepare_shell_handoff || exit 5
        echo "[Luoka] Server stopped"
        exit 0
    fi
    if [ "$EXISTING_UID" = "$CURRENT_UID" ]; then
        stop_existing_server \
            "[Luoka] Restarting canonical server: pid=$EXISTING_PID uid=$EXISTING_UID" || exit 5
    else
        stop_existing_for_mode_switch || exit 5
    fi
fi
rm -f "$PID_FILE"
if [ "$STOP_ONLY" -eq 1 ]; then
    prepare_shell_handoff || exit 5
    echo "[Luoka] No canonical server is running"
    exit 0
fi
ABI_MARKER="$APP_FILES/hybrid_abi"
if [ -f "$ABI_MARKER" ]; then
    ABI="$(cat "$ABI_MARKER")"
    APP_DEX="$APP_FILES/libreluoka_hybrid.dex"
    APP_SO="$APP_FILES/server/$ABI/liblibreluoka_server_jni.so"
    APP_LAUNCHER="$APP_FILES/server/$ABI/libreluoka_process_launcher"
    if [ -f "$APP_DEX" ] && [ -f "$APP_SO" ] && [ -f "$APP_LAUNCHER" ]; then
        echo "[Luoka] Deploying hybrid artifacts from app files (abi=$ABI)..."
        if ! deploy_artifact "$APP_DEX" "$HYBRID_DEX" 0444 ||
                ! deploy_artifact "$APP_SO" "$HYBRID_SO" 0444 ||
                ! deploy_artifact "$APP_LAUNCHER" "$PROCESS_LAUNCHER" 0555; then
            echo "[Luoka] ERROR: atomic hybrid artifact deployment failed"
            exit 3
        fi
    fi
fi

if [ ! -f "$HYBRID_DEX" ] || [ ! -f "$HYBRID_SO" ] || [ ! -x "$PROCESS_LAUNCHER" ]; then
    echo "[Luoka] ERROR: canonical hybrid artifacts missing:"
    echo "[Luoka]   $HYBRID_DEX"
    echo "[Luoka]   $HYBRID_SO"
    echo "[Luoka]   $PROCESS_LAUNCHER"
    echo "[Luoka] Open the Luoka app once to extract them, or push manually."
    exit 2
fi

# Android 17 rejects writable dynamically loaded code. Enforce safe modes even
# for artifacts that were manually pushed or left by an older deployment.
if ! chmod 0444 "$HYBRID_DEX" "$HYBRID_SO" ||
        ! chmod 0555 "$PROCESS_LAUNCHER"; then
    echo "[Luoka] ERROR: could not make hybrid artifacts read-only"
    exit 3
fi

echo "[Luoka] Mode: canonical hybrid server"
if [ "$BACKGROUND" -eq 1 ]; then
    # shellcheck disable=SC2086
    run_background env CLASSPATH="$HYBRID_DEX" app_process /system/bin "$HYBRID_SERVER_CLASS" $SERVER_ARGS
    exit $?
fi

write_pid_metadata $$ || {
    echo "[Luoka] ERROR: could not record foreground process identity"
    exit 3
}
# Keep the startup lock across exec so there is no gap between recording the
# foreground PID and app_process adopting it. A later invocation first reuses
# the validated PID; after process death it recovers the now-stale lock.
trap - EXIT INT TERM
# shellcheck disable=SC2086
exec env CLASSPATH="$HYBRID_DEX" app_process /system/bin "$HYBRID_SERVER_CLASS" $SERVER_ARGS

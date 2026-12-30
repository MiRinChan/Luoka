#!/usr/bin/env bash
set -euo pipefail

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"
ANDROID_USER_HOME="${ANDROID_USER_HOME:-$PWD/build/android-user-home}"
GRADLE_USER_HOME="${GRADLE_USER_HOME:-$PWD/build/gradle-home}"
export ANDROID_HOME ANDROID_SDK_ROOT ANDROID_USER_HOME GRADLE_USER_HOME
mkdir -p "$ANDROID_USER_HOME" "$GRADLE_USER_HOME"

echo "ANDROID_HOME=$ANDROID_HOME"
echo "ANDROID_SDK_ROOT=$ANDROID_SDK_ROOT"

test -d "$ANDROID_HOME" || {
  echo "Android SDK not found: $ANDROID_HOME" >&2
  exit 1
}

test -f "$ANDROID_HOME/platforms/android-37.2/android.jar"
test -f "$ANDROID_HOME/platforms/android-37.2/android-stubs-src.jar"
test -f "$ANDROID_HOME/platforms/android-37.2/build.prop"
test -d "$ANDROID_HOME/ndk/30.0.16248370"

./gradlew --version | sed -n '1,8p'
cmake --version | sed -n '1p'
ninja --version
adb version | sed -n '1,2p'

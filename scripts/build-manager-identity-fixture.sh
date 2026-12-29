#!/usr/bin/env bash
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
out=build/manager-identity-fixture
sdk="${ANDROID_HOME:?}/platforms/android-37.0/android.jar"
tools="$ANDROID_HOME/build-tools/37.0.0"
mkdir -p "$out/classes"
javac --release 11 -Xlint:all -Werror -cp "$sdk" -d "$out/classes" \
  scripts/fixtures/manager-identity/IdentityProvider.java \
  src/server/java/moe/shizuku/api/BinderContainer.java
mapfile -t classes < <(find "$out/classes" -name '*.class')
bash "$tools/d8" --min-api 24 --output "$out" "${classes[@]}"
python3 scripts/check-dex-min-api.py \
  --min-api 24 \
  --dexdump "$tools/dexdump" \
  --api-versions "$ANDROID_HOME/platforms/android-37.0/data/api-versions.xml" \
  "$out/classes.dex"
if [[ ! -f "$out/fixture.jks" ]]; then
  keytool -genkeypair -keystore "$out/fixture.jks" -storepass fixture-only \
    -keypass fixture-only -alias fixture -keyalg RSA -keysize 2048 \
    -validity 30 -dname 'CN=Disposable identity test'
fi
for package in moe.shizuku.privileged.api io.github.libreluoka.identityattacker; do
  "$tools/aapt2" link -I "$sdk" \
    --manifest scripts/fixtures/manager-identity/AndroidManifest.xml \
    --rename-manifest-package "$package" --version-code 1 --version-name 1 \
    -o "$out/$package-unsigned.apk"
  (cd "$out" && zip -q "$package-unsigned.apk" classes.dex)
  if [[ -n "${SHIM_FIXTURE_APK:-}" ]]; then
    mkdir -p "$out/assets"
    cp "$SHIM_FIXTURE_APK" "$out/assets/install-test.apk"
    (cd "$out" && zip -q "$package-unsigned.apk" assets/install-test.apk)
    if [[ -n "${SHIM_UPGRADE_FIXTURE_APK:-}" ]]; then
      cp "$SHIM_UPGRADE_FIXTURE_APK" "$out/assets/upgrade-test.apk"
      (cd "$out" && zip -q "$package-unsigned.apk" assets/upgrade-test.apk)
    fi
  fi
  "$tools/zipalign" -f 4 "$out/$package-unsigned.apk" "$out/$package-aligned.apk"
  bash "$tools/apksigner" sign --ks "$out/fixture.jks" --ks-pass pass:fixture-only \
    --out "$out/$package.apk" "$out/$package-aligned.apk"
done
if [[ ! -f "$out/replacement.jks" ]]; then
  keytool -genkeypair -keystore "$out/replacement.jks" -storepass fixture-only \
    -keypass fixture-only -alias fixture -keyalg RSA -keysize 2048 \
    -validity 30 -dname 'CN=Disposable replacement identity'
fi
bash "$tools/apksigner" sign --ks "$out/replacement.jks" --ks-pass pass:fixture-only \
  --out "$out/replacement.apk" "$out/moe.shizuku.privileged.api-aligned.apk"
echo "Manager identity fixture APKs: $out (isolated devices only)"

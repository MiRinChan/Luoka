#!/usr/bin/env bash
set -euo pipefail

build_script="scripts/build-hybrid.sh"
rg -Fq 'SERVER_MIN_API=24' "$build_script"
rg -Fq -- '--min-api "$SERVER_MIN_API"' "$build_script"
rg -Fq -- '-DANDROID_PLATFORM=android-24' "$build_script"

rish_script="scripts/build-rish.sh"
rg -Fq -- '--min-api 24' "$rish_script"
rg -Fq -- '-DANDROID_PLATFORM=android-24' "$rish_script"

fixture_script="scripts/build-manager-identity-fixture.sh"
rg -Fq -- '--min-api 24' "$fixture_script"

for gradle_file in naruru/build.gradle testclient/build.gradle; do
  rg -Fq 'minSdk = 24' "$gradle_file"
  ! rg -Fq 'minSdk = 36' "$gradle_file"
  ! rg -Fq 'minSdk = 30' "$gradle_file"
done
rg -Fq 'android:minSdkVersion="24"' scripts/fixtures/user-service-split/AndroidManifest.xml
rg -Fq 'android:minSdkVersion="24"' scripts/fixtures/manager-identity/AndroidManifest.xml
echo "hybrid minimum API source checks passed"

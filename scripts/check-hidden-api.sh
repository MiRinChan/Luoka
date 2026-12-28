#!/usr/bin/env bash
set -euo pipefail

repo_root="$(git rev-parse --show-toplevel)"
cd "$repo_root"

failures=0

normal_source_files() {
  git ls-files -z --cached --others --exclude-standard -- \
    'naruru/**' \
    'testclient/src/**'
}

privileged_source_files() {
  git ls-files -z --cached --others --exclude-standard -- 'src/server/java/**'
}

report_normal_source_matches() {
  local description="$1"
  local pattern="$2"
  local matches

  matches="$(
    normal_source_files |
      xargs -0 -r rg -n --pcre2 "$pattern" 2>/dev/null ||
      true
  )"
  if [[ -n "$matches" ]]; then
    printf 'Normal source violation (%s):\n%s\n' "$description" "$matches" >&2
    failures=1
  fi
}

report_normal_source_matches \
  'hidden Android service interface' \
  'android\.(?:os\.ServiceManager|app\.IActivityManager|content\.pm\.IPackageManager|os\.IUserManager|(?:[A-Za-z_$][A-Za-z0-9_$]*\.)*I(?!Binder\b|Interface\b)(?=[A-Za-z0-9_$]*[a-z])[A-Z][A-Za-z0-9_$]*(?:\$Stub)?)'
report_normal_source_matches \
  'reflective accessibility override' \
  '\.\s*(?:setAccessible\s*\(\s*true\s*\)|trySetAccessible\s*\(\s*\))'
report_normal_source_matches \
  'direct Unsafe use' \
  '\b(?:sun\.misc|jdk\.internal\.misc)\.Unsafe\b|import\s+(?:sun\.misc|jdk\.internal\.misc)\.Unsafe\s*;'

# These reflective writes only apply to variables declared as Field, not ordinary setters.
while IFS= read -r -d '' java_source; do
  mapfile -t field_declarations < <(
    rg -o --pcre2 '\b(?:java\.lang\.reflect\.)?Field\s*(?:\[\s*\])?\s+[^;]+;' "$java_source" 2>/dev/null ||
    true
  )
  for field_declaration in "${field_declarations[@]}"; do
    mapfile -t field_names < <(
      printf '%s\n' "$field_declaration" |
        rg -o --pcre2 '[A-Za-z_$][A-Za-z0-9_$]*(?=\s*(?:\[\s*\])?\s*(?:=|,|;))' ||
        true
    )
    for field_name in "${field_names[@]}"; do
      field_writes="$(
        rg -n --pcre2 "\\b${field_name}\\s*(?:\\[\\s*[^]]+\\s*\\])?\\s*\\.\\s*set(?:Boolean|Byte|Char|Short|Int|Long|Float|Double)?\\s*\\(" "$java_source" 2>/dev/null ||
        true
      )"
      if [[ -n "$field_writes" ]]; then
        printf 'Normal source violation (reflective Field write):\n%s\n' "$field_writes" >&2
        failures=1
      fi
    done
  done
  chained_field_writes="$(
    rg -n --pcre2 '\.\s*get(?:Declared)?Field\s*\([^)]*\)\s*\.\s*set(?:Boolean|Byte|Char|Short|Int|Long|Float|Double)?\s*\(' "$java_source" 2>/dev/null ||
    true
  )"
  if [[ -n "$chained_field_writes" ]]; then
    printf 'Normal source violation (chained reflective Field write):\n%s\n' "$chained_field_writes" >&2
    failures=1
  fi
done < <(normal_source_files | while IFS= read -r -d '' source; do [[ "$source" == *.java ]] && printf '%s\0' "$source"; done)

report_normal_source_matches \
  'reflective modifier hack' \
  'getDeclaredField\s*\(\s*"(?:modifiers|accessFlags)"\s*\)'

privileged_hidden_interfaces=(
  'android.app.IActivityManager$Stub'
  'android.content.pm.IPackageManager$Stub'
  'android.os.IUserManager$Stub'
  'android.os.ServiceManager'
  'com.android.internal.telephony.ICarrierConfigLoader$Stub'
  'com.android.internal.telephony.ISub'
)

mapfile -d '' -t privileged_files < <(privileged_source_files)
mapfile -t detected_privileged_interfaces < <(
  if ((${#privileged_files[@]} > 0)); then
    printf '%s\0' "${privileged_files[@]}" |
      xargs -0 -r rg --no-heading --no-filename -o --pcre2 \
        '(?:com\.)?android\.(?:app\.IActivityManager\$Stub|content\.pm\.IPackageManager\$Stub|os\.IUserManager\$Stub|os\.ServiceManager|(?:[A-Za-z_$][A-Za-z0-9_$]*\.)*I(?!Binder\b|Interface\b)(?=[A-Za-z0-9_$]*[a-z])[A-Z][A-Za-z0-9_$]*(?:\$Stub)?)' 2>/dev/null |
      sort -u ||
      true
  fi
)

printf 'Checking privileged hidden-interface inventory...\n'
for detected_interface in "${detected_privileged_interfaces[@]}"; do
  if [[ ! " ${privileged_hidden_interfaces[*]} " =~ " ${detected_interface} " ]]; then
    printf 'Privileged inventory violation (unlisted interface): `%s`\n' "$detected_interface" >&2
    failures=1
  fi
done

for inventory_interface in "${privileged_hidden_interfaces[@]}"; do
  if [[ ! " ${detected_privileged_interfaces[*]} " =~ " ${inventory_interface} " ]]; then
    printf 'Privileged inventory violation (stale interface): `%s`\n' "$inventory_interface" >&2
    failures=1
  fi
done

if ((failures != 0)); then
  printf 'Hidden API check failed.\n' >&2
  exit 1
fi

printf 'Hidden API check passed.\n'

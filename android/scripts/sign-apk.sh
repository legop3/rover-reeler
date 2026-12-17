#!/usr/bin/env bash
# Development-only signing using an explicitly public APK-signing test fixture.
# This is not a platform/system signing key or a production publisher identity.
set -euo pipefail
umask 077
input="${1:?Unsigned APK required}"
output="${2:?Output APK required}"
test -s "$input"
tools="${ANDROID_HOME:?Android SDK is required}/build-tools/35.0.0"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT

# Preserve the exact upstream revision and fixture to keep updates compatible.
# Never substitute a rotating or newly generated signing identity.
revision=fabf6f4ef793eb25c057cfb94542db136cb41872
fixture="https://android.googlesource.com/platform/tools/apksig/+/$revision/src/test/resources/com/android/apksig"
for file in rsa-2048.pk8 rsa-2048.x509.pem; do
  curl --fail --silent --show-error --location --retry 3 --connect-timeout 15 --max-time 90 \
    "$fixture/$file?format=TEXT" | base64 --decode > "$temp/$file"
  test -s "$temp/$file"
done
expected="$(openssl x509 -in "$temp/rsa-2048.x509.pem" -outform DER | sha256sum | cut -d ' ' -f 1)"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
mkdir -p "$(dirname "$output")"
"$tools/zipalign" -P 16 -f 4 "$input" "$temp/aligned.apk"
"$tools/apksigner" sign --key "$temp/rsa-2048.pk8" --cert "$temp/rsa-2048.x509.pem" \
  --out "$output" "$temp/aligned.apk"
report="$("$tools/apksigner" verify --verbose --print-certs "$output")"
actual="$(printf '%s\n' "$report" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr '[:upper:]' '[:lower:]')"
if [[ "$actual" != "$expected" ]]; then
  rm -f "$output"
  echo "Signing certificate does not match the pinned development fixture; refusing publication." >&2
  exit 1
fi
printf '%s\n' "$report"
"$tools/zipalign" -c -P 16 4 "$output"
printf '%s\n' "$actual" > "$(dirname "$output")/SIGNER-SHA256"

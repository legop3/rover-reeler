#!/usr/bin/env bash
set -euo pipefail
umask 077
: "${REELER_ANDROID_KEYSTORE:?Set the persistent signing secret using android/scripts/setup-signing.sh}"
: "${REELER_ANDROID_KEY_PASSWORD:?Missing signing password secret}"
: "${REELER_ANDROID_CERT_SHA256:?Missing signing certificate fingerprint variable}"
input="${1:?Unsigned APK required}"
output="${2:?Output APK required}"
expected="$(printf '%s' "$REELER_ANDROID_CERT_SHA256" | tr -d ':' | tr '[:upper:]' '[:lower:]')"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
test -s "$input"
tools="${ANDROID_HOME:?Android SDK is required}/build-tools/35.0.0"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
printf '%s' "$REELER_ANDROID_KEYSTORE" | base64 --decode > "$temp/key.p12"
mkdir -p "$(dirname "$output")"
"$tools/zipalign" -P 16 -f 4 "$input" "$temp/aligned.apk"
"$tools/apksigner" sign --ks "$temp/key.p12" --ks-type PKCS12 --ks-key-alias reeler \
  --ks-pass env:REELER_ANDROID_KEY_PASSWORD --key-pass env:REELER_ANDROID_KEY_PASSWORD \
  --out "$output" "$temp/aligned.apk"
report="$("$tools/apksigner" verify --verbose --print-certs "$output")"
actual="$(printf '%s\n' "$report" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr '[:upper:]' '[:lower:]')"
if [[ "$actual" != "$expected" ]]; then
  rm -f "$output"
  echo "Signing certificate does not match the project's configured identity; refusing publication." >&2
  exit 1
fi
printf '%s\n' "$report"
"$tools/zipalign" -c -P 16 4 "$output"
printf '%s\n' "$actual" > "$(dirname "$output")/SIGNER-SHA256"

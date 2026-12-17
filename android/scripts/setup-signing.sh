#!/usr/bin/env bash
# Run locally once as the repository owner. Never put the key in Git or an Actions artifact.
set -euo pipefail
umask 077
for cmd in gh keytool openssl base64; do
  command -v "$cmd" >/dev/null || { echo "Required command not found: $cmd" >&2; exit 1; }
done
repo="${1:-$(gh repo view --json nameWithOwner --jq .nameWithOwner)}"
gh auth status
dir="${XDG_DATA_HOME:-$HOME/.local/share}/rover-reeler/signing"
mkdir -p "$dir"
chmod 700 "$dir"
key="$dir/reeler.p12"
password="$dir/password"
# A missing local backup must not cause an existing CI identity to be replaced.
secrets="$(gh secret list --repo "$repo" --json name --jq '.[].name')"
vars="$(gh variable list --repo "$repo" --json name --jq '.[].name')"
if [[ ! -s "$key" || ! -s "$password" ]]; then
  if grep -Eq '^REELER_ANDROID_(KEYSTORE|KEY_PASSWORD)$' <<< "$secrets" ||
     grep -qx REELER_ANDROID_CERT_SHA256 <<< "$vars" ||
     [[ -e "$key" || -e "$password" ]]; then
    echo "Existing or incomplete signing identity detected. Restore the original key and password; refusing to generate a replacement." >&2
    exit 1
  fi
  openssl rand -hex 32 > "$password"
  keytool -genkeypair -keystore "$key" -storetype PKCS12 -alias reeler \
    -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Rover Reeler' \
    -storepass:file "$password" -keypass:file "$password"
fi
fingerprint="$(keytool -exportcert -alias reeler -keystore "$key" -storetype PKCS12 -storepass:file "$password" |
  openssl dgst -sha256 -r | cut -d ' ' -f 1)"
[[ "$fingerprint" =~ ^[0-9a-f]{64}$ ]]
if grep -qx REELER_ANDROID_CERT_SHA256 <<< "$vars"; then
  existing="$(gh variable get REELER_ANDROID_CERT_SHA256 --repo "$repo")"
  [[ "$existing" == "$fingerprint" ]] || { echo "Local key does not match the existing project certificate. Refusing to rotate it." >&2; exit 1; }
elif grep -Eq '^REELER_ANDROID_(KEYSTORE|KEY_PASSWORD)$' <<< "$secrets"; then
  echo "Signing secrets exist without a certificate variable. Verify the original signing identity before continuing." >&2
  exit 1
else
  # Pin the public certificate before uploading secrets, so partial setup can be safely retried.
  gh variable set REELER_ANDROID_CERT_SHA256 --repo "$repo" --body "$fingerprint"
fi
base64 -w 0 "$key" | gh secret set REELER_ANDROID_KEYSTORE --repo "$repo"
gh secret set REELER_ANDROID_KEY_PASSWORD --repo "$repo" < "$password"
printf 'Signing configured for %s.\nCertificate SHA-256: %s\nBack up BOTH private files securely: %s\n' "$repo" "$fingerprint" "$dir"
echo "Run the Android app workflow from main to publish the first persistently signed APK."

#!/usr/bin/env bash
set -euo pipefail
out="${1:?Output directory required}/screen"
version=3.3.4
sha=8588238c9a5a00aa542906b6ec7e6d5541d9ffb9b5d0f6e1bc0e365e2303079e
mkdir -p "$out"
file="$out/scrcpy-server.jar"
if ! printf '%s  %s\n' "$sha" "$file" | sha256sum --check --status; then
  tmp="$(mktemp "$out/download.XXXXXX")"
  trap 'rm -f "$tmp"' EXIT
  curl --fail --silent --show-error --location --retry 3 \
    "https://github.com/Genymobile/scrcpy/releases/download/v$version/scrcpy-server-v$version" -o "$tmp"
  printf '%s  %s\n' "$sha" "$tmp" | sha256sum --check
  mv "$tmp" "$file"
fi
cp "$(dirname "$0")/../third-party/scrcpy-LICENSE" "$out/LICENSE"
printf 'scrcpy v%s, Genymobile and contributors, Apache-2.0\nSource: https://github.com/Genymobile/scrcpy/tree/v%s\n' "$version" "$version" > "$out/NOTICE"

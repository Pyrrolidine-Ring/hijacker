#!/usr/bin/env bash
# Minimal Android SDK for building this app (API 35, NDK, CMake). Downloads ~1–2 GB.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="$ROOT/.android-sdk"
TOOLS_ZIP_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
TMP="$(mktemp -d)"
cleanup() { rm -rf "$TMP"; }
trap cleanup EXIT

mkdir -p "$SDK/cmdline-tools"
if [[ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]]; then
  echo "Downloading command-line tools…"
  curl -fsSL -o "$TMP/cmdline-tools.zip" "$TOOLS_ZIP_URL"
  unzip -q "$TMP/cmdline-tools.zip" -d "$TMP"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$TMP/cmdline-tools" "$SDK/cmdline-tools/latest"
fi

SM="$SDK/cmdline-tools/latest/bin/sdkmanager"
yes | "$SM" --sdk_root="$SDK" --licenses >/dev/null
"$SM" --sdk_root="$SDK" \
  "platform-tools" \
  "platforms;android-35" \
  "build-tools;35.0.1" \
  "ndk;26.3.11579264" \
  "cmake;3.22.1"

echo "sdk.dir=$SDK" >"$ROOT/local.properties"
echo "Done. Wrote local.properties with sdk.dir=$SDK"

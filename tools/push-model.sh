#!/usr/bin/env bash
# Puts the Galvanizer model file on a device for one app, in the external files folder of the app (files/models).
# Short forms:
# - the app: its application id, or a part of it that matches exactly one installed app ("notes", "expense.debug");
# - the model file: the second argument, else GALVANIZER_MODEL, else the one .gguf file in build/release of this
#   repository (written by tools/release.ps1);
# - the device: the third argument, else the one ready device; with several, the emulator if exactly one is running.
# Then it checks that the app is installed, creates files/models with adb shell mkdir -p, pushes the file, and
# compares its size on the device with the local file. The file is stored as base100v2.gguf, the name the app reads
# (DEVICE_NAME=... to change it).
#
#   tools/push-model.sh notes
#   tools/push-model.sh com.example.notes ~/models/base100v2.gguf [serial]
#   export GALVANIZER_MODEL=~/models/base100v2.gguf   # so the model path can be left out
set -u
export MSYS_NO_PATHCONV=1  # Git Bash on Windows: keep /sdcard/... as it is

fail() { printf 'FAILED: %s\nWhat to do: %s\n' "$1" "$2" >&2; exit 1; }

[ $# -ge 1 ] || fail "Missing arguments." "Run: tools/push-model.sh <application id or a part of it> [model file] [device serial]"
app_id=$1; model=${2:-${GALVANIZER_MODEL:-}}; serial=${3:-}
name=${DEVICE_NAME:-base100v2.gguf}

# adb: on PATH, else in the SDK named by ANDROID_HOME or ANDROID_SDK_ROOT.
adb=$(command -v adb || true)
if [ -z "$adb" ]; then
  for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
    if [ -n "$sdk" ] && [ -x "$sdk/platform-tools/adb" ]; then adb="$sdk/platform-tools/adb"; break; fi
  done
fi
[ -n "$adb" ] || fail "adb was not found." "Install the Android SDK platform-tools, and put adb on PATH or set ANDROID_HOME."

# The model file: the second argument, else GALVANIZER_MODEL, else the one .gguf in build/release of this repository.
if [ -z "$model" ]; then
  release_dir="$(cd "$(dirname "$0")/.." && pwd)/build/release"
  found=$(ls "$release_dir"/*.gguf 2> /dev/null || true)
  count=$(printf '%s' "$found" | grep -c . || true)
  [ "$count" -le 1 ] || fail "build/release has several .gguf files." "Pass the model file as the second argument, or set GALVANIZER_MODEL."
  [ "$count" -eq 1 ] || fail "No model file given." "Pass it as the second argument, or set it once: export GALVANIZER_MODEL=<path to base100v2.gguf>"
  model=$found
fi
[ -f "$model" ] || fail "No file at $model." "Pass the path of the model file (base100v2.gguf) as the second argument, or fix GALVANIZER_MODEL."
echo "$app_id" | grep -Eq '^[A-Za-z0-9_.]+$' ||
  fail "'$app_id' is not an application id or a part of one." "Pass the applicationId of the app, for example com.example.notes, or a part of it, for example notes."
size=$(wc -c < "$model" | tr -d ' ')
# Git Bash on Windows: adb.exe needs a Windows path for the local file (path conversion is off above).
local_path=$model
command -v cygpath > /dev/null 2>&1 && local_path=$(cygpath -w "$model")

# Exactly one device, or the one named as the third argument.
list=$("$adb" devices | tail -n +2 | awk 'NF >= 2 { print $1, $2 }')
if [ -n "$serial" ]; then
  state=$(printf '%s\n' "$list" | awk -v s="$serial" '$1 == s { print $2 }')
  [ -n "$state" ] || fail "adb does not see the device $serial." "Check the serial with: adb devices"
  [ "$state" = device ] || fail "The device $serial is $state." "Unlock it and accept the USB debugging prompt, then run this again."
else
  ready=$(printf '%s\n' "$list" | awk '$2 == "device" { print $1 }')
  count=$(printf '%s' "$ready" | grep -c . || true)
  [ "$count" -gt 0 ] || fail "adb sees no ready device." "Connect a device with USB debugging on, or start an emulator, then run this again."
  if [ "$count" -gt 1 ]; then
    emulators=$(printf '%s\n' "$ready" | grep '^emulator-' || true)
    [ "$(printf '%s' "$emulators" | grep -c . || true)" -eq 1 ] ||
      fail "adb sees several devices: $(echo $ready | tr ' ' ',')." "Pass the serial as the third argument."
    echo "Several devices are connected; using the emulator $emulators (a serial as the third argument chooses another)."
    ready=$emulators
  fi
  serial=$ready
fi
run() { "$adb" -s "$serial" "$@"; }

# The app must be installed: the external files folder belongs to it. A part of an id must match exactly one app.
if ! run shell pm path "$app_id" 2>&1 | grep -q 'package:'; then
  apps=$(run shell pm list packages "$app_id" 2>&1 | tr -d '\r' | sed -n 's/^package://p')
  n=$(printf '%s' "$apps" | grep -c . || true)
  [ "$n" -gt 0 ] || fail "No app on $serial matches '$app_id'." "Install the app (run it once from Android Studio or Gradle), then run this again."
  [ "$n" -eq 1 ] || fail "'$app_id' matches several apps on $serial: $(echo $apps | tr ' ' ',')." "Pass more of the application id, or all of it."
  app_id=$apps
  echo "App: $app_id"
fi

dir="/sdcard/Android/data/$app_id/files/models"
target="$dir/$name"
run shell mkdir -p "$dir" > /dev/null ||
  fail "adb shell mkdir -p $dir failed." "Check that the device is unlocked and has free storage, then run this again."

echo "Pushing $(basename "$model") ($size bytes) to $serial ..."
run push "$local_path" "$target" || fail "adb push failed." "Check the free storage on the device and the connection, then run this again."

remote=$(run shell stat -c %s "$target" | tr -d '\r\n ')
[ "$remote" = "$size" ] ||
  fail "Size on the device is '$remote' bytes, the local file has $size." "Run this again; if it repeats, check the free storage on the device."

echo "Path on the device: $target"
echo "OK: model file pushed to $app_id on $serial ($remote bytes, sizes match)."

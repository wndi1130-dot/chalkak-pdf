#!/usr/bin/env bash
set -euo pipefail
# This job owns the disposable emulator. Never run against a USB device.
serial="$(adb -e get-serialno)"
[[ "$serial" == emulator-* ]]
adb -s "$serial" install -g out/chalkak-pdf.apk
adb -s "$serial" install out/device-checks.apk
for mode in core recovery archive import ui tray-ui capture-pdf cleanup; do
  output=$(adb -s "$serial" shell am instrument -w -e mode "$mode" com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks)
  printf '%s\n' "$output"
  grep -q "^PASS $mode" <<< "$output"
done

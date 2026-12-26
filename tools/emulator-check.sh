#!/usr/bin/env bash
set -euo pipefail
# This job owns the disposable emulator. Never run against a USB device.
serial="$(adb -e get-serialno)"
[[ "$serial" == emulator-* ]]
on_failure() {
  # Limit diagnostics to the synthetic emulator and to camera framework / application labels.
  adb -s "$serial" logcat -d -t 2400 -s ChalkakCamera Camera3-Device CameraDevice-JV-0 CameraDevice-JV-10 \
    | grep -E 'ChalkakCamera|Failed|Error|timeout' | tail -35 || true
}
trap on_failure ERR
adb -s "$serial" install -g out/chalkak-pdf.apk
adb -s "$serial" install out/device-checks.apk
for mode in core recovery archive import ui tray-ui capture-pdf cleanup; do
  output=$(adb -s "$serial" shell am instrument -w -e mode "$mode" com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks)
  printf '%s\n' "$output"
  grep -q "^PASS $mode" <<< "$output"
done
if [[ "${GITHUB_ACTIONS:-}" == "true" ]] && [[ "$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')" == "36" ]]; then
  # Only this disposable hosted emulator is resized. No device setting is changed by the app.
  [[ "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == "1" ]]
  previous="$(adb -s "$serial" shell settings get system font_scale | tr -d '\r')"
  restore_font() {
    if [[ "$previous" == "null" ]]; then
      adb -s "$serial" shell settings delete system font_scale >/dev/null
    else
      adb -s "$serial" shell settings put system font_scale "$previous"
    fi
  }
  trap restore_font EXIT
  adb -s "$serial" shell settings put system font_scale 2.0
  for mode in large large-tray cleanup; do
    output=$(adb -s "$serial" shell am instrument -w -e mode "$mode" com.chalkak.pdf.test/com.chalkak.pdf.DeviceChecks)
    printf '%s\n' "$output"
    grep -q "^PASS $mode" <<< "$output"
  done
fi

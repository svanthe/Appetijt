#!/bin/bash
# Start emulator with fixed date (Dec 8, 2026) and run tests

AVD_NAME="Pixel_9_Pro"
FIXED_DATE="2026-12-08"

EMULATOR_PID=""
cleanup() {
  if [ -n "$EMULATOR_PID" ]; then
    echo "🧹 Stopping emulator..."
    kill "$EMULATOR_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

set -euo pipefail

echo "🕐 Starting emulator with fixed date: $FIXED_DATE"

# Start emulator with fixed RTC date
"${ANDROID_HOME:-$HOME/Library/Android/sdk}/emulator/emulator" -avd "$AVD_NAME" -qemu -rtc base=$FIXED_DATE,clock=vm &
EMULATOR_PID=$!

echo "⏳ Waiting for emulator to boot..."
sleep 30

# Wait for boot completion
adb wait-for-device shell 'while [[ -z $(getprop sys.boot_completed) ]]; do sleep 1; done'

EXPECTED_DEVICE_DATE="$FIXED_DATE" bash "$(dirname -- "${BASH_SOURCE[0]}")/setup_and_test.sh"

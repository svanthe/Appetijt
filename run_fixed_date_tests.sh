#!/bin/bash
# Start emulator with fixed date (Dec 8, 2026) and run tests

AVD_NAME="Pixel_9_Pro"
FIXED_DATE="2026-12-08"

echo "🕐 Starting emulator with fixed date: $FIXED_DATE"

# Start emulator with fixed RTC date
~/Library/Android/sdk/emulator/emulator -avd "$AVD_NAME" -qemu -rtc base=$FIXED_DATE,clock=vm &
EMULATOR_PID=$!

echo "⏳ Waiting for emulator to boot..."
sleep 30

# Wait for boot completion
adb wait-for-device shell 'while [[ -z $(getprop sys.boot_completed) ]]; do sleep 1; done'

echo "✅ Emulator ready on fixed date: $FIXED_DATE"
adb shell date

echo "🧪 Running Maestro tests..."
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH=$JAVA_HOME/bin:$PATH

# Core tests
maestro test .maestro/

echo "✅ All tests completed!"

# Cleanup
kill $EMULATOR_PID 2>/dev/null || true
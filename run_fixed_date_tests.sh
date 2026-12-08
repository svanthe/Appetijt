#!/bin/bash
# Start emulator with fixed date (Dec 8, 2026) and run tests

AVD_NAME="Pixel_9_Pro"
FIXED_DATE="2026-12-08"
APP_ID="com.svantheemsche.appetijt"
RECIPE_URL="https://dagelijksekost.vrt.be/gerechten/merguez-zoete-aardappelpuree-broccolini"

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
~/Library/Android/sdk/emulator/emulator -avd "$AVD_NAME" -qemu -rtc base=$FIXED_DATE,clock=vm &
EMULATOR_PID=$!

echo "⏳ Waiting for emulator to boot..."
sleep 30

# Wait for boot completion
adb wait-for-device shell 'while [[ -z $(getprop sys.boot_completed) ]]; do sleep 1; done'

DEVICE_DATE=$(adb shell date +%Y-%m-%d | tr -d '\r')
echo "✅ Emulator ready on fixed date: $FIXED_DATE (device date: $DEVICE_DATE)"
if [ "$DEVICE_DATE" != "$FIXED_DATE" ]; then
  echo "❌ Device date $DEVICE_DATE does not match required $FIXED_DATE"
  exit 1
fi

echo "🧹 Clearing app data and seeding fixture..."
adb shell pm clear "$APP_ID"
sleep 2

adb shell am start \
  -a android.intent.action.SEND \
  -t text/plain \
  -e android.intent.extra.TEXT "$RECIPE_URL" \
  -n "$APP_ID/.MainActivity"

echo "⏳ Waiting for recipe to be scraped and saved..."
sleep 15

echo "🧪 Running Maestro tests..."
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH=$JAVA_HOME/bin:$PATH

# Preserve Maestro's exit status; do not let cleanup mask failures
maestro test .maestro/
MAESTRO_EXIT=$?

exit $MAESTRO_EXIT
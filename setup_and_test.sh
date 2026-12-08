#!/bin/bash
# Pre-test setup script for Appetijt Maestro tests
# Assumes emulator is already running on the required fixed date.
# Run this before: ./setup_and_test.sh

set -euo pipefail

AVD_NAME="Pixel_9_Pro"
FIXED_DATE="2026-12-08"
APP_ID="com.svantheemsche.appetijt"
RECIPE_URL="https://dagelijksekost.vrt.be/gerechten/merguez-zoete-aardappelpuree-broccolini"

echo "🕐 Verifying device date..."
DEVICE_DATE=$(adb shell date +%Y-%m-%d | tr -d '\r')
REQUIRED_DATE="2026-12-08"

echo "🔍 Device date: $DEVICE_DATE (required: $REQUIRED_DATE)"
if [ "$DEVICE_DATE" != "$REQUIRED_DATE" ]; then
  echo "❌ Device date is $DEVICE_DATE, but CRUD flow requires $REQUIRED_DATE"
  echo "   Start the emulator with: ./run_fixed_date_tests.sh (or set the date manually)"
  exit 1
fi

echo "🕐 Device date verified: $DEVICE_DATE"

echo "🧹 Clearing app data..."
adb shell pm clear "$APP_ID"
sleep 2

echo "🌱 Seeding recipe via share intent..."
adb shell am start \
  -a android.intent.action.SEND \
  -t text/plain \
  -e android.intent.extra.TEXT "$RECIPE_URL" \
  -n "com.svantheemsche.appetijt/.MainActivity"

echo "⏳ Waiting for recipe to be scraped and saved..."
sleep 15

echo "✅ Setup complete. Running Maestro tests..."
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH=$JAVA_HOME/bin:$PATH

maestro test .maestro/
MAESTRO_EXIT=$?

exit $MAESTRO_EXIT
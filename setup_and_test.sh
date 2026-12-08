#!/bin/bash
# Pre-test setup script for Appetijt Maestro tests
# Run this before: ./setup_and_test.sh

set -e

APP_ID="com.svantheemsche.appetijt"
RECIPE_URL="https://dagelijksekost.vrt.be/gerechten/merguez-zoete-aardappelpuree-broccolini"

echo "🧹 Clearing app data..."
adb shell pm clear "$APP_ID"
sleep 2

echo "🌱 Seeding recipe via share intent..."
adb shell am start \
  -a android.intent.action.SEND \
  -t text/plain \
  -e android.intent.extra.TEXT "$RECIPE_URL" \
  -n "$APP_ID/.MainActivity"

echo "⏳ Waiting for recipe to be scraped and saved..."
sleep 15

echo "✅ Setup complete. Running Maestro tests..."
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH=$JAVA_HOME/bin:$PATH
maestro test .maestro/
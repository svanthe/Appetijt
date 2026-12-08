#!/bin/bash
# Pre-test setup script for Appetijt Maestro tests
# Requires a running device with the debug APK installed and an English app locale.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"

APP_ID="com.svantheemsche.appetijt"
RECIPE_URL="https://dagelijksekost.vrt.be/gerechten/merguez-zoete-aardappelpuree-broccolini"

DEVICE_DATE=$(adb shell date +%Y-%m-%d | tr -d '\r')
if [ -n "${EXPECTED_DEVICE_DATE:-}" ] && [ "$DEVICE_DATE" != "$EXPECTED_DEVICE_DATE" ]; then
  echo "Device date is $DEVICE_DATE; expected $EXPECTED_DEVICE_DATE." >&2
  exit 1
fi

# Use the device's calendar date with UTC arithmetic on the host to avoid time-zone and DST shifts.
date_label() {
  LC_ALL=C date -u -d "$DEVICE_DATE +$1 days" '+%a %d' 2>/dev/null ||
    LC_ALL=C date -j -u -v+"${1}d" -f '%Y-%m-%d' "$DEVICE_DATE" '+%a %d'
}
SOURCE_LABEL=$(date_label 0)
TARGET_LABEL=$(date_label 1)
THIRD_LABEL=$(date_label 2)
FOURTH_LABEL=$(date_label 3)
SOURCE_DAY=${SOURCE_LABEL%% *}
TARGET_DAY=${TARGET_LABEL%% *}

if [ -d /opt/homebrew/opt/openjdk@21 ]; then
  export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

echo "Running Maestro on a clean app fixture..."
adb shell pm clear "$APP_ID"
maestro test .maestro/launch_and_empty_state.yaml
maestro test -e "SOURCE_DAY=$SOURCE_DAY" -e "TARGET_DAY=$TARGET_DAY" \
  -e "THIRD_DAY=${THIRD_LABEL%% *}" -e "FOURTH_DAY=${FOURTH_LABEL%% *}" .maestro/day_selector.yaml
for flow in add_recipe_dialog archive_library navigation_week_switching export_database; do
  maestro test ".maestro/$flow.yaml"
done

if [ "$(adb shell date +%Y-%m-%d | tr -d '\r')" != "$DEVICE_DATE" ]; then
  echo "Device date changed during the clean flows. Rerun the suite." >&2
  exit 1
fi

echo "Importing the Merguez fixture for the CRUD flow..."
adb shell pm clear "$APP_ID"
adb shell am start -W \
  -a android.intent.action.SEND \
  -t text/plain \
  -e android.intent.extra.TEXT "$RECIPE_URL" \
  -e android.intent.extra.SUBJECT '"Merguez met zoeteaardappelpuree, broccolini en feta-tzatziki"' \
  -n "$APP_ID/.MainActivity"
maestro test -e "SOURCE_DAY=$SOURCE_DAY" -e "TARGET_DAY=$TARGET_DAY" \
  -e "SOURCE_LABEL=$SOURCE_LABEL" -e "TARGET_LABEL=$TARGET_LABEL" .maestro/crud_after_seed.yaml

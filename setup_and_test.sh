#!/bin/bash
# Pre-test setup script for Appetijt Maestro tests
# Requires a running device with the debug APK installed and an English app locale.
# SAFETY: Refuses to run `adb shell pm clear` on non-emulator devices unless FORCE_CLEAR=1 is set.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"

APP_ID="com.svantheemsche.appetijt"
RECIPE_URL="https://dagelijksekost.vrt.be/gerechten/merguez-zoete-aardappelpuree-broccolini"

# Honor ANDROID_SERIAL if set before counting devices.
if [ -n "${ANDROID_SERIAL:-}" ]; then
    ADB_SERIAL="$ANDROID_SERIAL"
    ADB="adb -s $ADB_SERIAL"
    echo "Using device $ADB_SERIAL from ANDROID_SERIAL"
else
    # Count attached devices
    device_count=$(adb devices | awk 'NR>1 && NF {print}' | wc -l | tr -d ' ')
    if [ "$device_count" -eq 1 ]; then
        ADB_SERIAL=$(adb devices | awk 'NR==2 {print $1}')
        ADB="adb -s $ADB_SERIAL"
    elif [ "$device_count" -gt 1 ]; then
        echo "ERROR: Multiple devices attached. Specify one with ANDROID_SERIAL or disconnect the others." >&2
        exit 1
    else
        ADB="adb"
    fi
fi

# Safety check: only allow pm clear on emulator or with explicit override
is_emulator() {
    $ADB shell getprop ro.kernel.qemu 2>/dev/null | grep -q '^1$'
}

if ! is_emulator && [ "${FORCE_CLEAR:-}" != "1" ]; then
    echo "ERROR: Refusing to run '$ADB shell pm clear' on a physical device." >&2
    echo "Set FORCE_CLEAR=1 to override, or run on an emulator." >&2
    exit 1
fi

DEVICE_DATE=$($ADB shell date +%Y-%m-%d | tr -d '\r')
if [ -n "${EXPECTED_DEVICE_DATE:-}" ] && [ "$DEVICE_DATE" != "$EXPECTED_DEVICE_DATE" ]; then
  echo "Device date is $DEVICE_DATE; expected $EXPECTED_DEVICE_DATE." >&2
  exit 1
fi

# Use the device's calendar date with UTC arithmetic on the host to avoid time-zone and DST shifts.
date_label() {
  local gnu_offset="$1 days"
  local bsd_offset="${1}d"
  if [ "$1" -ge 0 ]; then
    gnu_offset="+$1 days"
    bsd_offset="+${1}d"
  fi
  LC_ALL=C date -u -d "$DEVICE_DATE $gnu_offset" '+%a %d' 2>/dev/null ||
    LC_ALL=C date -j -u -v"$bsd_offset" -f '%Y-%m-%d' "$DEVICE_DATE" '+%a %d'
}
date_month_label() {
  local gnu_offset="$1 days"
  local bsd_offset="${1}d"
  if [ "$1" -ge 0 ]; then
    gnu_offset="+$1 days"
    bsd_offset="+${1}d"
  fi
  LC_ALL=C date -u -d "$DEVICE_DATE $gnu_offset" '+%B %Y' 2>/dev/null ||
    LC_ALL=C date -j -u -v"$bsd_offset" -f '%Y-%m-%d' "$DEVICE_DATE" '+%B %Y'
}
SOURCE_LABEL=$(date_label 0)
TARGET_LABEL=$(date_label 1)
THIRD_LABEL=$(date_label 2)
FOURTH_LABEL=$(date_label 3)
SOURCE_TAG="${SOURCE_LABEL// /_}"
TARGET_TAG="${TARGET_LABEL// /_}"
SOURCE_DAY_TAG="${SOURCE_LABEL%% *}$((10#${SOURCE_LABEL#* }))"
TARGET_DAY_TAG="${TARGET_LABEL%% *}$((10#${TARGET_LABEL#* }))"
CURRENT_DAY_TAG="$SOURCE_DAY_TAG"
THIRD_DAY_TAG="${THIRD_LABEL%% *}$((10#${THIRD_LABEL#* }))"
FOURTH_DAY_TAG="${FOURTH_LABEL%% *}$((10#${FOURTH_LABEL#* }))"
CURRENT_MONTH_LABEL=$(date_month_label 0)
SHIFTED_WEEK_MONTH_LABEL=$(date_month_label -21)
CURRENT_WEEK_ANCHOR_LABEL=$(date_label 4)
CURRENT_WEEK_ANCHOR_TAG="${CURRENT_WEEK_ANCHOR_LABEL%% *}$((10#${CURRENT_WEEK_ANCHOR_LABEL#* }))"
SHIFTED_WEEK_START_LABEL=$(date_label -21)
SHIFTED_WEEK_START_TAG="${SHIFTED_WEEK_START_LABEL%% *}$((10#${SHIFTED_WEEK_START_LABEL#* }))"
SHIFTED_WEEK_ANCHOR_LABEL=$(date_label -17)
SHIFTED_WEEK_ANCHOR_TAG="${SHIFTED_WEEK_ANCHOR_LABEL%% *}$((10#${SHIFTED_WEEK_ANCHOR_LABEL#* }))"
PREVIOUS_DAY_LABEL=$(date_label -1)
PREVIOUS_DAY_TAG="${PREVIOUS_DAY_LABEL%% *}$((10#${PREVIOUS_DAY_LABEL#* }))"

iso_date_offset() {
  LC_ALL=C date -u -d "$DEVICE_DATE +$1 days" '+%Y-%m-%d' 2>/dev/null ||
    LC_ALL=C date -j -u -v+"${1}d" -f '%Y-%m-%d' "$DEVICE_DATE" '+%Y-%m-%d'
}
ROUNDTRIP_DAY_0="$DEVICE_DATE"
ROUNDTRIP_DAY_1=$(iso_date_offset 1)
ROUNDTRIP_DAY_2=$(iso_date_offset 2)

if [ -d /opt/homebrew/opt/openjdk@21 ]; then
  export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# Create a private temporary directory for this run's verification files.
# This avoids predictable /tmp paths (CWE-377).
VERIFY_DIR=$(mktemp -d)
trap 'rm -rf "$VERIFY_DIR" "$FIXTURE_DIR"' EXIT

# Create a private per-run fixture directory for database generation and round-trip export.
# This avoids fixed /tmp paths that another local user could hijack (CWE-59).
FIXTURE_DIR=$(mktemp -d)
trap 'rm -rf "$VERIFY_DIR" "$FIXTURE_DIR"' EXIT

# Helper: Run maestro test with explicit device selection when ADB_SERIAL is set
# Use 'maestro --device "$ADB_SERIAL" test' for backward compatibility with Maestro < 2.2.0
maestro_test() {
  if [ -n "$ADB_SERIAL" ]; then
    maestro --device "$ADB_SERIAL" test "$@"
  else
    maestro test "$@"
  fi
}

# Helper: Deliver an ACTION_SEND text/plain intent to MainActivity.
# Literal quotes preserve values containing spaces/multiple URLs through adb shell.
send_share_intent() {
  local text=$1
  local subject=${2:-}
  local args=(-a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "'$text'")
  if [ -n "$subject" ]; then
    args+=(--es android.intent.extra.SUBJECT "'$subject'")
  fi
  $ADB shell am start -W "${args[@]}" -n "$APP_ID/.MainActivity" >/dev/null
}

# Helper: Push test databases to device via /data/local/tmp (works around scoped storage)
push_test_databases() {
  echo "Pushing test databases to device..."
  $ADB shell run-as "$APP_ID" mkdir -p cache/test_files
  for f in "$FIXTURE_DIR"/*.db; do
    fname=$(basename "$f")
    $ADB push "$f" /data/local/tmp/$fname >/dev/null
    # Preserve literal single quotes for the remote shell so '>' runs inside run-as's sh -c
    $ADB shell run-as "$APP_ID" sh -c "'cat /data/local/tmp/$fname > cache/test_files/$fname'"
  done
}

# Helper: Set test flag for auto-export on next launch (consumed by MainActivity)
set_test_export_flag() {
  local target=$1
  local uri
  if [[ "$target" == content://* ]]; then
    uri="$target"
  else
    uri="content://com.svantheemsche.appetijt.test.files/$target"
    $ADB shell run-as "$APP_ID" rm -f "cache/test_files/$target"
  fi
  echo "Setting test export flag for $uri..."
  # Stop the app process so the next launch starts fresh.
  # SharedPreferences cache the file per process; without a restart,
  # an externally-written test_flags.xml would remain invisible.
  $ADB shell am force-stop "$APP_ID"
  # Ensure shared_prefs exists, then write flag
  $ADB shell run-as "$APP_ID" mkdir -p shared_prefs
  $ADB exec-out run-as "$APP_ID" sh -c "printf '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?><map><string name=\"test_export_uri\">$uri</string></map>' > shared_prefs/test_flags.xml"
}

# Helper: Add a one-shot delay before scraping so Maestro can assert the loading spinner.
# The value is consumed by MainActivity in debug builds on next launch.
set_test_scrape_delay() {
  local delay_ms=$1
  echo "Setting test scrape delay to ${delay_ms}ms..."
  $ADB shell am force-stop "$APP_ID"
  $ADB shell run-as "$APP_ID" mkdir -p shared_prefs
  $ADB exec-out run-as "$APP_ID" sh -c "printf '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?><map><string name=\"test_scrape_delay_ms\">$delay_ms</string></map>' > shared_prefs/test_flags.xml"
}

# Helper: Set persistent debug picker override URIs (consumed by menu Export/Import actions).
# Pass an empty string to leave one direction without an override.
set_test_picker_uris() {
  local import_file=${1:-}
  local export_file=${2:-}
  local entries=""
  if [ -n "$import_file" ]; then
    entries+="<string name=\"test_import_picker_uri\">content://com.svantheemsche.appetijt.test.files/$import_file</string>"
  fi
  if [ -n "$export_file" ]; then
    entries+="<string name=\"test_export_picker_uri\">content://com.svantheemsche.appetijt.test.files/$export_file</string>"
  fi
  echo "Setting test picker overrides (import=$import_file, export=$export_file)..."
  # Stop the app process so the next launch starts fresh and sees the new prefs.
  $ADB shell am force-stop "$APP_ID"
  $ADB shell run-as "$APP_ID" mkdir -p shared_prefs
  $ADB exec-out run-as "$APP_ID" sh -c "printf '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?><map>$entries</map>' > shared_prefs/test_flags.xml"
}

# Helper: Set test flag for auto-import on next launch (consumed by MainActivity)
set_test_import_flag() {
  local filename=$1
  local uri="content://com.svantheemsche.appetijt.test.files/$filename"
  echo "Setting test import flag for $uri..."
  # Stop the app process so the next launch starts fresh.
  # SharedPreferences cache the file per process; without a restart,
  # an externally-written test_flags.xml would remain invisible.
  $ADB shell am force-stop "$APP_ID"
  # Ensure shared_prefs exists (pm clear deletes it), then write flag
  $ADB shell run-as "$APP_ID" mkdir -p shared_prefs
  $ADB exec-out run-as "$APP_ID" sh -c "printf '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\"?><map><string name=\"test_import_uri\">$uri</string></map>' > shared_prefs/test_flags.xml"
}

# Helper: Verify export file by pulling to host and checking with sqlite3
verify_export() {
  local filename=$1
  echo "Verifying export file: $filename"
  local tmpfile="$VERIFY_DIR/${filename}.verify"
  local attempts=0
  while [ $attempts -lt 10 ]; do
    rm -f "$tmpfile"
    $ADB exec-out run-as "$APP_ID" cat "cache/test_files/$filename" > "$tmpfile" 2>/dev/null || true
    if [ -s "$tmpfile" ] && sqlite3 "$tmpfile" "PRAGMA integrity_check;" 2>/dev/null | grep -q "^ok$"; then
      break
    fi
    attempts=$((attempts + 1))
    sleep 0.5
  done
  if [ ! -s "$tmpfile" ]; then
    echo "ERROR: Export file $filename is empty or missing" >&2
    rm -f "$tmpfile"
    return 1
  fi
  sqlite3 "$tmpfile" "PRAGMA integrity_check;" | grep -q "^ok$" || { echo "ERROR: integrity_check failed" >&2; rm -f "$tmpfile"; return 1; }
  # Exports stay importable by the previous release (v3 metadata) while preserving the
  # additive recipes.ingredients column for the current release.
  sqlite3 "$tmpfile" "PRAGMA user_version;" | grep -q "^3$" || { echo "ERROR: user_version != 3" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT identity_hash FROM room_master_table WHERE id = 42;" | grep -q "^8c6d7b97636a168d7babbcc2229e2dbe$" || { echo "ERROR: identity_hash mismatch" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT name FROM sqlite_master WHERE type='table' AND name='grocery_items';" | grep -q "^grocery_items$" || { echo "ERROR: grocery_items table missing" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT name FROM pragma_table_info('grocery_items') WHERE name='rawCategoryPath';" | grep -q "^rawCategoryPath$" || { echo "ERROR: grocery_items.rawCategoryPath missing" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT name FROM sqlite_master WHERE type='table' AND name='recipes';" | grep -q "^recipes$" || { echo "ERROR: recipes table missing" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT name FROM pragma_table_info('recipes') WHERE name='ingredients';" | grep -q "^ingredients$" || { echo "ERROR: recipes.ingredients missing" >&2; rm -f "$tmpfile"; return 1; }
  sqlite3 "$tmpfile" "SELECT name FROM sqlite_master WHERE type='table' AND name='meal_plan';" | grep -q "^meal_plan$" || { echo "ERROR: meal_plan table missing" >&2; rm -f "$tmpfile"; return 1; }
  echo "Export verification passed for $filename"
  rm -f "$tmpfile"
}

# Helper: Verify export file has data (for export_with_data and round-trip)
verify_export_has_data() {
  local filename=$1
  local tmpfile="$VERIFY_DIR/${filename}.verify"
  $ADB exec-out run-as "$APP_ID" cat "cache/test_files/$filename" > "$tmpfile"
  
  local recipe_count
  recipe_count=$(sqlite3 "$tmpfile" "SELECT COUNT(*) FROM recipes;")
  [ $? -eq 0 ] || { echo "ERROR: sqlite3 query failed for recipes" >&2; rm -f "$tmpfile"; return 1; }
  [ "$recipe_count" -gt 0 ] || { echo "ERROR: recipes table is empty (count=$recipe_count)" >&2; rm -f "$tmpfile"; return 1; }
  
  local meal_plan_count
  meal_plan_count=$(sqlite3 "$tmpfile" "SELECT COUNT(*) FROM meal_plan;")
  [ $? -eq 0 ] || { echo "ERROR: sqlite3 query failed for meal_plan" >&2; rm -f "$tmpfile"; return 1; }
  [ "$meal_plan_count" -gt 0 ] || { echo "ERROR: meal_plan table is empty (count=$meal_plan_count)" >&2; rm -f "$tmpfile"; return 1; }
  
  echo "Export data verification passed for $filename (recipes=$recipe_count, meal_plan=$meal_plan_count)"
  rm -f "$tmpfile"
}

# Helper: Verify the full round-trip export contains the exact seeded rows
verify_export_roundtrip_data() {
  local filename=$1
  local tmpfile="$VERIFY_DIR/${filename}.roundtrip"
  local rowsfile="$VERIFY_DIR/${filename}.roundtrip_rows"
  $ADB exec-out run-as "$APP_ID" cat "cache/test_files/$filename" > "$tmpfile"

  local recipe_count meal_plan_count
  recipe_count=$(sqlite3 "$tmpfile" "SELECT COUNT(*) FROM recipes;")
  meal_plan_count=$(sqlite3 "$tmpfile" "SELECT COUNT(*) FROM meal_plan;")
  if [ "$recipe_count" -ne 3 ] || [ "$meal_plan_count" -ne 3 ]; then
    echo "ERROR: Unexpected full round-trip counts (recipes=$recipe_count, meal_plan=$meal_plan_count)" >&2
    rm -f "$tmpfile" "$rowsfile"
    return 1
  fi

  sqlite3 "$tmpfile" "SELECT r.title || '|' || m.date FROM meal_plan m JOIN recipes r ON r.id = m.recipeId ORDER BY r.title;" > "$rowsfile"
  for expected in \
    "Pasta Carbonara|$ROUNDTRIP_DAY_0" \
    "Groene Curry|$ROUNDTRIP_DAY_0" \
    "Merguez Stoofvlees|$ROUNDTRIP_DAY_1"; do
    if ! grep -Fx "$expected" "$rowsfile" >/dev/null; then
      echo "ERROR: Missing expected round-trip row: $expected" >&2
      rm -f "$tmpfile" "$rowsfile"
      return 1
    fi
  done
  echo "Full round-trip data verification passed for $filename"
  rm -f "$tmpfile" "$rowsfile"
}

# Helper: Verify the recipe card tap launched an ACTION_VIEW browser intent for the URL.
verify_view_intent() {
  local expected_url=$1
  echo "Verifying ACTION_VIEW intent for $expected_url..."
  if $ADB logcat -d -v brief \
    | sed -n 's/.*Recipe URL intent: action=android\.intent\.action\.VIEW data=//p' \
    | grep -Fx "$expected_url" >/dev/null; then
    echo "Browser intent verification passed for $expected_url"
  else
    echo "ERROR: No ACTION_VIEW intent found for $expected_url" >&2
    return 1
  fi
}

echo "Running Maestro on a clean app fixture..."
$ADB shell pm clear "$APP_ID"
maestro_test .maestro/launch_and_empty_state.yaml
maestro_test \
  -e "SOURCE_DAY_TAG=$SOURCE_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  -e "THIRD_DAY_TAG=$THIRD_DAY_TAG" \
  -e "FOURTH_DAY_TAG=$FOURTH_DAY_TAG" \
  ".maestro/day_selector.yaml"

# Share Intent flows (each starts from clean app data; run before staging DB fixtures)
echo "Running share intent flows..."
$ADB shell pm clear "$APP_ID"
send_share_intent "$RECIPE_URL"
maestro_test ".maestro/share_intent_recipe.yaml"

# Resume via onNewIntent: launch normally, background the app, then deliver share intent
$ADB shell pm clear "$APP_ID"
$ADB shell am start -W -n "$APP_ID/.MainActivity" >/dev/null
$ADB shell input keyevent KEYCODE_HOME
sleep 1
send_share_intent "$RECIPE_URL"
maestro_test ".maestro/share_intent_on_new_intent.yaml"

$ADB shell pm clear "$APP_ID"
send_share_intent "$RECIPE_URL https://example.invalid/second-recipe"
maestro_test ".maestro/share_intent_multiple_urls.yaml"

$ADB shell pm clear "$APP_ID"
send_share_intent "This is plain text without a recipe URL"
maestro_test ".maestro/share_intent_non_recipe_text.yaml"

$ADB shell pm clear "$APP_ID"
send_share_intent "https://nonexistent.invalid/recipe" "Subject Fallback Recipe"
maestro_test ".maestro/share_intent_subject_fallback.yaml"

# Add Recipe from valid URL via the FAB dialog (clean app data)
$ADB shell pm clear "$APP_ID"
set_test_scrape_delay 2000
maestro_test -e "RECIPE_URL=$RECIPE_URL" ".maestro/add_recipe_valid_url.yaml"

# Add Recipe error handling via the FAB dialog (clean app data)
$ADB shell pm clear "$APP_ID"
maestro_test ".maestro/add_recipe_invalid_url.yaml"

# Return to a clean empty DB before fixture staging/export tests
$ADB shell pm clear "$APP_ID"

# Generate and push test databases for export/import tests
echo "Generating test databases..."
# FIXTURE_DIR already created by mktemp and is empty; do not rm/mkdir
.maestro/generate_test_databases.sh "$FIXTURE_DIR" "$ROUNDTRIP_DAY_0" "$ROUNDTRIP_DAY_1" "$ROUNDTRIP_DAY_2"
push_test_databases

# UI-only flows (no test double needed)
for flow in add_recipe_dialog archive_library navigation_week_switching; do
  maestro_test ".maestro/$flow.yaml"
done

# Real SAF picker cancellation flows
for flow in export_database_cancel import_database_cancel; do
  maestro_test ".maestro/$flow.yaml"
done

# Export happy path (empty DB)
set_test_export_flag "export_test.db"
maestro_test ".maestro/export_database_happy_path.yaml"
verify_export "export_test.db"

# Export empty DB
set_test_export_flag "export_empty.db"
maestro_test ".maestro/export_database_empty.yaml"
verify_export "export_empty.db"

# Export error handling (nonexistent content URI authority)
set_test_export_flag "content://nonexistent.authority.export/export.db"
maestro_test ".maestro/export_database_error.yaml"

# Export with data - must run AFTER seeding data (crud_after_seed)
# We run this later, after the CRUD flow seeds the database

# Import happy path
set_test_import_flag "import_test.db"
maestro_test ".maestro/import_database_happy_path.yaml"

# Import complete
set_test_import_flag "import_complete.db"
maestro_test ".maestro/import_database_complete.yaml"

# Schema validation tests
set_test_import_flag "import_wrong_version.db"
maestro_test ".maestro/import_wrong_version.yaml"

set_test_import_flag "import_missing_tables.db"
maestro_test ".maestro/import_missing_tables.yaml"

set_test_import_flag "import_wrong_columns.db"
maestro_test ".maestro/import_wrong_columns.yaml"

set_test_import_flag "import_wrong_hash.db"
maestro_test ".maestro/import_wrong_hash.yaml"

set_test_import_flag "import_corrupt.db"
maestro_test ".maestro/import_corrupt_file.yaml"

set_test_import_flag "import_missing_room_master.db"
maestro_test ".maestro/import_missing_room_master.yaml"

set_test_import_flag "import_missing_mealplan_columns.db"
maestro_test ".maestro/import_missing_mealplan_columns.yaml"

if [ "$($ADB shell date +%Y-%m-%d | tr -d '\r')" != "$DEVICE_DATE" ]; then
  echo "Device date changed during the clean flows. Rerun the suite." >&2
  exit 1
fi

echo "Seeding test data for the CRUD and export flows..."
$ADB shell pm clear "$APP_ID"
push_test_databases
set_test_import_flag "seed_test_data.db"
maestro_test \
  -e "TODAY_TAG=$CURRENT_DAY_TAG" \
  -e "TOMORROW_TAG=$TARGET_DAY_TAG" \
  -e "DAY_AFTER_TAG=$THIRD_DAY_TAG" \
  ".maestro/seed_test_data.yaml"

maestro_test \
  -e "SOURCE_TAG=$SOURCE_TAG" \
  -e "TARGET_TAG=$TARGET_TAG" \
  -e "SOURCE_DAY_TAG=$SOURCE_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  ".maestro/crud_after_seed.yaml"

# Now run export_with_data on the seeded database
set_test_export_flag "export_with_data.db"
maestro_test ".maestro/export_database_with_data.yaml"
verify_export "export_with_data.db"
verify_export_has_data "export_with_data.db"

# Round-trip test: export -> clear -> import -> verify
# Step 1: Export the seeded database
set_test_export_flag "roundtrip_export.db"
maestro_test -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" ".maestro/export_import_roundtrip_export.yaml"
verify_export "roundtrip_export.db"
verify_export_has_data "roundtrip_export.db"

# Preserve exported file off-device before pm clear wipes app cache
$ADB exec-out run-as "$APP_ID" cat "cache/test_files/roundtrip_export.db" > "$FIXTURE_DIR/roundtrip_export.db"

# Step 2: Clear app data (simulate fresh install)
$ADB shell pm clear "$APP_ID"

# Re-stage the exported file for TestFileProvider after pm clear
$ADB shell run-as "$APP_ID" mkdir -p cache/test_files
$ADB push "$FIXTURE_DIR/roundtrip_export.db" /data/local/tmp/roundtrip_export.db >/dev/null
# Preserve literal quotes for the remote shell so '>' runs inside run-as's sh -c
$ADB shell run-as "$APP_ID" sh -c "'cat /data/local/tmp/roundtrip_export.db > cache/test_files/roundtrip_export.db'"

# Step 3: Import the exported database
set_test_import_flag "roundtrip_export.db"
maestro_test ".maestro/export_import_roundtrip_import.yaml"

# Step 4: Verify data restored (separate test to avoid pm clear between --- blocks)
maestro_test -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" ".maestro/export_import_roundtrip_verify.yaml"

# Full export/import round-trip with multi-recipe, multi-day data verification
echo "Running full export/import round-trip flow..."
$ADB shell pm clear "$APP_ID"
push_test_databases

# Stage 1: import seed fixture via overflow menu, verify days, export via overflow menu
set_test_picker_uris "full_roundtrip_seed.db" "full_roundtrip_export.db"
maestro_test \
  -e "SOURCE_DAY_TAG=$SOURCE_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  -e "THIRD_DAY_TAG=$THIRD_DAY_TAG" \
  ".maestro/export_import_full_roundtrip_export.yaml"
verify_export "full_roundtrip_export.db"
verify_export_roundtrip_data "full_roundtrip_export.db"

# Preserve exported file off-device before pm clear wipes app cache
$ADB exec-out run-as "$APP_ID" cat "cache/test_files/full_roundtrip_export.db" > "$FIXTURE_DIR/full_roundtrip_export.db"

# Clear app data and re-stage the exported file for TestFileProvider
$ADB shell pm clear "$APP_ID"
$ADB shell run-as "$APP_ID" mkdir -p cache/test_files
$ADB push "$FIXTURE_DIR/full_roundtrip_export.db" /data/local/tmp/full_roundtrip_export.db >/dev/null
$ADB shell run-as "$APP_ID" sh -c "'cat /data/local/tmp/full_roundtrip_export.db > cache/test_files/full_roundtrip_export.db'"

# Stage 2: verify fresh empty state, import via overflow menu, verify restored days and archive
set_test_picker_uris "full_roundtrip_export.db" ""
maestro_test \
  -e "SOURCE_DAY_TAG=$SOURCE_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  -e "THIRD_DAY_TAG=$THIRD_DAY_TAG" \
  ".maestro/export_import_full_roundtrip.yaml"

# Recipe card interactions (fresh seeded recipe; covers move, tap-to-open, swipe-delete)
echo "Running recipe card interactions flow..."
$ADB shell pm clear "$APP_ID"
$ADB logcat -c
$ADB shell am start -W \
  -a android.intent.action.SEND \
  -t text/plain \
  -e android.intent.extra.TEXT "$RECIPE_URL" \
  -e android.intent.extra.SUBJECT '"Merguez met zoeteaardappelpuree, broccolini en feta-tzatziki"' \
  -n "$APP_ID/.MainActivity"
maestro_test \
  -e "RECIPE_TITLE=Merguez met zoeteaardappelpuree, broccolini en feta-tzatziki" \
  -e "SOURCE_DAY_TAG=$SOURCE_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  -e "TARGET_TAG=$TARGET_TAG" \
  ".maestro/recipe_card_interactions.yaml"
verify_view_intent "$RECIPE_URL"

# Library search and add (imported fixture with 3 recipes; covers filtering, add, duplicate)
echo "Running library search and add flow..."
$ADB shell pm clear "$APP_ID"
push_test_databases
set_test_import_flag "library_search.db"
maestro_test ".maestro/library_search_and_add.yaml"

# Rapid week shifts (imported fixture with recipes in previous, current and next week)
echo "Running rapid week shifts flow..."
$ADB shell pm clear "$APP_ID"
push_test_databases
set_test_import_flag "rapid_week_shifts.db"
maestro_test \
  -e "CURRENT_DAY_TAG=$CURRENT_DAY_TAG" \
  -e "CURRENT_WEEK_ANCHOR_TAG=$CURRENT_WEEK_ANCHOR_TAG" \
  -e "SHIFTED_WEEK_START_TAG=$SHIFTED_WEEK_START_TAG" \
  -e "SHIFTED_WEEK_ANCHOR_TAG=$SHIFTED_WEEK_ANCHOR_TAG" \
  -e "CURRENT_MONTH_LABEL=$CURRENT_MONTH_LABEL" \
  -e "SHIFTED_WEEK_MONTH_LABEL=$SHIFTED_WEEK_MONTH_LABEL" \
  ".maestro/rapid_week_shifts.yaml"

# Theme follows system and force-stop state restoration (imported fixture with 3 recipes)
echo "Running theme persistence flow..."
$ADB shell pm clear "$APP_ID"
push_test_databases
set_test_import_flag "library_search.db"
$ADB shell cmd uimode night no >/dev/null 2>&1 || true
if ! maestro_test \
  -e "CURRENT_DAY_TAG=$CURRENT_DAY_TAG" \
  -e "TARGET_DAY_TAG=$TARGET_DAY_TAG" \
  -e "CURRENT_WEEK_ANCHOR_TAG=$CURRENT_WEEK_ANCHOR_TAG" \
  -e "PREVIOUS_DAY_TAG=$PREVIOUS_DAY_TAG" \
  -e "CURRENT_MONTH_LABEL=$CURRENT_MONTH_LABEL" \
  ".maestro/theme_persistence.yaml"; then
  $ADB shell cmd uimode night no >/dev/null 2>&1 || true
  exit 1
fi
$ADB shell cmd uimode night no >/dev/null 2>&1 || true

if [ "$($ADB shell date +%Y-%m-%d | tr -d '\r')" != "$DEVICE_DATE" ]; then
  echo "Device date changed during the clean flows. Rerun the suite." >&2
  exit 1
fi

echo "All tests completed successfully!"
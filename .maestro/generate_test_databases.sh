#!/bin/bash
# Helper script to generate valid test databases for Maestro test double
# Run this on the host machine to create test databases, then push to device
# Schema matches AppetijtDatabase_Impl.java exactly:
# - recipes: id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, url TEXT NOT NULL, title TEXT NOT NULL, imageUrl TEXT, sourceApp TEXT
# - meal_plan: id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, date TEXT NOT NULL, recipeId INTEGER NOT NULL, FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE
# - room_master_table: id INTEGER PRIMARY KEY, identity_hash TEXT (id=42, hash=e862937afb3e3cefd658a492cfbf1513)
# - indexes: index_meal_plan_date (date), index_meal_plan_date_recipeId (date, recipeId UNIQUE)

set -euo pipefail

if [ -n "${1:-}" ]; then
    OUTPUT_DIR="$1"
    mkdir -p "$OUTPUT_DIR"
else
    # Use a private directory so another local user cannot precreate the path
    # or plant symlinks (e.g. for import_corrupt.db) in a shared location.
    OUTPUT_DIR=$(mktemp -d)
fi

# Dates used by the full round-trip fixture. setup_and_test.sh passes the
# device's date and the next day so the seeded meal plan lands in the displayed week.
ROUNDTRIP_DAY_0="${2:-$(date '+%Y-%m-%d')}"
if [ -n "${3:-}" ]; then
    ROUNDTRIP_DAY_1="$3"
else
    ROUNDTRIP_DAY_1=$(LC_ALL=C date -u -d "$ROUNDTRIP_DAY_0 +1 day" '+%Y-%m-%d' 2>/dev/null ||
        LC_ALL=C date -j -u -v+1d -f '%Y-%m-%d' "$ROUNDTRIP_DAY_0" '+%Y-%m-%d')
fi

echo "Generating test databases in $OUTPUT_DIR"

# Room schema identity hash from AppetijtDatabase_Impl.java
IDENTITY_HASH="e862937afb3e3cefd658a492cfbf1513"

# Helper: create a base database with exact Room schema
# Removes any existing generator-owned file first so re-runs don't hit "table already exists"
create_base_db() {
    local db_file="$1"
    rm -f "$db_file"
    sqlite3 "$db_file" << EOF
PRAGMA user_version = 1;
CREATE TABLE recipes (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    url TEXT NOT NULL,
    title TEXT NOT NULL,
    imageUrl TEXT,
    sourceApp TEXT
);
CREATE TABLE meal_plan (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    date TEXT NOT NULL,
    recipeId INTEGER NOT NULL,
    FOREIGN KEY(recipeId) REFERENCES recipes(id) ON UPDATE NO ACTION ON DELETE CASCADE
);
CREATE INDEX index_meal_plan_date ON meal_plan (date);
CREATE UNIQUE INDEX index_meal_plan_date_recipeId ON meal_plan (date, recipeId);
CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT);
INSERT INTO room_master_table (id, identity_hash) VALUES (42, '$IDENTITY_HASH');
EOF
}

# Note: Export targets (export_test.db, export_empty.db, export_with_data.db,
# roundtrip_export.db, full_roundtrip_export.db) are intentionally NOT pre-created
# here so verify_export proves the app created them.

# 3. Valid database with test data (for import happy path)
create_base_db "$OUTPUT_DIR/import_test.db"
sqlite3 "$OUTPUT_DIR/import_test.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://example.com/recipe1', 'Imported Recipe 1', 'https://img1.com', 'test'),
  (2, 'https://example.com/recipe2', 'Imported Recipe 2', 'https://img2.com', 'test'),
  (3, 'https://example.com/recipe3', 'Imported Recipe 3', 'https://img3.com', 'test');
INSERT INTO meal_plan (id, date, recipeId) VALUES
  (1, '2026-12-14', 1),
  (2, '2026-12-15', 2);
EOF
echo "Created import_test.db"

# 4. Valid database with more data (for import complete / round-trip)
create_base_db "$OUTPUT_DIR/import_complete.db"
sqlite3 "$OUTPUT_DIR/import_complete.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://example.com/recipe1', 'Imported Recipe 1', 'https://img1.com', 'test'),
  (2, 'https://example.com/recipe2', 'Imported Recipe 2', 'https://img2.com', 'test'),
  (3, 'https://example.com/recipe3', 'Imported Recipe 3', 'https://img3.com', 'test');
INSERT INTO meal_plan (id, date, recipeId) VALUES
  (1, '2026-12-14', 1),
  (2, '2026-12-15', 2);
EOF
echo "Created import_complete.db"

# Import fixtures only; export targets are created by the app under test.

# 7. Wrong user_version (unsupported version; current schema is v2)
create_base_db "$OUTPUT_DIR/import_wrong_version.db"
sqlite3 "$OUTPUT_DIR/import_wrong_version.db" "PRAGMA user_version = 99;"
echo "Created import_wrong_version.db"

# 8. Missing required tables (only room_master_table)
rm -f "$OUTPUT_DIR/import_missing_tables.db"
sqlite3 "$OUTPUT_DIR/import_missing_tables.db" << EOF
PRAGMA user_version = 1;
CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT);
INSERT INTO room_master_table (id, identity_hash) VALUES (42, '$IDENTITY_HASH');
EOF
echo "Created import_missing_tables.db"

# 9. Wrong columns in recipes (missing required columns)
create_base_db "$OUTPUT_DIR/import_wrong_columns.db"
sqlite3 "$OUTPUT_DIR/import_wrong_columns.db" << EOF
-- Drop and recreate recipes with wrong schema
DROP TABLE recipes;
CREATE TABLE recipes (id INTEGER PRIMARY KEY, name TEXT, description TEXT);
EOF
echo "Created import_wrong_columns.db"

# 10. Wrong identity_hash (this one SHOULD have wrong hash)
create_base_db "$OUTPUT_DIR/import_wrong_hash.db"
sqlite3 "$OUTPUT_DIR/import_wrong_hash.db" "UPDATE room_master_table SET identity_hash = 'wrong-identity-hash-12345' WHERE id = 42;"
echo "Created import_wrong_hash.db"

# 11. Corrupt file (not SQLite)
echo "This is not a valid SQLite database" > "$OUTPUT_DIR/import_corrupt.db"
echo "Created import_corrupt.db"

# 12. Missing room_master_table
create_base_db "$OUTPUT_DIR/import_missing_room_master.db"
sqlite3 "$OUTPUT_DIR/import_missing_room_master.db" "DROP TABLE room_master_table;"
echo "Created import_missing_room_master.db"

# 13. Missing meal_plan columns (missing recipeId)
create_base_db "$OUTPUT_DIR/import_missing_mealplan_columns.db"
sqlite3 "$OUTPUT_DIR/import_missing_mealplan_columns.db" << EOF
DROP TABLE meal_plan;
CREATE TABLE meal_plan (id INTEGER PRIMARY KEY, date TEXT); -- missing recipeId
EOF
echo "Created import_missing_mealplan_columns.db"

# 14. Library fixture with multiple recipes and no planned meals (for library search/add)
create_base_db "$OUTPUT_DIR/library_search.db"
sqlite3 "$OUTPUT_DIR/library_search.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://example.com/pasta', 'Pasta Carbonara', 'https://img.example.com/pasta.jpg', 'test'),
  (2, 'https://example.com/curry', 'Groene Curry', 'https://img.example.com/curry.jpg', 'test'),
  (3, 'https://example.com/stoofvlees', 'Merguez Stoofvlees', 'https://img.example.com/stoofvlees.jpg', 'test');
EOF
echo "Created library_search.db"

# 15. Full round-trip seed: 3 recipes planned across two days in the device's current week
create_base_db "$OUTPUT_DIR/full_roundtrip_seed.db"
sqlite3 "$OUTPUT_DIR/full_roundtrip_seed.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://example.com/pasta', 'Pasta Carbonara', 'https://img.example.com/pasta.jpg', 'test'),
  (2, 'https://example.com/curry', 'Groene Curry', 'https://img.example.com/curry.jpg', 'test'),
  (3, 'https://example.com/stoofvlees', 'Merguez Stoofvlees', 'https://img.example.com/stoofvlees.jpg', 'test');
INSERT INTO meal_plan (id, date, recipeId) VALUES
  (1, '$ROUNDTRIP_DAY_0', 1),
  (2, '$ROUNDTRIP_DAY_0', 2),
  (3, '$ROUNDTRIP_DAY_1', 3);
EOF
echo "Created full_roundtrip_seed.db"

offset_date() {
    local base_date="$1"
    local offset_days="$2"
    local gnu_offset="$offset_days days"
    local bsd_offset="${offset_days}d"
    if [ "$offset_days" -ge 0 ]; then
        gnu_offset="+$offset_days days"
        bsd_offset="+${offset_days}d"
    fi
    LC_ALL=C date -u -d "$base_date $gnu_offset" '+%Y-%m-%d' 2>/dev/null ||
        LC_ALL=C date -j -u -v"$bsd_offset" -f '%Y-%m-%d' "$base_date" '+%Y-%m-%d'
}

# 16. Rapid week shifts: recipes on the same weekday in the previous, current and next week
RAPID_DAY_PREV=$(offset_date "$ROUNDTRIP_DAY_0" -7)
RAPID_DAY_NEXT=$(offset_date "$ROUNDTRIP_DAY_0" 7)
create_base_db "$OUTPUT_DIR/rapid_week_shifts.db"
sqlite3 "$OUTPUT_DIR/rapid_week_shifts.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://example.com/current-week', 'Current Week Pasta', 'https://img.example.com/current.jpg', 'test'),
  (2, 'https://example.com/previous-week', 'Previous Week Curry', 'https://img.example.com/previous.jpg', 'test'),
  (3, 'https://example.com/next-week', 'Next Week Stoofvlees', 'https://img.example.com/next.jpg', 'test');
INSERT INTO meal_plan (id, date, recipeId) VALUES
  (1, '$ROUNDTRIP_DAY_0', 1),
  (2, '$RAPID_DAY_PREV', 2),
  (3, '$RAPID_DAY_NEXT', 3);
EOF
echo "Created rapid_week_shifts.db"

# 17. Seed test data: 3 recipes across today, tomorrow and the day after tomorrow.
# Recipe 1 (today) keeps the title crud_after_seed.yaml expects on the source day.
SEED_DAY_0="$ROUNDTRIP_DAY_0"
SEED_DAY_1="$ROUNDTRIP_DAY_1"
if [ -n "${4:-}" ]; then
    SEED_DAY_2="$4"
else
    SEED_DAY_2=$(offset_date "$ROUNDTRIP_DAY_0" 2)
fi
create_base_db "$OUTPUT_DIR/seed_test_data.db"
sqlite3 "$OUTPUT_DIR/seed_test_data.db" << EOF
INSERT INTO recipes (id, url, title, imageUrl, sourceApp) VALUES
  (1, 'https://www.colruyt.be/nl/recepten/merguez-zoete-aardappelpuree-broccolini', 'Merguez met zoeteaardappelpuree, broccolini en feta-tzatziki', 'https://img.example.com/merguez.jpg', 'Colruyt'),
  (2, 'https://www.ah.nl/allerhande/recept/R-R1195652', 'Groene Curry', 'https://img.example.com/curry.jpg', 'Albert Heijn'),
  (3, 'https://dagelijksekost.vrt.be/gerechten/pasta-carbonara', 'Pasta Carbonara', 'https://img.example.com/pasta.jpg', 'Dagelijkse Kost');
INSERT INTO meal_plan (id, date, recipeId) VALUES
  (1, '$SEED_DAY_0', 1),
  (2, '$SEED_DAY_1', 2),
  (3, '$SEED_DAY_2', 3);
EOF
echo "Created seed_test_data.db"

echo ""
echo "Test databases generated:"
ls -la "$OUTPUT_DIR"/*.db

echo ""
echo "To push to device for Maestro tests (works on non-rooted devices):"
echo "  adb shell run-as com.svantheemsche.appetijt mkdir -p cache/test_files"
for f in "$OUTPUT_DIR"/*.db; do
  fname=$(basename "$f")
  echo "  adb push $f /data/local/tmp/$fname"
  echo "  adb shell run-as com.svantheemsche.appetijt sh -c \"'cat /data/local/tmp/$fname > cache/test_files/$fname'\""
done
echo ""
echo "Or run setup_and_test.sh, which generates and stages fixtures automatically."
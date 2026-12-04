#!/usr/bin/env bash
# ============================================================================
#  PlayZone DB backup (Linux)
#
#  Usage:  scripts/backup-db.sh [DB_PATH] [BACKUP_DIR]
#    DB_PATH     default: <project>/data/playzone.db
#    BACKUP_DIR  default: <project>/backups   (folder name must be "backups")
#    BACKUP_KEEP environment variable: how many backups to keep (default 14)
#
#  Safe while the bot is running: uses SQLite online backup
#  (sqlite3 ".backup", or Python's sqlite3 backup API). Never a plain file copy.
#  Old backups are deleted only inside BACKUP_DIR and only files named playzone-*.db
# ============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

DB="${1:-$PROJECT_DIR/data/playzone.db}"
OUT_DIR="${2:-$PROJECT_DIR/backups}"
KEEP="${BACKUP_KEEP:-14}"

if [[ "$(basename "$OUT_DIR")" != "backups" ]]; then
    echo "[ERROR] Backup folder name must be \"backups\": $OUT_DIR" >&2
    exit 1
fi
if [[ ! -f "$DB" ]]; then
    echo "[ERROR] Database not found: $DB" >&2
    exit 1
fi
if ! [[ "$KEEP" =~ ^[0-9]+$ ]]; then
    echo "[ERROR] BACKUP_KEEP must be a number: $KEEP" >&2
    exit 1
fi
mkdir -p "$OUT_DIR"
OUT_DIR="$(cd "$OUT_DIR" && pwd)"
OUT="$OUT_DIR/playzone-$(date +%Y%m%d-%H%M%S).db"
if [[ -e "$OUT" ]]; then
    echo "[ERROR] Backup file already exists: $OUT" >&2
    exit 1
fi

fail() {
    echo "[ERROR] Backup failed. The original database was not changed." >&2
    rm -f -- "$OUT"
    exit 1
}

if command -v sqlite3 >/dev/null 2>&1; then
    sqlite3 "$DB" ".timeout 30000" ".backup '$OUT'" || fail
    [[ "$(sqlite3 "$OUT" 'PRAGMA integrity_check;')" == "ok" ]] || fail
    echo "Backup done (integrity ok): $OUT"
elif command -v python3 >/dev/null 2>&1; then
    python3 "$SCRIPT_DIR/sqlite_backup.py" "$DB" "$OUT" || fail
else
    echo "[ERROR] Neither sqlite3 nor python3 is available, so a safe online backup is not possible." >&2
    echo "        Install sqlite3 (e.g. sudo apt install sqlite3), or stop the bot first and copy the file manually." >&2
    exit 1
fi

# Keep the newest KEEP backups (names sort by time). Only playzone-*.db directly inside OUT_DIR.
find "$OUT_DIR" -maxdepth 1 -type f -name 'playzone-*.db' -printf '%f\n' | sort -r | tail -n +"$((KEEP + 1))" |
while IFS= read -r name; do
    rm -f -- "$OUT_DIR/$name"
    echo "Removed old backup: $name"
done

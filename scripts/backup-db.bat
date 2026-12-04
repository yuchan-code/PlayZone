@echo off
rem ============================================================================
rem  PlayZone DB backup (Windows)
rem
rem  Usage:  scripts\backup-db.bat [DB_PATH] [BACKUP_DIR]
rem    DB_PATH     default: <project>\data\playzone.db
rem    BACKUP_DIR  default: <project>\backups   (folder name must be "backups")
rem    BACKUP_KEEP environment variable: how many backups to keep (default 14)
rem
rem  Safe while the bot is running: uses SQLite online backup
rem  (sqlite3 ".backup", or Python's sqlite3 backup API). Never a plain file copy.
rem  Old backups are deleted only inside BACKUP_DIR and only files named playzone-*.db
rem ============================================================================
setlocal EnableExtensions

set "SCRIPT_DIR=%~dp0"
for %%I in ("%SCRIPT_DIR%..") do set "PROJECT_DIR=%%~fI"

set "DB=%~1"
if "%DB%"=="" set "DB=%PROJECT_DIR%\data\playzone.db"
set "OUT_DIR=%~2"
if "%OUT_DIR%"=="" set "OUT_DIR=%PROJECT_DIR%\backups"
if "%BACKUP_KEEP%"=="" set "BACKUP_KEEP=14"

for %%I in ("%OUT_DIR%") do set "OUT_NAME=%%~nxI"
if /I not "%OUT_NAME%"=="backups" (
    echo [ERROR] Backup folder name must be "backups": %OUT_DIR%
    exit /b 1
)
if not exist "%DB%" (
    echo [ERROR] Database not found: %DB%
    exit /b 1
)
if not exist "%OUT_DIR%" mkdir "%OUT_DIR%"

for /f %%T in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd-HHmmss"') do set "TS=%%T"
set "OUT=%OUT_DIR%\playzone-%TS%.db"
if exist "%OUT%" (
    echo [ERROR] Backup file already exists: %OUT%
    exit /b 1
)

where sqlite3 >nul 2>nul
if not errorlevel 1 goto use_sqlite3
python -c "import sqlite3" >nul 2>nul
if not errorlevel 1 goto use_python

echo [ERROR] Neither sqlite3 nor Python is available, so a safe online backup is not possible.
echo         Install sqlite3 or Python, or stop the bot first and copy the file manually.
exit /b 1

:use_sqlite3
sqlite3 "%DB%" ".timeout 30000" ".backup '%OUT%'"
if errorlevel 1 goto failed
set "CHECK="
for /f %%R in ('sqlite3 "%OUT%" "PRAGMA integrity_check;"') do set "CHECK=%%R"
if /I not "%CHECK%"=="ok" goto failed
echo Backup done (integrity ok): %OUT%
goto cleanup

:use_python
python "%SCRIPT_DIR%sqlite_backup.py" "%DB%" "%OUT%"
if errorlevel 1 goto failed
goto cleanup

:failed
echo [ERROR] Backup failed. The original database was not changed.
if exist "%OUT%" del /q "%OUT%"
exit /b 1

:cleanup
rem Keep the newest BACKUP_KEEP backups (names sort by time). Only playzone-*.db inside OUT_DIR.
powershell -NoProfile -Command "$dir = (Resolve-Path -LiteralPath $env:OUT_DIR).Path; Get-ChildItem -LiteralPath $dir -File -Filter 'playzone-*.db' | Where-Object { $_.DirectoryName -eq $dir } | Sort-Object Name -Descending | Select-Object -Skip ([int]$env:BACKUP_KEEP) | ForEach-Object { Remove-Item -LiteralPath $_.FullName; Write-Output ('Removed old backup: ' + $_.Name) }"
exit /b 0
